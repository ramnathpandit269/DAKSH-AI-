package com.daksh.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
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

enum class DakshVoiceProvider(val id: String, val label: String) {
    OFFLINE("offline", "Offline / Phone TTS"),
    ELEVENLABS("elevenlabs", "ElevenLabs Human Voice"),
    ;

    companion object {
        fun fromId(raw: String?): DakshVoiceProvider =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: OFFLINE
    }
}

data class ElevenLabsVoice(
    val voiceId: String,
    val name: String,
    val gender: String, // "male", "female", or ""
    val genderLabel: String,
    val subtitleLabel: String,
)

data class ElevenLabsVoicesLoadResult(
    val success: Boolean,
    val statusText: String,
    val voices: List<ElevenLabsVoice>,
    val httpCode: Int? = null,
)

data class ElevenLabsSynthesisProfile(
    val modelId: String,
    val stability: Double,
    val similarityBoost: Double,
    val style: Double?,
    val moodLabel: String,
)

sealed interface ElevenLabsSynthesisResult {
    data class Success(val audioFile: File) : ElevenLabsSynthesisResult
    data class Failure(val httpCode: Int?, val detail: String) : ElevenLabsSynthesisResult
}

/**
 * Credit-saving BYOK ElevenLabs TTS client + linked switch preferences.
 * - Both `humanVoiceEnabled` (इंसानी आवाज़) and `feelingsModeEnabled` (फीलिंग्स / इमोशन मोड) default to OFF (false).
 * - When `humanVoiceEnabled` is OFF -> 0 API credits used, always offline Android / Sherpa-ONNX TTS.
 * - Turning `feelingsModeEnabled` ON automatically enables `humanVoiceEnabled`.
 * - Turning `humanVoiceEnabled` OFF automatically disables `feelingsModeEnabled`.
 * - Natural Mode uses `eleven_multilingual_v2`; Feelings Demo Mode uses `eleven_v3` with per-avatar + reply mood tuning.
 * - Strict timeout + silent immediate fallback to offline TTS on blank key, 401/402/429, error, or timeout.
 */
object ElevenLabsTtsClient {

    const val MODEL_MULTILINGUAL_V2 = "eleven_multilingual_v2"
    const val MODEL_FLASH_V2_5 = "eleven_flash_v2_5"
    const val MODEL_V3 = "eleven_v3"
    const val SAMPLE_PREVIEW_TEXT = "Hello, I am ready to assist you with fast, natural voice playback."
    const val ELEVENLABS_KEYS_URL = "https://elevenlabs.io/app/settings/api-keys"

    private const val PREFS_NAME = "daksh_elevenlabs_prefs"
    private const val KEY_HUMAN_VOICE_ENABLED = "human_voice_enabled"
    private const val KEY_FEELINGS_MODE_ENABLED = "feelings_mode_enabled"
    private const val KEY_SELECTED_VOICE_ID = "selected_voice_id"
    private const val KEY_SELECTED_VOICE_NAME = "selected_voice_name"
    private const val KEY_MANUAL_MALE_VOICE_ID = "manual_male_voice_id"
    private const val KEY_MANUAL_FEMALE_VOICE_ID = "manual_female_voice_id"
    private const val KEY_CACHED_VOICES_JSON = "cached_voices_json"

    private const val VOICES_ENDPOINT = "https://api.elevenlabs.io/v1/voices"
    private const val TTS_ENDPOINT_BASE = "https://api.elevenlabs.io/v1/text-to-speech"
    private const val STRICT_TTS_TIMEOUT_MS = 4000L
    private const val ACTIVE_SPEECH_TEMP_NAME = "daksh_elevenlabs_tts_active.mp3"
    private const val SAMPLE_PREVIEW_TEMP_NAME = "daksh_elevenlabs_preview.mp3"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val initLock = Any()

    @Volatile
    private var prefsInitialized = false

    @Volatile
    private var keyWarmedUp = false

    @Volatile
    private var cachedApiKey: String = ""

    @Volatile
    private var cachedHumanVoiceEnabled: Boolean = false

    @Volatile
    private var cachedFeelingsModeEnabled: Boolean = false

    @Volatile
    private var cachedSelectedVoiceId: String = ""

    @Volatile
    private var cachedSelectedVoiceName: String = ""

    @Volatile
    private var cachedManualMaleVoiceId: String = ""

    @Volatile
    private var cachedManualFemaleVoiceId: String = ""

    private val _humanVoiceEnabledFlow = MutableStateFlow(false)
    val humanVoiceEnabledFlow: StateFlow<Boolean> = _humanVoiceEnabledFlow.asStateFlow()

    private val _feelingsModeEnabledFlow = MutableStateFlow(false)
    val feelingsModeEnabledFlow: StateFlow<Boolean> = _feelingsModeEnabledFlow.asStateFlow()

    private val _providerFlow = MutableStateFlow(DakshVoiceProvider.OFFLINE)
    val providerFlow: StateFlow<DakshVoiceProvider> = _providerFlow.asStateFlow()

    private val _hasSavedKeyFlow = MutableStateFlow(false)
    val hasSavedKeyFlow: StateFlow<Boolean> = _hasSavedKeyFlow.asStateFlow()

    private val _savedKeyFlow = MutableStateFlow("")
    val savedKeyFlow: StateFlow<String> = _savedKeyFlow.asStateFlow()

    private val _selectedVoiceIdFlow = MutableStateFlow("")
    val selectedVoiceIdFlow: StateFlow<String> = _selectedVoiceIdFlow.asStateFlow()

    private val _selectedVoiceNameFlow = MutableStateFlow("")
    val selectedVoiceNameFlow: StateFlow<String> = _selectedVoiceNameFlow.asStateFlow()

    private val _voicesFlow = MutableStateFlow<List<ElevenLabsVoice>>(emptyList())
    val voicesFlow: StateFlow<List<ElevenLabsVoice>> = _voicesFlow.asStateFlow()

    // Strict 4-second client sharing the warm connection pool.
    private val ttsHttpClient: OkHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(STRICT_TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(STRICT_TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(STRICT_TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(STRICT_TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val voicesHttpClient: OkHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(STRICT_TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(STRICT_TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(5000L, TimeUnit.MILLISECONDS)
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

            // Both switches strictly default to OFF (false) to save API credits.
            val humanEnabled = prefs.getBoolean(KEY_HUMAN_VOICE_ENABLED, false)
            val feelingsEnabled = humanEnabled && prefs.getBoolean(KEY_FEELINGS_MODE_ENABLED, false)
            val voiceId = prefs.getString(KEY_SELECTED_VOICE_ID, "")?.trim().orEmpty()
            val voiceName = prefs.getString(KEY_SELECTED_VOICE_NAME, "")?.trim().orEmpty()
            val manualMale = prefs.getString(KEY_MANUAL_MALE_VOICE_ID, "")?.trim().orEmpty()
            val manualFemale = prefs.getString(KEY_MANUAL_FEMALE_VOICE_ID, "")?.trim().orEmpty()
            val loadedVoices = parseCachedVoices(prefs.getString(KEY_CACHED_VOICES_JSON, null))

            cachedHumanVoiceEnabled = humanEnabled
            cachedFeelingsModeEnabled = feelingsEnabled
            cachedSelectedVoiceId = voiceId
            cachedSelectedVoiceName = voiceName
            cachedManualMaleVoiceId = manualMale
            cachedManualFemaleVoiceId = manualFemale

            _humanVoiceEnabledFlow.value = humanEnabled
            _feelingsModeEnabledFlow.value = feelingsEnabled
            _providerFlow.value = if (humanEnabled) DakshVoiceProvider.ELEVENLABS else DakshVoiceProvider.OFFLINE
            _selectedVoiceIdFlow.value = voiceId
            _selectedVoiceNameFlow.value = voiceName
            _voicesFlow.value = loadedVoices
            prefsInitialized = true
        }
    }

    suspend fun warmUpIo(
        context: Context,
        securePrefsManager: SecurePrefsManager? = null,
    ) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (keyWarmedUp && cachedApiKey.isNotEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val manager = securePrefsManager ?: SecurePrefsManager(appCtx)
                val key = manager.getElevenLabsApiKey().trim()
                cachedApiKey = key
                _savedKeyFlow.value = key
                _hasSavedKeyFlow.value = key.isNotEmpty()
                keyWarmedUp = true
            }
        }
    }

    /**
     * Linked Toggle 1: इंसानी आवाज़ (ElevenLabs)
     * Turning this OFF automatically turns Feelings / Emotion Mode OFF too.
     */
    fun setHumanVoiceEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val effectiveFeelings = if (!enabled) false else cachedFeelingsModeEnabled

        cachedHumanVoiceEnabled = enabled
        cachedFeelingsModeEnabled = effectiveFeelings
        _humanVoiceEnabledFlow.value = enabled
        _feelingsModeEnabledFlow.value = effectiveFeelings
        _providerFlow.value = if (enabled) DakshVoiceProvider.ELEVENLABS else DakshVoiceProvider.OFFLINE

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HUMAN_VOICE_ENABLED, enabled)
            .putBoolean(KEY_FEELINGS_MODE_ENABLED, effectiveFeelings)
            .apply()
    }

    /**
     * Linked Toggle 2: Feelings & Emotion Mode (Demo)
     * Disabled when Master Toggle is OFF. Turning Master Toggle OFF also turns this OFF.
     */
    fun setFeelingsModeEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val effectiveFeelings = enabled && cachedHumanVoiceEnabled

        cachedFeelingsModeEnabled = effectiveFeelings
        _feelingsModeEnabledFlow.value = effectiveFeelings

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FEELINGS_MODE_ENABLED, effectiveFeelings)
            .apply()
    }

    fun setVoiceProvider(context: Context, provider: DakshVoiceProvider) {
        setHumanVoiceEnabled(context, provider == DakshVoiceProvider.ELEVENLABS)
    }

    suspend fun saveApiKeyIo(
        context: Context,
        rawKey: String,
        securePrefsManager: SecurePrefsManager? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val cleaned = rawKey.trim()
        runCatching {
            val manager = securePrefsManager ?: SecurePrefsManager(appCtx)
            manager.saveElevenLabsApiKey(cleaned)
            cachedApiKey = cleaned
            _savedKeyFlow.value = cleaned
            _hasSavedKeyFlow.value = cleaned.isNotEmpty()
            keyWarmedUp = true
            true
        }.getOrDefault(false)
    }

    /**
     * Manual override when user taps a voice row in Settings.
     * Saves both active selection and manual override for the active avatar's gender.
     */
    fun selectVoiceManual(context: Context, voice: ElevenLabsVoice) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val activeGender = PersonaRegistry.getActiveVoiceGender(appCtx)
        applySelectedVoice(appCtx, voice)
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        when (activeGender) {
            PersonaVoiceGender.MALE -> {
                cachedManualMaleVoiceId = voice.voiceId
                prefs.putString(KEY_MANUAL_MALE_VOICE_ID, voice.voiceId)
            }
            PersonaVoiceGender.FEMALE -> {
                cachedManualFemaleVoiceId = voice.voiceId
                prefs.putString(KEY_MANUAL_FEMALE_VOICE_ID, voice.voiceId)
            }
        }
        prefs.apply()
    }

    /**
     * Called when floating-bubble avatar or its chosen gender (`पुरुष` <-> `महिला`) changes,
     * automatically syncing to the matching male/female ElevenLabs voice.
     */
    fun onAvatarGenderChanged(context: Context, targetGender: PersonaVoiceGender) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val voices = _voicesFlow.value
        if (voices.isEmpty()) return

        val desiredGenderTag = targetGender.toElevenLabsGenderTag()
        val manualIdForGender = when (targetGender) {
            PersonaVoiceGender.MALE -> cachedManualMaleVoiceId
            PersonaVoiceGender.FEMALE -> cachedManualFemaleVoiceId
        }

        // If user already chose a manual override specifically for this gender and it exists, use it
        val manualMatch = voices.firstOrNull { it.voiceId == manualIdForGender }
        if (manualMatch != null) {
            if (cachedSelectedVoiceId != manualMatch.voiceId) {
                applySelectedVoice(appCtx, manualMatch)
            }
            return
        }

        // If current voice already strictly matches targetGender, keep it
        val currentVoice = voices.firstOrNull { it.voiceId == cachedSelectedVoiceId }
        if (currentVoice != null && currentVoice.gender == desiredGenderTag) {
            return
        }

        // Otherwise auto-match strict male/female voice
        val autoMatched = findBestAutoMatchedVoice(voices, targetGender)
        if (autoMatched != null) {
            applySelectedVoice(appCtx, autoMatched)
        }
    }

    fun getEffectiveSelectedVoiceId(context: Context): String {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val voices = _voicesFlow.value
        if (voices.isNotEmpty()) {
            val activeGender = PersonaRegistry.getActiveVoiceGender(appCtx)
            onAvatarGenderChanged(appCtx, activeGender)
        }
        return cachedSelectedVoiceId
    }

    fun isHumanVoiceEnabled(context: Context): Boolean {
        initPrefs(context.applicationContext)
        return cachedHumanVoiceEnabled
    }

    fun isFeelingsModeEnabled(context: Context): Boolean {
        initPrefs(context.applicationContext)
        return cachedHumanVoiceEnabled && cachedFeelingsModeEnabled
    }

    fun getCurrentProvider(context: Context): DakshVoiceProvider {
        initPrefs(context.applicationContext)
        return if (cachedHumanVoiceEnabled) DakshVoiceProvider.ELEVENLABS else DakshVoiceProvider.OFFLINE
    }

    fun getCachedApiKey(): String = cachedApiKey

    fun getSelectedVoiceId(context: Context): String = getEffectiveSelectedVoiceId(context)

    fun isReadyForSpeech(context: Context): Boolean {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        return cachedHumanVoiceEnabled &&
            cachedApiKey.isNotBlank() &&
            getEffectiveSelectedVoiceId(appCtx).isNotBlank()
    }

    /**
     * Resolves Natural Hindi Mode (`eleven_multilingual_v2`) vs Feelings Demo Mode (`eleven_v3`)
     * based on the active floating-bubble avatar + detected reply emotion.
     */
    fun resolveSynthesisProfile(
        context: Context,
        moodSourceText: String,
    ): ElevenLabsSynthesisProfile {
        val appCtx = context.applicationContext
        initPrefs(appCtx)

        if (!cachedFeelingsModeEnabled) {
            // Natural Hindi Mode: sweet, smooth, conversational delivery
            return ElevenLabsSynthesisProfile(
                modelId = MODEL_MULTILINGUAL_V2,
                stability = 0.42,
                similarityBoost = 0.78,
                style = 0.35,
                moodLabel = "Natural Hindi (eleven_multilingual_v2)",
            )
        }

        // Feelings / Emotion Mode (eleven_v3)
        val persona = PersonaRegistry.getActivePersona(appCtx)
        val lower = moodSourceText.lowercase()

        val isSadEmotionalWarmCue = containsAny(lower, EMOTIONAL_WARM_EXCITED_CUES)
        val isStrictWarningCue = containsAny(lower, STRICT_WARNING_CUES)
        val isStudyCodingCue = containsAny(lower, STUDY_CODING_CUES)

        return when {
            isSadEmotionalWarmCue -> ElevenLabsSynthesisProfile(
                modelId = MODEL_V3,
                stability = 0.30,
                similarityBoost = 0.82,
                style = 0.75,
                moodLabel = "Expressive / Emotional",
            )
            isStrictWarningCue -> ElevenLabsSynthesisProfile(
                modelId = MODEL_V3,
                stability = 0.75,
                similarityBoost = 0.80,
                style = 0.25,
                moodLabel = "Strict / Warning",
            )
            isStudyCodingCue -> ElevenLabsSynthesisProfile(
                modelId = MODEL_V3,
                stability = 0.60,
                similarityBoost = 0.78,
                style = 0.20,
                moodLabel = "Calm / Smart",
            )
            else -> resolveAvatarDefaultFeelingsProfile(persona)
        }
    }

    private fun resolveAvatarDefaultFeelingsProfile(persona: PersonaConfig): ElevenLabsSynthesisProfile {
        return when (persona.id.lowercase()) {
            "ultron", "rudra" -> ElevenLabsSynthesisProfile(
                modelId = MODEL_V3,
                stability = 0.75,
                similarityBoost = 0.80,
                style = 0.25,
                moodLabel = "Commanding (${persona.codeName})",
            )
            "jarvis" -> ElevenLabsSynthesisProfile(
                modelId = MODEL_V3,
                stability = 0.60,
                similarityBoost = 0.78,
                style = 0.20,
                moodLabel = "Calm / Smart (${persona.codeName})",
            )
            else -> ElevenLabsSynthesisProfile(
                modelId = MODEL_V3,
                stability = 0.30,
                similarityBoost = 0.82,
                style = 0.75,
                moodLabel = "Warm / Expressive (${persona.codeName})",
            )
        }
    }

    suspend fun verifyAndLoadVoices(
        context: Context,
        overrideApiKey: String? = null,
        securePrefsManager: SecurePrefsManager? = null,
    ): ElevenLabsVoicesLoadResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (!keyWarmedUp) {
            warmUpIo(appCtx, securePrefsManager)
        }
        val key = overrideApiKey?.trim()?.takeIf { it.isNotEmpty() } ?: cachedApiKey.trim()
        if (key.isEmpty()) {
            return@withContext ElevenLabsVoicesLoadResult(
                success = false,
                statusText = "Invalid Key: Enter your ElevenLabs API key first.",
                voices = _voicesFlow.value,
            )
        }

        try {
            val request = Request.Builder()
                .url(VOICES_ENDPOINT)
                .addHeader("xi-api-key", key)
                .addHeader("Accept", "application/json")
                .get()
                .build()

            voicesHttpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiDetail = extractElevenLabsError(rawBody)
                    val categoryPrefix = when (response.code) {
                        401, 403 -> "Invalid Key"
                        402, 429 -> "Quota Limit"
                        else -> "HTTP ${response.code}"
                    }
                    val detail = apiDetail.ifBlank {
                        when (response.code) {
                            401 -> "Unauthorized API key"
                            402 -> "Plan or credit limit reached"
                            403 -> "Missing Voices (Read) permission"
                            429 -> "Rate limit or quota exhausted"
                            else -> "Request failed"
                        }
                    }
                    return@withContext ElevenLabsVoicesLoadResult(
                        success = false,
                        statusText = "$categoryPrefix: ${detail.take(90)}",
                        voices = _voicesFlow.value,
                        httpCode = response.code,
                    )
                }

                val parsedVoices = parseVoicesApiResponse(rawBody)
                if (parsedVoices.isEmpty()) {
                    return@withContext ElevenLabsVoicesLoadResult(
                        success = false,
                        statusText = "Ready, but no voices were returned for this key.",
                        voices = emptyList(),
                        httpCode = response.code,
                    )
                }

                if (!overrideApiKey.isNullOrBlank()) {
                    saveApiKeyIo(appCtx, key, securePrefsManager)
                }
                cacheVoices(appCtx, parsedVoices)

                // Clear stale manual overrides on fresh verify and strictly auto-match active avatar gender
                clearManualOverrides(appCtx)
                val activePersona = PersonaRegistry.getActivePersona(appCtx)
                val activeGender = PersonaRegistry.getActiveVoiceGender(appCtx)
                val autoMatched = findBestAutoMatchedVoice(parsedVoices, activeGender)
                    ?: parsedVoices.first()
                applySelectedVoice(appCtx, autoMatched)

                val genderLabelEn = if (activeGender == PersonaVoiceGender.FEMALE) "Female" else "Male"
                ElevenLabsVoicesLoadResult(
                    success = true,
                    statusText = "Ready: ${parsedVoices.size} voices loaded · ${activePersona.codeName} ($genderLabelEn) → ${autoMatched.name}",
                    voices = parsedVoices,
                    httpCode = response.code,
                )
            }
        } catch (_: SocketTimeoutException) {
            ElevenLabsVoicesLoadResult(
                success = false,
                statusText = "Network Error: Connection timed out after 4s.",
                voices = _voicesFlow.value,
            )
        } catch (e: IOException) {
            ElevenLabsVoicesLoadResult(
                success = false,
                statusText = "Network Error: ${e.localizedMessage?.take(70) ?: "Check your internet connection"}",
                voices = _voicesFlow.value,
            )
        } catch (e: Exception) {
            ElevenLabsVoicesLoadResult(
                success = false,
                statusText = "Network Error: ${e.localizedMessage?.take(70) ?: e.javaClass.simpleName}",
                voices = _voicesFlow.value,
            )
        }
    }

    fun sanitizeForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("```[\\s\\S]*$"), " ")
            .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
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
    }

    /**
     * Synthesizes [text] via ElevenLabs (`eleven_multilingual_v2` or `eleven_v3` in Feelings Mode)
     * into a reused cache file.
     * Returns Failure immediately on blank key/voice, HTTP 401/402/429, network error, or timeout
     * so caller silently falls back to offline Android / Sherpa-ONNX TTS.
     */
    suspend fun synthesizeToTempFile(
        context: Context,
        text: String,
        voiceId: String,
        overrideApiKey: String? = null,
        moodSourceText: String = text,
        isPreview: Boolean = false,
        securePrefsManager: SecurePrefsManager? = null,
    ): ElevenLabsSynthesisResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (!keyWarmedUp) {
            warmUpIo(appCtx, securePrefsManager)
        }

        val cleanedText = sanitizeForSpeech(text)
        val targetVoiceId = voiceId.trim()
        val apiKey = overrideApiKey?.trim()?.takeIf { it.isNotEmpty() } ?: cachedApiKey.trim()

        if (cleanedText.isEmpty() || targetVoiceId.isEmpty() || apiKey.isEmpty()) {
            return@withContext ElevenLabsSynthesisResult.Failure(null, "Missing key, voice, or text")
        }

        val profile = resolveSynthesisProfile(appCtx, moodSourceText)
        val outFile = File(
            appCtx.cacheDir,
            if (isPreview) SAMPLE_PREVIEW_TEMP_NAME else ACTIVE_SPEECH_TEMP_NAME,
        )

        try {
            val voiceSettingsJson = JSONObject()
                .put("stability", profile.stability)
                .put("similarity_boost", profile.similarityBoost)
                .put("use_speaker_boost", true)
            if (profile.style != null) {
                voiceSettingsJson.put("style", profile.style)
            }

            val payload = JSONObject()
                .put("text", cleanedText)
                .put("model_id", profile.modelId)
                .put("voice_settings", voiceSettingsJson)
                .toString()

            val request = Request.Builder()
                .url("$TTS_ENDPOINT_BASE/$targetVoiceId?output_format=mp3_44100_128")
                .addHeader("xi-api-key", apiKey)
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "audio/mpeg")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()

            ttsHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    val detail = extractElevenLabsError(errBody).ifBlank { "HTTP ${response.code}" }
                    return@withContext ElevenLabsSynthesisResult.Failure(response.code, detail)
                }

                val body = response.body
                    ?: return@withContext ElevenLabsSynthesisResult.Failure(response.code, "Empty audio body")

                val tempWriteFile = File(appCtx.cacheDir, "${outFile.name}.tmp")
                var totalBytes = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tempWriteFile).use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            totalBytes += read
                        }
                        output.flush()
                    }
                }
                if (totalBytes < 256L) {
                    runCatching { tempWriteFile.delete() }
                    return@withContext ElevenLabsSynthesisResult.Failure(response.code, "Invalid audio payload")
                }
                if (outFile.exists()) {
                    runCatching { outFile.delete() }
                }
                if (!tempWriteFile.renameTo(outFile)) {
                    tempWriteFile.copyTo(outFile, overwrite = true)
                    runCatching { tempWriteFile.delete() }
                }
                ElevenLabsSynthesisResult.Success(outFile)
            }
        } catch (_: SocketTimeoutException) {
            ElevenLabsSynthesisResult.Failure(null, "4s timeout")
        } catch (e: IOException) {
            ElevenLabsSynthesisResult.Failure(null, e.localizedMessage ?: "Network I/O error")
        } catch (e: Exception) {
            ElevenLabsSynthesisResult.Failure(null, e.localizedMessage ?: e.javaClass.simpleName)
        }
    }

    fun filterVoicesForGender(
        voices: List<ElevenLabsVoice>,
        targetGender: PersonaVoiceGender,
    ): List<ElevenLabsVoice> {
        val targetTag = targetGender.toElevenLabsGenderTag()
        val matched = voices.filter { it.gender == targetTag }
        return matched.ifEmpty { voices }
    }

    private fun findBestAutoMatchedVoice(
        voices: List<ElevenLabsVoice>,
        targetGender: PersonaVoiceGender,
    ): ElevenLabsVoice? {
        if (voices.isEmpty()) return null
        val targetTag = targetGender.toElevenLabsGenderTag()
        val genderMatches = voices.filter { it.gender == targetTag }
        val pool = genderMatches.ifEmpty { voices }
        return pool.firstOrNull {
            it.subtitleLabel.contains("hindi", ignoreCase = true) ||
                it.subtitleLabel.contains("indian", ignoreCase = true)
        } ?: pool.firstOrNull()
    }

    private fun applySelectedVoice(context: Context, voice: ElevenLabsVoice) {
        cachedSelectedVoiceId = voice.voiceId
        cachedSelectedVoiceName = voice.name
        _selectedVoiceIdFlow.value = voice.voiceId
        _selectedVoiceNameFlow.value = voice.name
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_VOICE_ID, voice.voiceId)
            .putString(KEY_SELECTED_VOICE_NAME, voice.name)
            .apply()
    }

    private fun clearManualOverrides(context: Context) {
        cachedManualMaleVoiceId = ""
        cachedManualFemaleVoiceId = ""
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_MANUAL_MALE_VOICE_ID)
            .remove(KEY_MANUAL_FEMALE_VOICE_ID)
            .apply()
    }

    private fun PersonaVoiceGender.toElevenLabsGenderTag(): String =
        if (this == PersonaVoiceGender.FEMALE) "female" else "male"

    private fun parseVoicesApiResponse(rawJson: String): List<ElevenLabsVoice> {
        return try {
            val root = JSONObject(rawJson)
            val arr = root.optJSONArray("voices") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("voice_id", "").trim()
                    val name = obj.optString("name", "").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    val category = obj.optString("category", "").trim()
                    val labelsObj = obj.optJSONObject("labels")
                    val genderRaw = labelsObj?.optString("gender", "")?.trim().orEmpty()
                    val normalizedGender = when (genderRaw.lowercase()) {
                        "male", "m", "man" -> "male"
                        "female", "f", "woman" -> "female"
                        else -> ""
                    }
                    val accentRaw = labelsObj?.optString("accent", "")?.trim().orEmpty()
                    val descRaw = labelsObj?.optString("description", "")?.trim().orEmpty()
                    val useCaseRaw = labelsObj?.optString("use_case", "")?.trim().orEmpty()
                    val languageRaw = labelsObj?.optString("language", "")?.trim().orEmpty()

                    val genderDisplay = genderRaw.replaceFirstChar { it.uppercase() }
                    val subtitleParts = listOfNotNull(
                        genderDisplay.takeIf { it.isNotEmpty() },
                        accentRaw.replaceFirstChar { it.uppercase() }.takeIf { it.isNotEmpty() },
                        languageRaw.replaceFirstChar { it.uppercase() }.takeIf { it.isNotEmpty() },
                        descRaw.replaceFirstChar { it.uppercase() }.takeIf { it.isNotEmpty() },
                        useCaseRaw.replace("_", " ").replaceFirstChar { it.uppercase() }.takeIf { it.isNotEmpty() },
                        category.replaceFirstChar { it.uppercase() }.takeIf { it.isNotEmpty() },
                    ).distinct().take(3)

                    add(
                        ElevenLabsVoice(
                            voiceId = id,
                            name = name,
                            gender = normalizedGender,
                            genderLabel = genderDisplay.ifBlank {
                                category.replaceFirstChar { it.uppercase() }.ifBlank { "Voice" }
                            },
                            subtitleLabel = subtitleParts.joinToString(" · ").ifBlank { "ElevenLabs Voice" },
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun cacheVoices(context: Context, voices: List<ElevenLabsVoice>) {
        _voicesFlow.value = voices
        val arr = JSONArray()
        for (v in voices) {
            arr.put(
                JSONObject()
                    .put("voiceId", v.voiceId)
                    .put("name", v.name)
                    .put("gender", v.gender)
                    .put("genderLabel", v.genderLabel)
                    .put("subtitleLabel", v.subtitleLabel),
            )
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CACHED_VOICES_JSON, arr.toString())
            .apply()
    }

    private fun parseCachedVoices(raw: String?): List<ElevenLabsVoice> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("voiceId", "").trim()
                    val name = obj.optString("name", "").trim()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        val genderLabel = obj.optString("genderLabel", "Voice")
                        val rawGender = obj.optString("gender", "").trim().lowercase()
                        val inferredGender = rawGender.ifBlank {
                            when (genderLabel.trim().lowercase()) {
                                "male" -> "male"
                                "female" -> "female"
                                else -> ""
                            }
                        }
                        add(
                            ElevenLabsVoice(
                                voiceId = id,
                                name = name,
                                gender = inferredGender,
                                genderLabel = genderLabel,
                                subtitleLabel = obj.optString("subtitleLabel", "ElevenLabs Voice"),
                            ),
                        )
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun extractElevenLabsError(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return try {
            val root = JSONObject(rawBody)
            val detail = root.opt("detail")
            when (detail) {
                is JSONObject -> detail.optString("message").ifBlank { detail.optString("status") }
                is String -> detail
                else -> root.optString("message").ifBlank { root.optString("error") }
            }
        } catch (_: Exception) {
            ""
        }
    }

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

    private val EMOTIONAL_WARM_EXCITED_CUES = listOf(
        "रो ", "रहा हूँ", "रो रही", "रोना", "दुख", "दुखी", "उदास", "माफ़", "क्षमा",
        "अफ़सोस", "चिंता", "घबरा", "दिल ", "प्यार", "खुश", "बधाई", "वाह", "शानदार",
        "गर्व", "हिम्मत", "साथ हूँ", "परेशान मत", "बहुत अच्छा", "sorry", "sad", "cry",
        "crying", "tears", "hurt", "miss you", "love", "happy", "excited", "congrat",
        "worried", "comfort", "😢", "😭", "😔", "💔", "❤️", "🎉",
    )
}

/**
 * Clean, lifecycle-safe MediaPlayer wrapper for ElevenLabs sample preview (`▶`) in Settings,
 * holding KeepAwakeController during playback and auto-cleaning the temp file on completion/error/cancel.
 */
class ElevenLabsPreviewPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val wakeToken = "elevenlabs_preview:${System.identityHashCode(this)}"
    private val lock = Any()
    private val released = AtomicBoolean(false)

    private var player: MediaPlayer? = null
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
            .setUsage(AudioAttributes.USAGE_MEDIA)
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
            @Suppress("DEPRECATION")
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
            mp.setDataSource(file.absolutePath)
            mp.setOnPreparedListener { readyPlayer ->
                if (released.get()) {
                    stop(deleteFile = true)
                    return@setOnPreparedListener
                }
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
        val fileToClean: File?
        synchronized(lock) {
            toRelease = player
            fileToClean = activeFile
            player = null
            activeFile = null
        }
        KeepAwakeController.setActive(appContext, wakeToken, false)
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
