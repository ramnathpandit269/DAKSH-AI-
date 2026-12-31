package com.daksh.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.util.Base64
import com.daksh.assistant.data.ApiKeyEntry
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.SharedHttpClient
import com.daksh.assistant.system.KeepAwakeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class GeminiVoiceOption(
    val voiceName: String,
    val displayName: String,
    val gender: PersonaVoiceGender,
    val styleNote: String,
)

sealed interface GeminiSynthesisResult {
    data class Success(val audioFile: File) : GeminiSynthesisResult
    data class Failure(val httpCode: Int?, val detail: String) : GeminiSynthesisResult
}

/**
 * Gemini Native Audio / TTS client (`gemini-2.5-flash-preview-tts`) using saved Gemini API keys
 * with automatic key rotation and silent instant fallback to offline Android TextToSpeech.
 */
object GeminiTtsClient {

    const val TTS_MODEL = "gemini-3.8-flash-tts"
    const val TTS_MODEL_LITE = "gemini-3.8-flash-lite-tts"
    const val TTS_MODEL_LEGACY_PREVIEW = "gemini-2.5-flash-preview-tts"
    val TTS_MODEL_CHAIN = listOf(
        TTS_MODEL,
        TTS_MODEL_LITE,
        TTS_MODEL_LEGACY_PREVIEW,
    )
    const val SAMPLE_PREVIEW_TEXT = "नमस्ते! मैं आपकी मदद के लिए बिल्कुल तैयार हूँ। बताइए क्या करना है?"

    private const val GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta/models"

    private const val PREFS_NAME = "daksh_gemini_tts_prefs"
    private const val KEY_NATIVE_VOICE_ENABLED = "native_voice_enabled"
    private const val KEY_EXPRESSIVE_MODE_ENABLED = "expressive_mode_enabled"
    private const val KEY_SELECTED_VOICE_NAME = "selected_voice_name"
    private const val KEY_MANUAL_MALE_VOICE = "manual_male_voice"
    private const val KEY_MANUAL_FEMALE_VOICE = "manual_female_voice"

    private const val DEFAULT_MALE_VOICE = "Puck"
    private const val DEFAULT_FEMALE_VOICE = "Aoede"
    private const val DEFAULT_SAMPLE_RATE = 24000
    private const val MAX_ROTATION_ATTEMPTS = 6

    private const val TTS_CONNECT_TIMEOUT_MS = 3000L
    private const val TTS_READ_TIMEOUT_MS = 6500L
    private const val TTS_CALL_TIMEOUT_MS = 7000L

    private const val SAMPLE_PREVIEW_TEMP_NAME = "daksh_gemini_tts_preview"
    private const val ACTIVE_SPEECH_TEMP_NAME = "daksh_gemini_tts_active"

    val AVAILABLE_VOICES: List<GeminiVoiceOption> = listOf(
        GeminiVoiceOption(
            voiceName = "Puck",
            displayName = "Puck",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Warm, friendly & natural conversational voice",
        ),
        GeminiVoiceOption(
            voiceName = "Charon",
            displayName = "Charon",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Calm, steady & informative delivery",
        ),
        GeminiVoiceOption(
            voiceName = "Fenrir",
            displayName = "Fenrir",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Clear, crisp & confident tone",
        ),
        GeminiVoiceOption(
            voiceName = "Orus",
            displayName = "Orus",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Firm, authoritative & balanced tone",
        ),
        GeminiVoiceOption(
            voiceName = "Alnilam",
            displayName = "Alnilam",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Steady, firm & articulate narration",
        ),
        GeminiVoiceOption(
            voiceName = "Enceladus",
            displayName = "Enceladus",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Soft, warm & relaxed delivery",
        ),
        GeminiVoiceOption(
            voiceName = "Umbriel",
            displayName = "Umbriel",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Easy-going, calm & friendly voice",
        ),
        GeminiVoiceOption(
            voiceName = "Achird",
            displayName = "Achird",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Friendly, casual & approachable tone",
        ),
        GeminiVoiceOption(
            voiceName = "Algieba",
            displayName = "Algieba",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Smooth, polished & composed delivery",
        ),
        GeminiVoiceOption(
            voiceName = "Aoede",
            displayName = "Aoede",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Breezy, natural & warm conversational voice",
        ),
        GeminiVoiceOption(
            voiceName = "Kore",
            displayName = "Kore",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Clear, balanced & expressive delivery",
        ),
        GeminiVoiceOption(
            voiceName = "Leda",
            displayName = "Leda",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Gentle, bright & youthful tone",
        ),
        GeminiVoiceOption(
            voiceName = "Zephyr",
            displayName = "Zephyr",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Bright, cheerful & energetic tone",
        ),
        GeminiVoiceOption(
            voiceName = "Autonoe",
            displayName = "Autonoe",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Bright, lively & clear delivery",
        ),
        GeminiVoiceOption(
            voiceName = "Callirrhoe",
            displayName = "Callirrhoe",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Easy-going, relaxed & warm tone",
        ),
        GeminiVoiceOption(
            voiceName = "Despina",
            displayName = "Despina",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Smooth, gentle & poised voice",
        ),
        GeminiVoiceOption(
            voiceName = "Erinome",
            displayName = "Erinome",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Clear, articulate & natural delivery",
        ),
        GeminiVoiceOption(
            voiceName = "Gacrux",
            displayName = "Gacrux",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Mature, calm & reassuring tone",
        ),
        GeminiVoiceOption(
            voiceName = "Laomedeia",
            displayName = "Laomedeia",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Upbeat, warm & friendly voice",
        ),
        GeminiVoiceOption(
            voiceName = "Sulafat",
            displayName = "Sulafat",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Warm, comforting & expressive tone",
        ),
    )

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val initLock = Any()

    @Volatile
    private var prefsInitialized = false

    @Volatile
    private var keyWarmedUp = false

    @Volatile
    private var cachedFallbackGeminiKey: String = ""

    @Volatile
    private var cachedNativeVoiceEnabled: Boolean = true

    @Volatile
    private var cachedExpressiveModeEnabled: Boolean = false

    @Volatile
    private var cachedSelectedVoiceName: String = DEFAULT_MALE_VOICE

    @Volatile
    private var cachedManualMaleVoice: String = ""

    @Volatile
    private var cachedManualFemaleVoice: String = ""

    private val _nativeVoiceEnabledFlow = MutableStateFlow(true)
    val nativeVoiceEnabledFlow: StateFlow<Boolean> = _nativeVoiceEnabledFlow.asStateFlow()

    private val _expressiveModeEnabledFlow = MutableStateFlow(false)
    val expressiveModeEnabledFlow: StateFlow<Boolean> = _expressiveModeEnabledFlow.asStateFlow()

    private val _selectedVoiceNameFlow = MutableStateFlow(DEFAULT_MALE_VOICE)
    val selectedVoiceNameFlow: StateFlow<String> = _selectedVoiceNameFlow.asStateFlow()

    private val _maleVoiceNameFlow = MutableStateFlow(DEFAULT_MALE_VOICE)
    val maleVoiceNameFlow: StateFlow<String> = _maleVoiceNameFlow.asStateFlow()

    private val _femaleVoiceNameFlow = MutableStateFlow(DEFAULT_FEMALE_VOICE)
    val femaleVoiceNameFlow: StateFlow<String> = _femaleVoiceNameFlow.asStateFlow()

    private val ttsHttpClient: OkHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(TTS_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TTS_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(TTS_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(TTS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun initPrefs(context: Context) {
        if (prefsInitialized) return
        synchronized(initLock) {
            if (prefsInitialized) return
            val appCtx = context.applicationContext
            PersonaRegistry.init(appCtx)
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            val nativeEnabled = prefs.getBoolean(KEY_NATIVE_VOICE_ENABLED, true)
            val expressiveEnabled = nativeEnabled && prefs.getBoolean(KEY_EXPRESSIVE_MODE_ENABLED, false)
            val savedVoice = prefs.getString(KEY_SELECTED_VOICE_NAME, "")?.trim().orEmpty()
            val manualMale = prefs.getString(KEY_MANUAL_MALE_VOICE, "")?.trim().orEmpty()
            val manualFemale = prefs.getString(KEY_MANUAL_FEMALE_VOICE, "")?.trim().orEmpty()

            val activeGender = PersonaRegistry.getActiveVoiceGender(appCtx)
            val resolvedVoice = AVAILABLE_VOICES.firstOrNull { it.voiceName == savedVoice }?.voiceName
                ?: defaultVoiceForGender(activeGender)

            val resolvedMale = AVAILABLE_VOICES.firstOrNull { it.voiceName == manualMale && it.gender == PersonaVoiceGender.MALE }?.voiceName
                ?: DEFAULT_MALE_VOICE
            val resolvedFemale = AVAILABLE_VOICES.firstOrNull { it.voiceName == manualFemale && it.gender == PersonaVoiceGender.FEMALE }?.voiceName
                ?: DEFAULT_FEMALE_VOICE

            cachedNativeVoiceEnabled = nativeEnabled
            cachedExpressiveModeEnabled = expressiveEnabled
            cachedSelectedVoiceName = resolvedVoice
            cachedManualMaleVoice = resolvedMale
            cachedManualFemaleVoice = resolvedFemale

            _nativeVoiceEnabledFlow.value = nativeEnabled
            _expressiveModeEnabledFlow.value = expressiveEnabled
            _selectedVoiceNameFlow.value = resolvedVoice
            _maleVoiceNameFlow.value = resolvedMale
            _femaleVoiceNameFlow.value = resolvedFemale
            prefsInitialized = true
        }
    }

    suspend fun warmUpIo(
        context: Context,
        securePrefsManager: SecurePrefsManager? = null,
    ) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (keyWarmedUp && cachedFallbackGeminiKey.isNotEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val manager = securePrefsManager ?: SecurePrefsManager(appCtx)
                val key = manager.getApiKey().trim()
                cachedFallbackGeminiKey = key
                ApiKeyManager.init(appCtx, key)
                keyWarmedUp = true
            }
        }
    }

    fun setNativeVoiceEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val effectiveExpressive = if (!enabled) false else cachedExpressiveModeEnabled

        cachedNativeVoiceEnabled = enabled
        cachedExpressiveModeEnabled = effectiveExpressive
        _nativeVoiceEnabledFlow.value = enabled
        _expressiveModeEnabledFlow.value = effectiveExpressive

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NATIVE_VOICE_ENABLED, enabled)
            .putBoolean(KEY_EXPRESSIVE_MODE_ENABLED, effectiveExpressive)
            .apply()
    }

    fun setExpressiveModeEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val effectiveExpressive = enabled && cachedNativeVoiceEnabled

        cachedExpressiveModeEnabled = effectiveExpressive
        _expressiveModeEnabledFlow.value = effectiveExpressive

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_EXPRESSIVE_MODE_ENABLED, effectiveExpressive)
            .apply()
    }

    fun selectVoiceManual(context: Context, voice: GeminiVoiceOption) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val editor = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        when (voice.gender) {
            PersonaVoiceGender.MALE -> {
                cachedManualMaleVoice = voice.voiceName
                _maleVoiceNameFlow.value = voice.voiceName
                editor.putString(KEY_MANUAL_MALE_VOICE, voice.voiceName)
            }
            PersonaVoiceGender.FEMALE -> {
                cachedManualFemaleVoice = voice.voiceName
                _femaleVoiceNameFlow.value = voice.voiceName
                editor.putString(KEY_MANUAL_FEMALE_VOICE, voice.voiceName)
            }
        }
        editor.apply()

        val activeGender = PersonaRegistry.getActiveVoiceGender(appCtx)
        if (voice.gender == activeGender) {
            applySelectedVoice(appCtx, voice.voiceName)
        }
    }

    fun getVoiceNameForGender(context: Context, gender: PersonaVoiceGender): String {
        initPrefs(context.applicationContext)
        return when (gender) {
            PersonaVoiceGender.MALE -> cachedManualMaleVoice.ifBlank { DEFAULT_MALE_VOICE }
            PersonaVoiceGender.FEMALE -> cachedManualFemaleVoice.ifBlank { DEFAULT_FEMALE_VOICE }
        }
    }

    fun onAvatarGenderChanged(context: Context, targetGender: PersonaVoiceGender) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val manualForGender = when (targetGender) {
            PersonaVoiceGender.MALE -> cachedManualMaleVoice
            PersonaVoiceGender.FEMALE -> cachedManualFemaleVoice
        }
        if (manualForGender.isNotBlank() && AVAILABLE_VOICES.any { it.voiceName == manualForGender }) {
            if (cachedSelectedVoiceName != manualForGender) {
                applySelectedVoice(appCtx, manualForGender)
            }
            return
        }
        val currentOption = AVAILABLE_VOICES.firstOrNull { it.voiceName == cachedSelectedVoiceName }
        if (currentOption != null && currentOption.gender == targetGender) {
            return
        }
        applySelectedVoice(appCtx, defaultVoiceForGender(targetGender))
    }

    fun getEffectiveSelectedVoiceName(context: Context): String {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val activeGender = PersonaRegistry.getActiveVoiceGender(appCtx)
        onAvatarGenderChanged(appCtx, activeGender)
        return cachedSelectedVoiceName.ifBlank { defaultVoiceForGender(activeGender) }
    }

    fun isNativeVoiceEnabled(context: Context): Boolean {
        initPrefs(context.applicationContext)
        return cachedNativeVoiceEnabled
    }

    fun isExpressiveModeEnabled(context: Context): Boolean {
        initPrefs(context.applicationContext)
        return cachedNativeVoiceEnabled && cachedExpressiveModeEnabled
    }

    fun hasAnyGeminiKey(context: Context): Boolean {
        initPrefs(context.applicationContext)
        return ApiKeyManager.hasAnyEnabledKey(ApiProvider.GEMINI) || cachedFallbackGeminiKey.isNotBlank()
    }

    fun isReadyForSpeech(context: Context): Boolean {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        return cachedNativeVoiceEnabled && hasAnyGeminiKey(appCtx)
    }

    fun sanitizeForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        val mathCleaned = com.daksh.assistant.brain.GeminiBrainClient.cleanLatexToUnicode(raw)
        var cleaned = mathCleaned
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("```[\\s\\S]*$"), " ")
            .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
            // Strip raw Android accessibility / view node debug readouts (BTN cls=..., id=..., ViewGroup, bounds=[...])
            .replace(Regex("(?i)\\b(?:BTN|TXT|EDIT|IMG|NODE|CLICK|VIEW|SCROLL)\\s+(?:cls|class|id|txt|desc|bounds)\\s*=[^\\n,;)]*"), " ")
            .replace(Regex("(?i)\\b(?:cls|class|id|bounds|pkg|res)\\s*=\\s*[^\\s,;)]+"), " ")
            .replace(Regex("(?i)\\b(?:android\\.[a-z0-9_.]+|androidx\\.[a-z0-9_.]+|ViewGroup|FrameLayout|LinearLayout|RelativeLayout|ConstraintLayout|RecyclerView|ScrollView|AppCompat[A-Za-z]+)\\b"), " ")
            .replace(Regex("(?i)\\b(?:en|clk|vis|ed)=[01]\\b"), " ")
            .replace(Regex("\\[\\s*\\d+\\s*,\\s*\\d+\\s*(?:-|\\s)\\s*\\d+\\s*,\\s*\\d+\\s*\\]"), " ")
            // Strip accidental leading TTS stage/style directions (e.g., "Say warmly and naturally:")
            .replace(
                Regex(
                    """^(?:\s*(?:say|speak|read)\s+(?:warmly|calmly|softly|firmly|deeply|crisply|smartly|powerfully|confidently|naturally|empathetically|expressively|intensely|sharply|commandingly|clearly|and|in|,)+\s*[:,\-–—]\s*)+""",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            )
            .replace(
                Regex(
                    """(?i)\b(?:say|speak)\s+(?:warmly|calmly|softly|firmly|deeply|crisply|powerfully|naturally|expressively)(?:\s+(?:and|,)\s+(?:warmly|calmly|softly|firmly|deeply|crisply|powerfully|naturally|empathetically|expressively|clearly|commandingly|smartly|intensely))*\s*[:,\-–—]\s*""",
                ),
                "",
            )
            // Trim noisy SEO promotional tails from search snippets
            .replace(Regex("""(?:साथ\s+ही\s+[^।.\n]{0,120}(?:पिछले\s+\d+\s+दिनों|रेट\s+चार्ट|चेक\s+करें|जानें|पढ़ें|यहाँ\s+देखें)[^।.\n]*)"""), " ")
            .replace(Regex("(?i)(?:read\\s+more|click\\s+here|also\\s+check|view\\s+last\\s+\\d+\\s+days|disclaimer\\s*:.*)[^।.\n]*"), " ")
            // Natural spoken math & Greek symbols
            .replace("θ", " थीटा ")
            .replace("α", " अल्फा ")
            .replace("β", " बीटा ")
            .replace("γ", " गामा ")
            .replace("π", " पाई ")
            .replace("√", " स्क्वायर रूट ")
            .replace("×", " गुणा ")
            .replace("÷", " बटा ")
            .replace("±", " प्लस माइनस ")
            .replace("≤", " से कम या बराबर ")
            .replace("≥", " से ज़्यादा या बराबर ")
            .replace("≠", " बराबर नहीं ")
            .replace("≈", " लगभग ")
            .replace("∞", " अनंत ")
            .replace("°", " डिग्री ")
            // Strip stray LaTeX/JSON/markdown punctuation so TTS sounds natural & human
            .replace("$", "")
            .replace("{", "")
            .replace("}", "")
            .replace("\\", "")
            .replace("`", "")
            .replace("_", " ")
            .replace(Regex("\\*+"), "")
            .replace(Regex("(?m)^\\s*#+\\s*"), "")
            .replace("#", "")
            .replace(Regex("(?m)^\\s*[-•*>~]+\\s+"), "")
            .replace("•", " ")
            .replace("~", " ")
            .replace(Regex("[\\p{So}\\p{Cs}]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        // Final guard against empty/punctuation-only leftovers
        if (cleaned.all { !it.isLetterOrDigit() }) cleaned = ""
        return cleaned
    }

    suspend fun synthesizeToAudioFile(
        context: Context,
        text: String,
        moodSourceText: String = text,
        voiceNameOverride: String? = null,
        isPreview: Boolean = false,
        securePrefsManager: SecurePrefsManager? = null,
    ): GeminiSynthesisResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (!keyWarmedUp) {
            warmUpIo(appCtx, securePrefsManager)
        }

        val cleanedText = sanitizeForSpeech(text)
        if (cleanedText.isEmpty()) {
            return@withContext GeminiSynthesisResult.Failure(null, "Empty speech text")
        }

        val candidateEntries = resolveCandidateGeminiKeys()
        if (candidateEntries.isEmpty()) {
            return@withContext GeminiSynthesisResult.Failure(null, "No Gemini API key saved")
        }

        val voiceName = voiceNameOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: getEffectiveSelectedVoiceName(appCtx)
        val promptText = buildTtsPromptText(appCtx, cleanedText, moodSourceText)

        var lastHttpCode: Int? = null
        var lastDetail = "TTS synthesis failed"

        val attempts = candidateEntries.take(MAX_ROTATION_ATTEMPTS.coerceAtLeast(candidateEntries.size))
        for (entry in attempts) {
            val startMs = System.currentTimeMillis()
            val payload = JSONObject()
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", promptText)),
                            ),
                    ),
                )
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put(
                            "speechConfig",
                            JSONObject().put(
                                "voiceConfig",
                                JSONObject().put(
                                    "prebuiltVoiceConfig",
                                    JSONObject().put("voiceName", voiceName),
                                ),
                            ),
                        ),
                )
                .toString()

            var rotateToNextKey = false
            for (modelId in TTS_MODEL_CHAIN) {
                try {
                    val request = Request.Builder()
                        .url("$GEMINI_API_BASE/$modelId:generateContent")
                        .addHeader("x-goog-api-key", entry.keyValue)
                        .addHeader("Content-Type", "application/json")
                        .post(payload.toRequestBody(JSON_MEDIA))
                        .build()

                    ttsHttpClient.newCall(request).execute().use { response ->
                        val rawBody = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            lastHttpCode = response.code
                            lastDetail = extractGeminiError(rawBody).ifBlank { "HTTP ${response.code}" }
                            val isModelUnavailable = response.code == 404 ||
                                lastDetail.contains("not found", ignoreCase = true) ||
                                lastDetail.contains("not supported", ignoreCase = true)
                            if (isModelUnavailable) {
                                // Try next TTS model in chain (3.8-flash-tts -> 3.8-flash-lite-tts -> 2.5-flash-preview-tts)
                                return@use
                            }
                            if (entry.id.isNotBlank()) {
                                ApiKeyManager.markKeyFailed(entry.id, response.code, lastDetail)
                                ApiKeyManager.advanceRoundRobinCursor(ApiProvider.GEMINI, entry.id)
                            }
                            rotateToNextKey = true
                            return@use
                        }

                        val decoded = extractAudioFromResponse(rawBody)
                        if (decoded == null) {
                            lastHttpCode = response.code
                            lastDetail = "No audio returned by $modelId"
                            return@use
                        }

                        val (audioBytes, extension) = decoded
                        val baseName = if (isPreview) SAMPLE_PREVIEW_TEMP_NAME else "${ACTIVE_SPEECH_TEMP_NAME}_${System.nanoTime()}"
                        val outFile = File(appCtx.cacheDir, "$baseName.$extension")
                        val tempFile = File(appCtx.cacheDir, "$baseName.tmp")

                        FileOutputStream(tempFile).use { out ->
                            out.write(audioBytes)
                            out.flush()
                        }
                        if (outFile.exists()) {
                            runCatching { outFile.delete() }
                        }
                        if (!tempFile.renameTo(outFile)) {
                            tempFile.copyTo(outFile, overwrite = true)
                            runCatching { tempFile.delete() }
                        }

                        if (entry.id.isNotBlank()) {
                            ApiKeyManager.markKeySuccess(entry.id, System.currentTimeMillis() - startMs)
                            ApiKeyManager.advanceRoundRobinCursor(ApiProvider.GEMINI, entry.id)
                        }
                        return@withContext GeminiSynthesisResult.Success(outFile)
                    }
                    if (rotateToNextKey) break
                } catch (_: SocketTimeoutException) {
                    lastHttpCode = null
                    lastDetail = "Gemini TTS timeout ($modelId)"
                    if (entry.id.isNotBlank()) {
                        ApiKeyManager.markKeyFailed(entry.id, null, lastDetail)
                        ApiKeyManager.advanceRoundRobinCursor(ApiProvider.GEMINI, entry.id)
                    }
                    break
                } catch (e: IOException) {
                    lastHttpCode = null
                    lastDetail = e.localizedMessage ?: "Network I/O error"
                    break
                } catch (e: Exception) {
                    lastHttpCode = null
                    lastDetail = e.localizedMessage ?: e.javaClass.simpleName
                    break
                }
            }
        }

        GeminiSynthesisResult.Failure(lastHttpCode, lastDetail)
    }

    private fun resolveCandidateGeminiKeys(): List<ApiKeyEntry> {
        val managed = ApiKeyManager.getRoundRobinWorkingKeys(ApiProvider.GEMINI)
            .filter { it.keyValue.isNotBlank() }
        val fallback = cachedFallbackGeminiKey.trim()
        if (fallback.isNotEmpty() && managed.none { it.keyValue == fallback }) {
            return managed + ApiKeyEntry(
                id = "",
                provider = ApiProvider.GEMINI,
                label = "Fallback Gemini",
                keyValue = fallback,
            )
        }
        return managed
    }

    private fun buildTtsPromptText(
        @Suppress("UNUSED_PARAMETER") context: Context,
        cleanedText: String,
        @Suppress("UNUSED_PARAMETER") moodSourceText: String,
    ): String {
        // Never prepend English style directives like "Say warmly and naturally:" because
        // TTS models frequently speak those words literally before Hindi responses.
        return sanitizeForSpeech(cleanedText)
    }

    private fun resolvePersonaDirective(persona: PersonaConfig): String =
        when (persona.id.lowercase()) {
            "ultron" -> "Say deeply, sharply, and commandingly"
            "venom" -> "Say deeply, intensely, and clearly"
            "rudra" -> "Say powerfully, confidently, and clearly"
            "friday" -> "Say crisply, smartly, and warmly"
            "maya" -> "Say warmly, softly, and expressively"
            "jarvis" -> "Say calmly and smartly"
            else -> "Say warmly and naturally"
        }

    private fun extractAudioFromResponse(rawJson: String): Pair<ByteArray, String>? {
        if (rawJson.isBlank()) return null
        return try {
            val root = JSONObject(rawJson)
            val candidates = root.optJSONArray("candidates") ?: return null
            for (c in 0 until candidates.length()) {
                val parts = candidates.optJSONObject(c)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?: continue
                for (p in 0 until parts.length()) {
                    val inlineData = parts.optJSONObject(p)?.optJSONObject("inlineData") ?: continue
                    val base64Data = inlineData.optString("data", "").trim()
                    if (base64Data.isEmpty()) continue
                    val mimeType = inlineData.optString("mimeType", "").lowercase()
                    val rawBytes = Base64.decode(base64Data, Base64.DEFAULT)
                    if (rawBytes.isEmpty()) continue

                    return when {
                        mimeType.contains("mpeg") || mimeType.contains("mp3") -> rawBytes to "mp3"
                        mimeType.contains("ogg") -> rawBytes to "ogg"
                        mimeType.contains("wav") -> rawBytes to "wav"
                        else -> {
                            val sampleRate = parseSampleRate(mimeType)
                            wrapPcm16AsWav(rawBytes, sampleRate) to "wav"
                        }
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun parseSampleRate(mimeType: String): Int {
        val match = Regex("rate=(\\d+)").find(mimeType)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(8000, 48000)
            ?: DEFAULT_SAMPLE_RATE
    }

    private fun wrapPcm16AsWav(pcmData: ByteArray, sampleRate: Int): ByteArray {
        val numChannels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * numChannels * bitsPerSample / 8
        val blockAlign = numChannels * bitsPerSample / 8
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize

        val out = ByteArray(44 + dataSize)
        // "RIFF"
        out[0] = 'R'.code.toByte()
        out[1] = 'I'.code.toByte()
        out[2] = 'F'.code.toByte()
        out[3] = 'F'.code.toByte()
        writeIntLE(out, 4, chunkSize)
        // "WAVE"
        out[8] = 'W'.code.toByte()
        out[9] = 'A'.code.toByte()
        out[10] = 'V'.code.toByte()
        out[11] = 'E'.code.toByte()
        // "fmt "
        out[12] = 'f'.code.toByte()
        out[13] = 'm'.code.toByte()
        out[14] = 't'.code.toByte()
        out[15] = ' '.code.toByte()
        writeIntLE(out, 16, 16) // PCM subchunk size
        writeShortLE(out, 20, 1) // AudioFormat = PCM (1)
        writeShortLE(out, 22, numChannels)
        writeIntLE(out, 24, sampleRate)
        writeIntLE(out, 28, byteRate)
        writeShortLE(out, 32, blockAlign)
        writeShortLE(out, 34, bitsPerSample)
        // "data"
        out[36] = 'd'.code.toByte()
        out[37] = 'a'.code.toByte()
        out[38] = 't'.code.toByte()
        out[39] = 'a'.code.toByte()
        writeIntLE(out, 40, dataSize)
        System.arraycopy(pcmData, 0, out, 44, dataSize)
        return out
    }

    private fun writeIntLE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun extractGeminiError(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return try {
            val root = JSONObject(rawBody)
            root.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { root.optString("message") }
        } catch (_: Exception) {
            ""
        }
    }

    private fun applySelectedVoice(context: Context, voiceName: String) {
        cachedSelectedVoiceName = voiceName
        _selectedVoiceNameFlow.value = voiceName
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_VOICE_NAME, voiceName)
            .apply()
    }

    private fun defaultVoiceForGender(gender: PersonaVoiceGender): String =
        if (gender == PersonaVoiceGender.FEMALE) DEFAULT_FEMALE_VOICE else DEFAULT_MALE_VOICE

    private fun containsAny(lowerText: String, tokens: List<String>): Boolean =
        tokens.any { lowerText.contains(it) }

    private val STRICT_WARNING_CUES = listOf(
        "सावधान", "चेतावनी", "खतरा", "अलर्ट", "ब्लॉक", "सुरक्षा", "अनुमति नहीं",
        "मना है", "गलत पिन", "रोक दिया", "warning", "alert", "danger", "blocked",
        "denied", "critical", "caution", "unauthorized", "upi pin",
    )

    private val STUDY_CODING_CUES = listOf(
        "कोड", "प्रोग्राम", "एरर", "एल्गोरिदम", "फ़ंक्शन", "पढ़ाई", "अध्याय", "गणित",
        "विज्ञान", "इतिहास", "समीकरण", "नोट्स", "कोडिंग", "kotlin", "python", "java",
        "compile", "debug", "algorithm", "function", "study", "exam", "formula",
        "explain", "step by step", "sql", "json", "gradle",
    )

    private val EMOTIONAL_WARM_CUES = listOf(
        "रो ", "रहा हूँ", "रो रही", "रोना", "दुख", "दुखी", "उदास", "माफ़", "क्षमा",
        "अफ़सोस", "चिंता", "घबरा", "दिल ", "प्यार", "खुश", "बधाई", "वाह", "शानदार",
        "गर्व", "हिम्मत", "साथ हूँ", "परेशान मत", "बहुत अच्छा", "sorry", "sad", "cry",
        "crying", "tears", "hurt", "miss you", "love", "happy", "excited", "congrat",
        "worried", "comfort",
    )
}

/**
 * Lifecycle-safe MediaPlayer wrapper for Gemini voice previews in Settings.
 */
class GeminiVoicePreviewPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val wakeToken = "gemini_tts_preview:${System.identityHashCode(this)}"
    private val lock = Any()
    private val released = AtomicBoolean(false)

    private var player: MediaPlayer? = null
    private var enhancer: LoudnessEnhancer? = null
    private var activeFile: File? = null

    fun playFile(
        file: File,
        onStarted: () -> Unit,
        onEnded: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (released.get() || !file.exists() || file.length() <= 0L) {
            onError("Audio preview file could not be prepared.")
            return
        }
        stop(deleteFile = false)

        val mp = MediaPlayer()
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        synchronized(lock) {
            if (released.get()) {
                runCatching { mp.release() }
                return
            }
            player = mp
            activeFile = file
        }

        try {
            mp.setAudioAttributes(attrs)
            mp.setVolume(1.0f, 1.0f)
            mp.setDataSource(file.absolutePath)
            mp.setOnPreparedListener { readyPlayer ->
                if (released.get()) {
                    stop(deleteFile = true)
                    return@setOnPreparedListener
                }
                runCatching {
                    val le = LoudnessEnhancer(readyPlayer.audioSessionId)
                    le.setTargetGain(550)
                    le.enabled = true
                    synchronized(lock) {
                        enhancer?.release()
                        enhancer = le
                    }
                }
                runCatching { readyPlayer.setVolume(1.0f, 1.0f) }
                KeepAwakeController.setActive(appContext, wakeToken, true, holdWakeLock = true)
                onStarted()
                runCatching { readyPlayer.start() }.onFailure { err ->
                    stop(deleteFile = true)
                    onError(err.localizedMessage ?: "Unable to play preview audio.")
                }
            }
            mp.setOnCompletionListener {
                stop(deleteFile = true)
                onEnded()
            }
            mp.setOnErrorListener { _, what, extra ->
                stop(deleteFile = true)
                onError("MediaPlayer error ($what/$extra)")
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            stop(deleteFile = true)
            onError(e.localizedMessage ?: "Unable to start preview audio.")
        }
    }

    fun stop(deleteFile: Boolean = true) {
        val toRelease: MediaPlayer?
        val enhancerToRelease: LoudnessEnhancer?
        val fileToClean: File?
        synchronized(lock) {
            toRelease = player
            enhancerToRelease = enhancer
            fileToClean = activeFile
            player = null
            enhancer = null
            activeFile = null
        }
        KeepAwakeController.setActive(appContext, wakeToken, false)
        if (enhancerToRelease != null) {
            runCatching { enhancerToRelease.release() }
        }
        if (toRelease != null) {
            runCatching {
                if (toRelease.isPlaying) {
                    toRelease.stop()
                }
            }
            runCatching { toRelease.reset() }
            runCatching { toRelease.release() }
        }
        if (deleteFile) {
            runCatching { fileToClean?.delete() }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        stop(deleteFile = true)
    }
}
