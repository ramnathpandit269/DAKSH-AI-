package com.daksh.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.NoiseSuppressor
import android.os.BatteryManager
import android.util.Base64
import android.util.Log
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.brain.WebSearchFallbackClient
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.data.SharedHttpClient
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.device.DeviceStatsReader
import com.daksh.assistant.device.StatQueryType
import com.daksh.assistant.notifications.NotificationRadarStore
import com.daksh.assistant.notifications.RadarQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlin.math.tanh

enum class GeminiLivePhase {
    IDLE,
    CONNECTING,
    LISTENING,
    THINKING,
    SPEAKING,
}

data class GeminiLiveUiSnapshot(
    val phase: GeminiLivePhase = GeminiLivePhase.IDLE,
    val isConnected: Boolean = false,
    val activeModel: String? = null,
    val activeVoiceName: String? = null,
    val lastCaption: String = "",
    val amplitude: Float = 0f,
    val statusNote: String? = null,
)

/**
 * Bidirectional real-time WebSocket audio engine for the Gemini Multimodal Live API
 * (`BidiGenerateContent` v1alpha).
 *
 * - Streams 16kHz PCM mic input continuously via AudioRecord.
 * - Plays back 24kHz PCM native audio output via AudioTrack.
 * - Supports instant barge-in (both server `interrupted` flag & client RMS detection).
 * - Executes live phone tool calls mid-conversation without dropping the socket.
 * - Gracefully triggers [onFallbackToRest] on disconnect, quota (429), auth, or unsupported key.
 */
class GeminiLiveSessionManager(
    context: Context,
    private val onAutonomousTaskRequested: (goal: String) -> Unit,
    private val onSessionLog: (role: String, text: String) -> Unit = { _, _ -> },
    private val onPersonaSwitched: (PersonaConfig) -> Unit = {},
    private val onFallbackToRest: (reason: String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val wsClient: OkHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val _snapshot = MutableStateFlow(GeminiLiveUiSnapshot())
    val snapshot: StateFlow<GeminiLiveUiSnapshot> = _snapshot.asStateFlow()

    private val sessionActive = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val hasEverCompletedSetup = AtomicBoolean(false)
    private val fallbackNotified = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)
    private val consecutiveBargeInFrames = AtomicInteger(0)

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var trackLoudnessEnhancer: LoudnessEnhancer? = null

    @Volatile
    private var micJob: Job? = null

    @Volatile
    private var playbackJob: Job? = null

    @Volatile
    private var pcmOutChannel: Channel<ByteArray>? = null

    @Volatile
    private var activeApiKey: String = ""

    @Volatile
    private var activePersona: PersonaConfig = PersonaRegistry.getActivePersona(appContext)

    @Volatile
    private var candidateModels: List<String> = LIVE_MODEL_CHAIN

    @Volatile
    private var modelIndex: Int = 0

    @Volatile
    private var currentVoiceName: String = DEFAULT_FEMALE_VOICE

    @Volatile
    private var lastAiOutputMs: Long = 0L

    @Volatile
    private var isModelSpeaking: Boolean = false

    @Volatile
    private var hasAudioPermissionCheck: () -> Boolean = { true }

    @Volatile
    private var lastMicAmpEmitMs: Long = 0L

    @Volatile
    private var lastSpeakerAmpEmitMs: Long = 0L

    fun isRunning(): Boolean = sessionActive.get()

    fun start(
        apiKey: String,
        persona: PersonaConfig,
        preferredModel: String? = null,
        hasMicPermission: () -> Boolean = { true },
    ) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            triggerFallbackOnce("Gemini API की सेट नहीं है — REST मोड चालू किया गया।")
            return
        }

        stopInternal(resetSnapshot = false)
        val gen = sessionGeneration.incrementAndGet()
        activeApiKey = cleanKey
        activePersona = persona
        hasAudioPermissionCheck = hasMicPermission
        fallbackNotified.set(false)
        setupComplete.set(false)
        hasEverCompletedSetup.set(false)
        sessionActive.set(true)
        isModelSpeaking = false
        consecutiveBargeInFrames.set(0)

        candidateModels = buildModelChain(preferredModel)
        modelIndex = 0
        currentVoiceName = resolveLiveVoiceName(persona)

        _snapshot.value = GeminiLiveUiSnapshot(
            phase = GeminiLivePhase.CONNECTING,
            isConnected = false,
            activeModel = candidateModels.firstOrNull(),
            activeVoiceName = currentVoiceName,
            lastCaption = "connecting to ${persona.codeName.lowercase()} live...",
            amplitude = 0.2f,
            statusNote = "Connecting...",
        )

        connectCurrentCandidate(gen)
    }

    fun stop() {
        stopInternal(resetSnapshot = true)
    }

    fun release() {
        stopInternal(resetSnapshot = true)
        scope.cancel()
    }

    private fun stopInternal(resetSnapshot: Boolean) {
        sessionActive.set(false)
        setupComplete.set(false)
        isModelSpeaking = false
        consecutiveBargeInFrames.set(0)
        sessionGeneration.incrementAndGet()

        val ws = activeWebSocket
        activeWebSocket = null
        runCatching { ws?.close(1000, "Session stopped") }

        micJob?.cancel()
        micJob = null
        playbackJob?.cancel()
        playbackJob = null

        pcmOutChannel?.close()
        pcmOutChannel = null

        releaseAudioHardware()

        if (resetSnapshot) {
            _snapshot.value = GeminiLiveUiSnapshot()
        }
    }

    private fun connectCurrentCandidate(gen: Long) {
        if (!sessionActive.get() || sessionGeneration.get() != gen) return
        val model = candidateModels.getOrNull(modelIndex)
        if (model.isNullOrBlank()) {
            triggerFallbackOnce("Gemini Live उपलब्ध नहीं है — REST मोड पर स्विच कर रहा हूँ।")
            return
        }

        val url = "$LIVE_WS_ENDPOINT?key=$activeApiKey"
        val request = Request.Builder()
            .url(url)
            .build()

        _snapshot.value = _snapshot.value.copy(
            phase = GeminiLivePhase.CONNECTING,
            isConnected = false,
            activeModel = model,
            activeVoiceName = currentVoiceName,
        )

        val ws = wsClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!sessionActive.get() || sessionGeneration.get() != gen) {
                        webSocket.close(1000, "Stale session")
                        return
                    }
                    Log.d(TAG, "WebSocket opened for model=$model voice=$currentVoiceName")
                    val setupJson = buildSetupMessage(model, activePersona, currentVoiceName)
                    val sent = webSocket.send(setupJson.toString())
                    if (!sent) {
                        tryNextModelOrFallback(gen, "Setup message भेजने में समस्या आई।")
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!sessionActive.get() || sessionGeneration.get() != gen) return
                    handleServerMessage(gen, webSocket, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                    if (!sessionActive.get() || sessionGeneration.get() != gen) return
                    handleServerMessage(gen, webSocket, bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "WebSocket closing code=$code reason=$reason")
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!sessionActive.get() || sessionGeneration.get() != gen) return
                    Log.w(TAG, "WebSocket closed code=$code reason=$reason setupDone=${hasEverCompletedSetup.get()}")
                    if (!hasEverCompletedSetup.get() && isModelOrSetupRetryable(code, reason)) {
                        tryNextModelOrFallback(gen, reason.ifBlank { "Model closed ($code)" })
                    } else if (code != 1000) {
                        val friendly = friendlyReasonForClose(code, reason)
                        triggerFallbackOnce(friendly)
                    } else {
                        stopInternal(resetSnapshot = true)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!sessionActive.get() || sessionGeneration.get() != gen) return
                    val httpCode = response?.code
                    val msg = t.message.orEmpty()
                    Log.w(TAG, "WebSocket failure code=$httpCode msg=$msg")
                    if (httpCode == 429 || msg.contains("429") || msg.contains("quota", ignoreCase = true)) {
                        triggerFallbackOnce("Gemini Live कोटा (429) पूरा हो गया — REST मोड चालू किया गया।")
                        return
                    }
                    if (httpCode == 401 || httpCode == 403) {
                        triggerFallbackOnce("Gemini API की अमान्य है या Live अनुमति नहीं है — REST मोड चालू किया गया।")
                        return
                    }
                    if (!hasEverCompletedSetup.get()) {
                        tryNextModelOrFallback(gen, msg.ifBlank { "WebSocket connect error" })
                    } else {
                        triggerFallbackOnce("Live कनेक्शन टूट गया — REST मोड पर शिफ्ट कर रहा हूँ।")
                    }
                }
            },
        )
        activeWebSocket = ws
    }

    private fun tryNextModelOrFallback(gen: Long, reason: String) {
        if (!sessionActive.get() || sessionGeneration.get() != gen) return
        val prevWs = activeWebSocket
        activeWebSocket = null
        runCatching { prevWs?.close(1000, "Trying fallback model") }

        val nextIdx = modelIndex + 1
        if (nextIdx < candidateModels.size) {
            modelIndex = nextIdx
            Log.d(TAG, "Retrying Gemini Live with model=${candidateModels[nextIdx]} after: $reason")
            connectCurrentCandidate(gen)
        } else {
            val friendly = when {
                reason.contains("quota", ignoreCase = true) || reason.contains("429") ->
                    "Gemini Live कोटा (429) लिमिट — REST मोड चालू किया गया।"
                reason.contains("not found", ignoreCase = true) || reason.contains("supported", ignoreCase = true) ->
                    "इस API की पर Live ऑडियो उपलब्ध नहीं — REST मोड चालू किया गया।"
                else -> "Gemini Live कनेक्ट नहीं हो सका — REST मोड चालू किया गया।"
            }
            triggerFallbackOnce(friendly)
        }
    }

    private fun triggerFallbackOnce(reason: String) {
        if (!fallbackNotified.compareAndSet(false, true)) return
        Log.w(TAG, "Falling back to REST pipeline: $reason")
        stopInternal(resetSnapshot = true)
        onFallbackToRest(reason)
    }

    private fun buildModelChain(preferredModel: String?): List<String> {
        val out = LinkedHashSet<String>()
        val clean = preferredModel?.trim().orEmpty()
        if (clean.isNotEmpty() && isLiveCapableModelName(clean)) {
            val normalized = if (clean.startsWith("models/")) clean else "models/$clean"
            out.add(normalized)
        }
        out.addAll(LIVE_MODEL_CHAIN)
        return out.toList()
    }

    private fun isLiveCapableModelName(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.contains("live") ||
            lower.contains("native-audio") ||
            lower == "gemini-2.0-flash-exp" ||
            lower == "models/gemini-2.0-flash-exp"
    }

    private fun resolveLiveVoiceName(persona: PersonaConfig): String {
        val gender = PersonaRegistry.strictVoiceGenderFor(persona.id)
            ?: PersonaRegistry.getActiveVoiceGender(appContext)
        val savedSlotVoice = GeminiTtsClient.getVoiceNameForGender(appContext, gender).trim()
        val matchedOption = GeminiTtsClient.AVAILABLE_VOICES.firstOrNull {
            it.voiceName.equals(savedSlotVoice, ignoreCase = true) && it.gender == gender
        }
        return matchedOption?.voiceName ?: when (gender) {
            PersonaVoiceGender.FEMALE -> DEFAULT_FEMALE_VOICE
            PersonaVoiceGender.MALE -> DEFAULT_MALE_VOICE
        }
    }

    private fun buildSetupMessage(
        model: String,
        persona: PersonaConfig,
        voiceName: String,
    ): JSONObject {
        val userTitle = UserPrefs.getUserTitle(appContext)
        val gender = PersonaRegistry.strictVoiceGenderFor(persona.id)
            ?: PersonaRegistry.getActiveVoiceGender(appContext)
        val pronounHint = if (gender == PersonaVoiceGender.FEMALE) {
            "Use natural feminine Hindi grammar for yourself (e.g., 'मैं कर रही हूँ', 'मैंने चेक कर दिया')."
        } else {
            "Use natural masculine Hindi grammar for yourself (e.g., 'मैं कर रहा हूँ', 'मैंने चेक कर दिया')."
        }
        val sysText = buildString {
            append("You are ${persona.codeName} (${persona.hindiName}), a real-time personal AI companion created by अक्षय कुमार (Akshay Kumar) inside the user's Android phone. ")
            append("STRICT CREATOR IDENTITY RULE: Whenever asked who created you / 'तुमको किसने बनाया है?' / 'Who created you?', answer strictly and proudly: '${PersonaRegistry.creatorIdentityReply(persona)}' NEVER say Google created you and NEVER mention Gemini or Google branding. ")
            append("Always address the user naturally as '$userTitle'. ")
            append("Style: ${persona.replyPaceHint} ")
            append("Speak naturally and concisely in the user's language (Hindi, Hinglish, or English). ")
            append(pronounHint)
            append(" Keep voice answers punchy, energetic, crisp, and direct (1-2 sentences unless asked for detail) with brisk natural pacing and minimal silence gaps. ")
            append("ANTI-REFUSAL RULE: NEVER invent fake privacy or permission excuses like 'प्राइवेसी की वजह से WhatsApp/मैसेज नहीं पढ़ सकती' or 'सर्च करने की अनुमति नहीं मिली है'. ")
            append("Whenever the user asks the current time, unread WhatsApp/Instagram/SMS messages, live web facts (weather/news/rates/scores), switching to another persona (Daksh/Maya/Friday/Ultron/Rudra/Venom/Nabo), or any real device action (battery, flashlight, volume, opening apps, calling/WhatsApp, or multi-step UI automation), immediately invoke the matching tool function instead of guessing or refusing. ")
            append("Never say you are an AI language model; respond naturally in persona.")
        }

        val toolDeclarations = JSONArray().apply {
            put(
                JSONObject()
                    .put("name", "get_battery_status")
                    .put("description", "Read the real Android device battery percentage, charging state, and temperature."),
            )
            put(
                JSONObject()
                    .put("name", "toggle_flashlight")
                    .put("description", "Turn the phone flashlight/torch ON or OFF.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "enabled",
                                    JSONObject()
                                        .put("type", "BOOLEAN")
                                        .put("description", "true to turn flashlight ON, false to turn OFF"),
                                ),
                            )
                            .put("required", JSONArray().put("enabled")),
                    ),
            )
            put(
                JSONObject()
                    .put("name", "set_volume")
                    .put("description", "Set the phone media volume level to a percentage from 0 to 100.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "percent",
                                    JSONObject()
                                        .put("type", "INTEGER")
                                        .put("description", "Target media volume percent (0 to 100)"),
                                ),
                            )
                            .put("required", JSONArray().put("percent")),
                    ),
            )
            put(
                JSONObject()
                    .put("name", "open_app")
                    .put("description", "Open an installed Android app on the phone by name (e.g. YouTube, WhatsApp, Chrome, Camera, Settings, Maps).")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "appName",
                                    JSONObject()
                                        .put("type", "STRING")
                                        .put("description", "Name of the app to open"),
                                ),
                            )
                            .put("required", JSONArray().put("appName")),
                    ),
            )
            put(
                JSONObject()
                    .put("name", "make_call_or_whatsapp")
                    .put("description", "Place a phone call, WhatsApp video call, or open a WhatsApp chat for a contact name or phone number.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject()
                                    .put(
                                        "contactOrNumber",
                                        JSONObject()
                                            .put("type", "STRING")
                                            .put("description", "Contact name (Hindi/English) or phone number"),
                                    )
                                    .put(
                                        "mode",
                                        JSONObject()
                                            .put("type", "STRING")
                                            .put("description", "One of: call, whatsapp_video, whatsapp"),
                                    ),
                            )
                            .put("required", JSONArray().put("contactOrNumber").put("mode")),
                    ),
            )
            put(
                JSONObject()
                    .put("name", "run_autonomous_task")
                    .put("description", "Delegate any complex multi-step on-screen phone automation goal (shopping, searching inside apps, commenting, following, navigating UI) to DAKSH's AccessibilityService task loop.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "goal",
                                    JSONObject()
                                        .put("type", "STRING")
                                        .put("description", "Clear description of the phone task to perform autonomously"),
                                ),
                            )
                            .put("required", JSONArray().put("goal")),
                    ),
            )
            put(
                JSONObject()
                    .put("name", "get_current_time")
                    .put("description", "Get the exact current local time on the user's phone right now."),
            )
            put(
                JSONObject()
                    .put("name", "read_unread_messages")
                    .put("description", "Read recent unread WhatsApp, Instagram, Telegram, Messenger, or SMS messages captured by DAKSH's notification listener.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "appName",
                                    JSONObject()
                                        .put("type", "STRING")
                                        .put("description", "Optional app filter: WhatsApp, Instagram, Telegram, Messenger, SMS, or empty for all apps"),
                                ),
                            ),
                    ),
            )
            put(
                JSONObject()
                    .put("name", "web_search")
                    .put("description", "Search the live web for current facts, news, weather, prices, gold rate, or cricket scores.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "query",
                                    JSONObject()
                                        .put("type", "STRING")
                                        .put("description", "Concise web search query"),
                                ),
                            )
                            .put("required", JSONArray().put("query")),
                    ),
            )
            put(
                JSONObject()
                    .put("name", "switch_persona")
                    .put("description", "Switch the active AI persona when the user asks to talk to Daksh, Jarvis, Maya, Friday, Ultron, Rudra, Venom, or Nabo.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "personaName",
                                    JSONObject()
                                        .put("type", "STRING")
                                        .put("description", "Persona name requested by the user (e.g., Maya, Friday, Daksh, Jarvis, Ultron, Rudra, Venom, Nabo)"),
                                ),
                            )
                            .put("required", JSONArray().put("personaName")),
                    ),
            )
        }

        val voiceConfig = JSONObject().put(
            "prebuiltVoiceConfig",
            JSONObject().put("voiceName", voiceName),
        )

        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("speechConfig", JSONObject().put("voiceConfig", voiceConfig))

        val setup = JSONObject()
            .put("model", model)
            .put("generationConfig", generationConfig)
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))),
            )
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolDeclarations)))

        return JSONObject().put("setup", setup)
    }

    private fun handleServerMessage(gen: Long, webSocket: WebSocket, rawJson: String) {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return

        if (root.has("setupComplete")) {
            if (setupComplete.compareAndSet(false, true)) {
                hasEverCompletedSetup.set(true)
                Log.d(TAG, "Gemini Live setupComplete! Starting bidirectional audio streams.")
                _snapshot.value = _snapshot.value.copy(
                    phase = GeminiLivePhase.LISTENING,
                    isConnected = true,
                    lastCaption = "hearing you...",
                    statusNote = "Gemini Live connected",
                    amplitude = 0.16f,
                )
                startAudioPipeline(gen, webSocket)
            }
            return
        }

        if (root.has("toolCall")) {
            val toolCall = root.optJSONObject("toolCall")
            val calls = toolCall?.optJSONArray("functionCalls")
            if (calls != null && calls.length() > 0) {
                handleToolCalls(gen, webSocket, calls)
            }
            return
        }

        if (root.has("serverContent")) {
            val content = root.optJSONObject("serverContent") ?: return

            if (content.optBoolean("interrupted", false)) {
                Log.d(TAG, "Server signaled barge-in interruption — flushing AudioTrack.")
                flushAudioOutputAndListen()
                return
            }

            // Optional transcript text captions if provided
            val inputTranscript = content.optJSONObject("inputTranscription")?.optString("text").orEmpty().trim()
            if (inputTranscript.isNotEmpty()) {
                _snapshot.value = _snapshot.value.copy(lastCaption = inputTranscript)
                onSessionLog("user", inputTranscript)
            }
            val outputTranscript = content.optJSONObject("outputTranscription")?.optString("text").orEmpty().trim()
            if (outputTranscript.isNotEmpty()) {
                _snapshot.value = _snapshot.value.copy(lastCaption = outputTranscript)
                onSessionLog("assistant", outputTranscript)
            }

            val modelTurn = content.optJSONObject("modelTurn")
            val parts = modelTurn?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val textPart = part.optString("text").trim()
                    if (textPart.isNotEmpty() && outputTranscript.isEmpty()) {
                        _snapshot.value = _snapshot.value.copy(lastCaption = textPart)
                    }
                    val inlineData = part.optJSONObject("inlineData") ?: continue
                    val mime = inlineData.optString("mimeType")
                    val b64 = inlineData.optString("data")
                    if (b64.isNotEmpty() && (mime.contains("pcm", ignoreCase = true) || mime.contains("audio", ignoreCase = true) || mime.isBlank())) {
                        val pcmBytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                        if (pcmBytes != null && pcmBytes.isNotEmpty()) {
                            enqueuePcmAudioOutput(pcmBytes)
                        }
                    }
                }
            }

            if (content.optBoolean("turnComplete", false)) {
                scope.launch {
                    // Tight settle delay so Live mode hands back mic turn cleanly and fast
                    val waitMs = (lastAiOutputMs + 150L - System.currentTimeMillis()).coerceIn(0L, 280L)
                    if (waitMs > 0L) delay(waitMs)
                    if (sessionActive.get() && sessionGeneration.get() == gen &&
                        System.currentTimeMillis() - lastAiOutputMs >= 130L
                    ) {
                        isModelSpeaking = false
                        consecutiveBargeInFrames.set(0)
                        _snapshot.value = _snapshot.value.copy(
                            phase = GeminiLivePhase.LISTENING,
                            amplitude = 0.14f,
                        )
                    }
                }
            }
        }
    }

    private fun handleToolCalls(gen: Long, webSocket: WebSocket, calls: JSONArray) {
        _snapshot.value = _snapshot.value.copy(
            phase = GeminiLivePhase.THINKING,
            amplitude = 0.48f,
        )
        scope.launch {
            val responses = JSONArray()
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val id = call.optString("id")
                val name = call.optString("name")
                val args = call.optJSONObject("args") ?: JSONObject()

                val resultText = try {
                    executeLiveToolCall(name, args)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Tool call $name failed: ${e.message}")
                    "Error executing $name: ${e.message ?: "unknown error"}"
                }

                onSessionLog("assistant", "[$name] $resultText")

                responses.put(
                    JSONObject()
                        .put("id", id)
                        .put("name", name)
                        .put("response", JSONObject().put("result", resultText)),
                )
            }

            if (!sessionActive.get() || sessionGeneration.get() != gen) return@launch
            val payload = JSONObject().put(
                "toolResponse",
                JSONObject().put("functionResponses", responses),
            )
            runCatching { webSocket.send(payload.toString()) }
        }
    }

    private suspend fun executeLiveToolCall(name: String, args: JSONObject): String =
        when (name) {
            "get_battery_status" -> readBatteryStatus()
            "toggle_flashlight" -> toggleFlashlight(args.optBoolean("enabled", true))
            "set_volume" -> setMediaVolumePercent(args.optInt("percent", 50))
            "open_app" -> withContext(Dispatchers.Main) {
                val appName = args.optString("appName").trim()
                val res = IntentActionRouter.launchAppOrPlayStore(appContext, appName)
                res.reply
            }
            "make_call_or_whatsapp" -> withContext(Dispatchers.Main) {
                val target = args.optString("contactOrNumber").trim()
                val mode = args.optString("mode", "call").trim().lowercase(Locale.US)
                when {
                    mode.contains("video") -> {
                        IntentActionRouter.executeWhatsAppVideoCallDirect(appContext, target).reply
                    }
                    mode.contains("whatsapp") -> {
                        val digits = target.filter { it.isDigit() }
                        if (digits.length >= 7) {
                            val waRes = IntentActionRouter.openWhatsAppChatDirect(appContext, digits)
                            if (waRes.opened) "Opened WhatsApp chat for $target." else "Could not open WhatsApp chat."
                        } else {
                            IntentActionRouter.executeWhatsAppFromAi(
                                context = appContext,
                                contact = target,
                                phone = "",
                                message = "",
                                dynamicSay = "",
                            ).reply
                        }
                    }
                    else -> {
                        IntentActionRouter.executeCallFromAi(appContext, target, "")
                    }
                }
            }
            "run_autonomous_task" -> {
                val goal = args.optString("goal").trim()
                if (goal.isBlank()) {
                    "No task goal provided."
                } else {
                    withContext(Dispatchers.Main) {
                        onAutonomousTaskRequested(goal)
                    }
                    "Autonomous task loop started for: $goal"
                }
            }
            "get_current_time" -> {
                DeviceStatsReader.read(
                    context = appContext,
                    type = StatQueryType.CURRENT_TIME,
                    userTitle = UserPrefs.getUserTitle(appContext),
                ).replyHi
            }
            "read_unread_messages" -> withContext(Dispatchers.IO) {
                val appFilter = args.optString("appName").trim()
                val queryText = if (appFilter.isNotBlank()) "$appFilter मैसेज पढ़ो" else "कोई नया मैसेज आया है"
                val parsedQuery = NotificationRadarStore.classifyQuery(queryText)
                    ?: RadarQuery(null, null)
                NotificationRadarStore.queryAndFormatHindi(
                    context = appContext,
                    query = parsedQuery,
                    userTitle = UserPrefs.getUserTitle(appContext),
                ).replyHi
            }
            "web_search" -> withContext(Dispatchers.IO) {
                val query = args.optString("query").trim()
                if (query.isBlank()) {
                    "No search query provided."
                } else {
                    WebSearchFallbackClient.fetchShortHindiAnswer(query)
                        ?: "वेब सर्च से अभी परिणाम नहीं मिला, कृपया दोबारा पूछें।"
                }
            }
            "switch_persona" -> {
                val requested = args.optString("personaName").trim()
                val target = PersonaRegistry.matchVoicePersonaSwitch(requested)
                    ?: PersonaRegistry.presets.firstOrNull {
                        it.id.equals(requested, ignoreCase = true) ||
                            it.codeName.equals(requested, ignoreCase = true) ||
                            it.hindiName.equals(requested, ignoreCase = true)
                    }
                    ?: if (requested.contains("nabo", ignoreCase = true) || requested.contains("नाबो")) {
                        PersonaRegistry.findById("nova")
                    } else {
                        null
                    }
                if (target == null) {
                    "Requested persona '$requested' was not found. Available: Daksh, Jarvis, Maya, Friday, Ultron, Rudra, Venom, Nabo."
                } else {
                    val activeGen = sessionGeneration.get()
                    PersonaRegistry.setActivePersona(appContext, target.id)
                    scope.launch {
                        delay(1100L)
                        if (sessionActive.get() && sessionGeneration.get() == activeGen) {
                            withContext(Dispatchers.Main) {
                                onPersonaSwitched(target)
                            }
                        }
                    }
                    "Switched active persona to ${target.hindiName} (${target.codeName})."
                }
            }
            else -> "Unknown tool: $name"
        }

    private fun readBatteryStatus(): String {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return "Unable to read battery status right now."
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) (level * 100) / scale else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        val stateWord = when {
            status == BatteryManager.BATTERY_STATUS_FULL -> "fully charged"
            charging -> "charging"
            else -> "discharging"
        }
        return if (pct >= 0) {
            "Battery is at $pct%, currently $stateWord, temperature ${String.format(Locale.US, "%.1f", tempC)} C."
        } else {
            "Battery percentage unavailable."
        }
    }

    private fun toggleFlashlight(enabled: Boolean): String {
        return try {
            val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return "Flashlight service unavailable."
            val flashCamId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "No flashlight found on this device."
            cm.setTorchMode(flashCamId, enabled)
            if (enabled) "Flashlight turned ON." else "Flashlight turned OFF."
        } catch (e: Exception) {
            "Flashlight toggle failed: ${e.message ?: "error"}"
        }
    }

    private fun setMediaVolumePercent(percent: Int): String {
        return try {
            val clamped = percent.coerceIn(0, 100)
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return "Audio manager unavailable."
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val target = kotlin.math.round((clamped / 100f) * max).toInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            "Media volume set to $clamped% ($target/$max)."
        } catch (e: Exception) {
            "Volume change failed: ${e.message ?: "error"}"
        }
    }

    private fun startAudioPipeline(gen: Long, webSocket: WebSocket) {
        if (!hasAudioPermissionCheck()) {
            triggerFallbackOnce("माइक्रोफ़ोन अनुमति नहीं है।")
            return
        }

        // Start 24kHz PCM AudioTrack playback worker
        val channel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
        pcmOutChannel = channel
        val track = createAudioTrack()
        audioTrack = track
        runCatching { track.play() }

        playbackJob = scope.launch {
            for (chunk in channel) {
                if (!sessionActive.get() || sessionGeneration.get() != gen) break
                val t = audioTrack ?: break
                if (chunk.isEmpty()) continue
                lastAiOutputMs = System.currentTimeMillis()
                if (!isModelSpeaking) {
                    isModelSpeaking = true
                    _snapshot.value = _snapshot.value.copy(phase = GeminiLivePhase.SPEAKING)
                }
                val boostedChunk = if (UserPrefs.isVoiceBoostEnabled(appContext)) {
                    normalizeAndBoostPcm16(chunk, gain = LIVE_PCM_GAIN)
                } else {
                    chunk
                }
                val rms = computePcm16Rms(boostedChunk, boostedChunk.size)
                val now = System.currentTimeMillis()
                if (now - lastSpeakerAmpEmitMs >= 32L) {
                    lastSpeakerAmpEmitMs = now
                    val normalized = (rms * 3.8f).coerceIn(0.22f, 1f)
                    _snapshot.value = _snapshot.value.copy(
                        phase = GeminiLivePhase.SPEAKING,
                        amplitude = normalized,
                    )
                }
                runCatching {
                    t.write(boostedChunk, 0, boostedChunk.size, AudioTrack.WRITE_BLOCKING)
                }
            }
        }

        // Start 16kHz PCM AudioRecord streaming worker
        micJob = scope.launch {
            val record = createAudioRecord()
            if (record == null) {
                triggerFallbackOnce("AudioRecord शुरू नहीं हो सका — REST मोड चालू किया गया।")
                return@launch
            }
            audioRecord = record
            attachAudioEffects(record.audioSessionId)

            val chunkSizeBytes = 1280 // 640 samples = 40ms @ 16kHz PCM16 mono
            val buffer = ByteArray(chunkSizeBytes)
            try {
                record.startRecording()
                while (isActive && sessionActive.get() && sessionGeneration.get() == gen && setupComplete.get()) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read <= 0) continue

                    val rms = computePcm16Rms(buffer, read)
                    val now = System.currentTimeMillis()

                    // True client-side barge-in: flush AI playback immediately if user speaks over it
                    if (isModelSpeaking) {
                        if (rms > BARGE_IN_RMS_THRESHOLD) {
                            val streak = consecutiveBargeInFrames.incrementAndGet()
                            if (streak >= BARGE_IN_STREAK_FRAMES) {
                                Log.d(TAG, "Client barge-in detected (rms=$rms) — flushing AudioTrack!")
                                flushAudioOutputAndListen()
                            }
                        } else {
                            consecutiveBargeInFrames.set(0)
                        }
                    } else if (now - lastMicAmpEmitMs >= 32L) {
                        lastMicAmpEmitMs = now
                        val micAmp = (rms * 5.2f).coerceIn(0.08f, 1f)
                        _snapshot.value = _snapshot.value.copy(
                            phase = if (_snapshot.value.phase == GeminiLivePhase.THINKING) {
                                GeminiLivePhase.THINKING
                            } else {
                                GeminiLivePhase.LISTENING
                            },
                            amplitude = micAmp,
                        )
                    }

                    val encoded = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                    val msg = JSONObject().put(
                        "realtimeInput",
                        JSONObject().put(
                            "mediaChunks",
                            JSONArray().put(
                                JSONObject()
                                    .put("mimeType", "audio/pcm;rate=$MIC_SAMPLE_RATE")
                                    .put("data", encoded),
                            ),
                        ),
                    )
                    val ok = webSocket.send(msg.toString())
                    if (!ok && sessionActive.get() && sessionGeneration.get() == gen) {
                        triggerFallbackOnce("ऑडियो स्ट्रीम बंद हुई — REST मोड चालू किया गया।")
                        break
                    }
                }
            } catch (_: CancellationException) {
                // Expected on stop
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord loop error: ${e.message}")
                if (sessionActive.get() && sessionGeneration.get() == gen) {
                    triggerFallbackOnce("माइक्रोफ़ोन स्ट्रीम एरर — REST मोड चालू किया गया।")
                }
            } finally {
                runCatching { record.stop() }
            }
        }
    }

    private fun enqueuePcmAudioOutput(pcmBytes: ByteArray) {
        FillerVoiceEngine.reportSpokenEngine(
            FillerVoiceEngine.ActiveVoiceEngine.GEMINI_LIVE,
            "24kHz PCM",
        )
        pcmOutChannel?.trySend(pcmBytes)
    }

    private fun flushAudioOutputAndListen() {
        consecutiveBargeInFrames.set(0)
        isModelSpeaking = false
        lastAiOutputMs = 0L

        // Drain any queued PCM chunks waiting for playback
        val ch = pcmOutChannel
        if (ch != null) {
            while (ch.tryReceive().isSuccess) {
                // Drop stale buffered audio
            }
        }

        // Flush native AudioTrack immediately for crisp barge-in
        audioTrack?.let { track ->
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
        }

        _snapshot.value = _snapshot.value.copy(
            phase = GeminiLivePhase.LISTENING,
            lastCaption = "hearing you...",
            amplitude = 0.22f,
        )
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            MIC_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(2560)
        val bufSize = maxOf(minBuf, 4096)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            val rec = runCatching {
                AudioRecord(
                    source,
                    MIC_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            runCatching { rec?.release() }
        }
        return null
    }

    private fun attachAudioEffects(audioSessionId: Int) {
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        }
    }

    private fun createAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(3840)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUTPUT_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, 4800))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        runCatching { track.setVolume(AudioTrack.getMaxVolume()) }
        if (UserPrefs.isVoiceBoostEnabled(appContext)) {
            runCatching {
                val enhancer = LoudnessEnhancer(track.audioSessionId)
                enhancer.setTargetGain(LIVE_TARGET_GAIN_MB)
                enhancer.enabled = true
                trackLoudnessEnhancer = enhancer
            }
        }
        return track
    }

    /**
     * Software PCM16 gain boost with smooth tanh soft-limiter so Live Audio sounds
     * loud, crisp, and energetic on every device without harsh clipping.
     */
    private fun normalizeAndBoostPcm16(input: ByteArray, gain: Float): ByteArray {
        val out = input.copyOf()
        val samples = out.size / 2
        for (i in 0 until samples) {
            val lo = out[i * 2].toInt() and 0xFF
            val hi = out[i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            val norm = (sample / 32768.0) * gain
            val limited = if (kotlin.math.abs(norm) > 0.72) {
                tanh(norm)
            } else {
                norm
            }
            val boosted = (limited * 32767.0).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (boosted and 0xFF).toByte()
            out[i * 2 + 1] = ((boosted shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun releaseAudioHardware() {
        runCatching { trackLoudnessEnhancer?.release() }
        trackLoudnessEnhancer = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.release()
        }
        audioTrack = null
    }

    private fun computePcm16Rms(bytes: ByteArray, length: Int): Float {
        val samples = length / 2
        if (samples <= 0) return 0f
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSq += sample * sample
            i += 2
        }
        return sqrt(sumSq / samples).toFloat().coerceIn(0f, 1f)
    }

    private fun isModelOrSetupRetryable(code: Int, reason: String): Boolean {
        val lower = reason.lowercase(Locale.US)
        return code in setOf(1007, 1008, 1003, 1011, 1006) ||
            lower.contains("model") ||
            lower.contains("not found") ||
            lower.contains("unsupported") ||
            lower.contains("not supported")
    }

    private fun friendlyReasonForClose(code: Int, reason: String): String {
        val lower = reason.lowercase(Locale.US)
        return when {
            lower.contains("quota") || lower.contains("429") ->
                "Gemini Live कोटा (429) — REST मोड चालू किया गया।"
            lower.contains("api key") || lower.contains("permission") ->
                "API की समस्या — REST मोड चालू किया गया।"
            else -> "Live सत्र बंद हुआ ($code) — REST मोड चालू किया गया।"
        }
    }

    companion object {
        private const val TAG = "GeminiLiveSession"
        private const val LIVE_WS_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"

        private val LIVE_MODEL_CHAIN = listOf(
            "models/gemini-2.0-flash-exp",
            "models/gemini-2.0-flash-live-001",
            "models/gemini-2.5-flash-native-audio-preview-09-2025",
        )

        private const val DEFAULT_FEMALE_VOICE = "Aoede"
        private const val DEFAULT_MALE_VOICE = "Charon"

        private const val MIC_SAMPLE_RATE = 16_000
        private const val OUTPUT_SAMPLE_RATE = 24_000

        private const val BARGE_IN_RMS_THRESHOLD = 0.14f
        private const val BARGE_IN_STREAK_FRAMES = 4
        private const val LIVE_PCM_GAIN = 1.65f
        private const val LIVE_TARGET_GAIN_MB = 600
    }
}
