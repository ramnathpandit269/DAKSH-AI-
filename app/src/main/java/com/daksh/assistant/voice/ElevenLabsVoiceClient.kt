package com.daksh.assistant.voice

import android.content.Context
import com.daksh.assistant.data.ApiKeyEntry
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.SharedHttpClient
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

data class ElevenLabsVoiceOption(
    val voiceId: String,
    val displayName: String,
    val gender: PersonaVoiceGender,
    val styleNote: String,
)

sealed interface ElevenLabsSynthesisResult {
    data class Success(val audioFile: File, val usedKeyLabel: String? = null) : ElevenLabsSynthesisResult
    data class Failure(val httpCode: Int?, val detail: String) : ElevenLabsSynthesisResult
}

sealed interface ElevenLabsVoiceFetchResult {
    data class Success(val voices: List<ElevenLabsVoiceOption>) : ElevenLabsVoiceFetchResult
    data class Failure(val detail: String) : ElevenLabsVoiceFetchResult
}

/**
 * ElevenLabs TTS client with:
 * - Separate ON/OFF toggle (default OFF until user enables or adds keys)
 * - Sequential round-robin API key pool (Key 1 -> Key 2 -> Key 3 -> Key 1)
 * - Dual separately-bookmarked Male & Female voices synced automatically with Floating Bubble persona
 */
object ElevenLabsVoiceClient {

    const val MODEL_MULTILINGUAL = "eleven_multilingual_v2"
    const val MODEL_FLASH = MODEL_MULTILINGUAL
    const val SAMPLE_PREVIEW_TEXT = "नमस्ते! यह ElevenLabs की आवाज़ का प्रीव्यू है। बताइए मैं क्या मदद करूँ?"

    private const val PREFS_NAME = "daksh_elevenlabs_prefs"
    private const val KEY_ENABLED = "elevenlabs_enabled"
    private const val KEY_MALE_VOICE_ID = "el_male_voice_id"
    private const val KEY_FEMALE_VOICE_ID = "el_female_voice_id"
    private const val KEY_MIGRATED_SINGLE_KEY = "el_migrated_single_key"
    private const val KEY_CACHED_VOICES_JSON = "el_cached_voices_json"
    private const val VOICES_ENDPOINT = "https://api.elevenlabs.io/v1/voices"

    private const val DEFAULT_MALE_VOICE_ID = "pNInz6obpgDQGcFmaJgB" // Adam
    private const val DEFAULT_FEMALE_VOICE_ID = "21m00Tcm4TlvDq8ikWAM" // Rachel

    private const val CONNECT_TIMEOUT_MS = 4500L
    private const val READ_TIMEOUT_MS = 8500L
    private const val CALL_TIMEOUT_MS = 9500L

    val AVAILABLE_VOICES: List<ElevenLabsVoiceOption> = listOf(
        ElevenLabsVoiceOption(
            voiceId = "pNInz6obpgDQGcFmaJgB",
            displayName = "Adam",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Deep, clear & confident narrator",
        ),
        ElevenLabsVoiceOption(
            voiceId = "ErXwobaYiN019PkySvjV",
            displayName = "Antoni",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Smooth, warm & conversational",
        ),
        ElevenLabsVoiceOption(
            voiceId = "VR6AewLTigWG4xSOukaG",
            displayName = "Arnold",
            gender = PersonaVoiceGender.MALE,
            styleNote = "Strong, crisp & energetic tone",
        ),
        ElevenLabsVoiceOption(
            voiceId = "21m00Tcm4TlvDq8ikWAM",
            displayName = "Rachel",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Calm, friendly & natural voice",
        ),
        ElevenLabsVoiceOption(
            voiceId = "EXAVITQu4vr4xnSDxMaL",
            displayName = "Bella",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Warm, expressive & clear tone",
        ),
        ElevenLabsVoiceOption(
            voiceId = "XrExE9yKIg1WjnnlVkGX",
            displayName = "Matilda",
            gender = PersonaVoiceGender.FEMALE,
            styleNote = "Bright, helpful & poised voice",
        ),
    )

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val initLock = Any()

    @Volatile
    private var prefsInitialized = false

    @Volatile
    private var keyMigrated = false

    @Volatile
    private var cachedEnabled: Boolean = false

    @Volatile
    private var cachedMaleVoiceId: String = DEFAULT_MALE_VOICE_ID

    @Volatile
    private var cachedFemaleVoiceId: String = DEFAULT_FEMALE_VOICE_ID

    private val _enabledFlow = MutableStateFlow(false)
    val enabledFlow: StateFlow<Boolean> = _enabledFlow.asStateFlow()

    private val _maleVoiceIdFlow = MutableStateFlow(DEFAULT_MALE_VOICE_ID)
    val maleVoiceIdFlow: StateFlow<String> = _maleVoiceIdFlow.asStateFlow()

    private val _femaleVoiceIdFlow = MutableStateFlow(DEFAULT_FEMALE_VOICE_ID)
    val femaleVoiceIdFlow: StateFlow<String> = _femaleVoiceIdFlow.asStateFlow()

    private val _voicesFlow = MutableStateFlow<List<ElevenLabsVoiceOption>>(AVAILABLE_VOICES)
    val voicesFlow: StateFlow<List<ElevenLabsVoiceOption>> = _voicesFlow.asStateFlow()

    private val _hasFetchedLiveVoicesFlow = MutableStateFlow(false)
    val hasFetchedLiveVoicesFlow: StateFlow<Boolean> = _hasFetchedLiveVoicesFlow.asStateFlow()

    private val httpClient: OkHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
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
            cachedEnabled = prefs.getBoolean(KEY_ENABLED, false)
            cachedMaleVoiceId = prefs.getString(KEY_MALE_VOICE_ID, DEFAULT_MALE_VOICE_ID)
                ?.trim().orEmpty().ifBlank { DEFAULT_MALE_VOICE_ID }
            cachedFemaleVoiceId = prefs.getString(KEY_FEMALE_VOICE_ID, DEFAULT_FEMALE_VOICE_ID)
                ?.trim().orEmpty().ifBlank { DEFAULT_FEMALE_VOICE_ID }
            val cachedJson = prefs.getString(KEY_CACHED_VOICES_JSON, null).orEmpty()
            if (cachedJson.isNotBlank()) {
                val restored = parseVoicesJsonArray(cachedJson)
                if (restored.isNotEmpty()) {
                    _voicesFlow.value = restored
                    _hasFetchedLiveVoicesFlow.value = true
                }
            }
            _enabledFlow.value = cachedEnabled
            _maleVoiceIdFlow.value = cachedMaleVoiceId
            _femaleVoiceIdFlow.value = cachedFemaleVoiceId
            prefsInitialized = true
        }
    }

    suspend fun warmUpIo(
        context: Context,
        securePrefsManager: SecurePrefsManager? = null,
    ) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (keyMigrated) return
        withContext(Dispatchers.IO) {
            runCatching {
                ApiKeyManager.init(appCtx)
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                if (!prefs.getBoolean(KEY_MIGRATED_SINGLE_KEY, false)) {
                    val manager = securePrefsManager ?: SecurePrefsManager(appCtx)
                    val legacy = manager.getElevenLabsApiKey().trim()
                    if (legacy.isNotEmpty()) {
                        ApiKeyManager.addKey(ApiProvider.ELEVENLABS, "Key 1", legacy)
                    }
                    prefs.edit().putBoolean(KEY_MIGRATED_SINGLE_KEY, true).apply()
                }
                keyMigrated = true
            }
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        cachedEnabled = enabled
        _enabledFlow.value = enabled
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun isEnabled(context: Context): Boolean {
        initPrefs(context.applicationContext)
        return cachedEnabled
    }

    fun saveVoiceForGender(context: Context, gender: PersonaVoiceGender, voiceId: String) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        val cleaned = voiceId.trim().ifBlank {
            if (gender == PersonaVoiceGender.FEMALE) DEFAULT_FEMALE_VOICE_ID else DEFAULT_MALE_VOICE_ID
        }
        val editor = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        when (gender) {
            PersonaVoiceGender.MALE -> {
                cachedMaleVoiceId = cleaned
                _maleVoiceIdFlow.value = cleaned
                editor.putString(KEY_MALE_VOICE_ID, cleaned)
            }
            PersonaVoiceGender.FEMALE -> {
                cachedFemaleVoiceId = cleaned
                _femaleVoiceIdFlow.value = cleaned
                editor.putString(KEY_FEMALE_VOICE_ID, cleaned)
            }
        }
        editor.apply()
    }

    fun getVoiceIdForGender(context: Context, gender: PersonaVoiceGender): String {
        initPrefs(context.applicationContext)
        return when (gender) {
            PersonaVoiceGender.MALE -> cachedMaleVoiceId.ifBlank { DEFAULT_MALE_VOICE_ID }
            PersonaVoiceGender.FEMALE -> cachedFemaleVoiceId.ifBlank { DEFAULT_FEMALE_VOICE_ID }
        }
    }

    fun getVoiceDisplayName(voiceId: String): String =
        _voicesFlow.value.firstOrNull { it.voiceId == voiceId }?.displayName
            ?: AVAILABLE_VOICES.firstOrNull { it.voiceId == voiceId }?.displayName
            ?: voiceId.take(10)

    fun hasAnyEnabledKey(context: Context): Boolean {
        initPrefs(context.applicationContext)
        return ApiKeyManager.hasAnyEnabledKey(ApiProvider.ELEVENLABS)
    }

    fun isReadyForSpeech(context: Context): Boolean {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        return cachedEnabled && ApiKeyManager.hasAnyEnabledKey(ApiProvider.ELEVENLABS)
    }

    /**
     * Dynamically fetches ALL available voices from the user's ElevenLabs account
     * via GET https://api.elevenlabs.io/v1/voices using enabled keys in round-robin order.
     * Caches results locally and preserves Male/Female bookmarks untouched.
     */
    suspend fun fetchAccountVoices(context: Context): ElevenLabsVoiceFetchResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (!keyMigrated) {
            warmUpIo(appCtx)
        }
        val keys: List<ApiKeyEntry> = ApiKeyManager.getRoundRobinWorkingKeys(ApiProvider.ELEVENLABS)
        if (keys.isEmpty()) {
            return@withContext ElevenLabsVoiceFetchResult.Failure("Add & enable an ElevenLabs API key first.")
        }
        var lastError = "Unable to fetch voices."
        for (keyEntry in keys) {
            try {
                val request = Request.Builder()
                    .url(VOICES_ENDPOINT)
                    .get()
                    .header("xi-api-key", keyEntry.keyValue.trim())
                    .header("Accept", "application/json")
                    .build()
                httpClient.newCall(request).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (resp.isSuccessful && bodyStr.isNotBlank()) {
                        val parsed = parseVoicesResponseObject(bodyStr)
                        if (parsed.isNotEmpty()) {
                            _voicesFlow.value = parsed
                            _hasFetchedLiveVoicesFlow.value = true
                            saveVoicesCache(appCtx, parsed)
                            return@withContext ElevenLabsVoiceFetchResult.Success(parsed)
                        }
                        lastError = "No voices returned by ElevenLabs account."
                    } else {
                        lastError = "HTTP ${resp.code}: ${bodyStr.take(90).ifBlank { "Request failed" }}"
                    }
                }
            } catch (e: IOException) {
                lastError = e.message?.take(90) ?: "Network error while fetching voices"
            } catch (e: Exception) {
                lastError = e.message?.take(90) ?: "Voice list parsing failed"
            }
        }
        ElevenLabsVoiceFetchResult.Failure(lastError)
    }

    private fun parseVoicesResponseObject(bodyStr: String): List<ElevenLabsVoiceOption> {
        val root = runCatching { JSONObject(bodyStr) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("voices") ?: return emptyList()
        val out = ArrayList<ElevenLabsVoiceOption>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val voiceId = obj.optString("voice_id", "").trim()
            val name = obj.optString("name", "").trim()
            if (voiceId.isEmpty() || name.isEmpty()) continue
            val labels = obj.optJSONObject("labels")
            val rawGender = labels?.optString("gender", "").orEmpty().trim().lowercase()
            val gender = when {
                rawGender.contains("female") || rawGender == "f" || rawGender.contains("woman") -> PersonaVoiceGender.FEMALE
                rawGender.contains("male") || rawGender == "m" || rawGender.contains("man") -> PersonaVoiceGender.MALE
                else -> {
                    val descLower = (obj.optString("description", "") + " " + name).lowercase()
                    if (descLower.contains("female") || descLower.contains("woman") || descLower.contains("girl")) {
                        PersonaVoiceGender.FEMALE
                    } else {
                        PersonaVoiceGender.MALE
                    }
                }
            }
            val descParts = listOfNotNull(
                labels?.optString("accent", "")?.trim()?.takeIf { it.isNotEmpty() },
                labels?.optString("description", "")?.trim()?.takeIf { it.isNotEmpty() },
                labels?.optString("use_case", "")?.trim()?.takeIf { it.isNotEmpty() },
                obj.optString("category", "").trim().takeIf { it.isNotEmpty() },
            )
            val styleNote = descParts.joinToString(" • ").take(72)
                .ifBlank { if (gender == PersonaVoiceGender.FEMALE) "ElevenLabs Female voice" else "ElevenLabs Male voice" }
            out.add(ElevenLabsVoiceOption(voiceId = voiceId, displayName = name, gender = gender, styleNote = styleNote))
        }
        return out.sortedWith(compareBy({ it.gender.name }, { it.displayName.lowercase() }))
    }

    private fun saveVoicesCache(context: Context, voices: List<ElevenLabsVoiceOption>) {
        val arr = JSONArray()
        voices.forEach { v ->
            arr.put(
                JSONObject()
                    .put("voice_id", v.voiceId)
                    .put("name", v.displayName)
                    .put("gender", v.gender.name)
                    .put("style_note", v.styleNote),
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CACHED_VOICES_JSON, arr.toString())
            .apply()
    }

    private fun parseVoicesJsonArray(jsonStr: String): List<ElevenLabsVoiceOption> {
        val arr = runCatching { JSONArray(jsonStr) }.getOrNull() ?: return emptyList()
        val out = ArrayList<ElevenLabsVoiceOption>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("voice_id", "").trim()
            val name = obj.optString("name", "").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val gender = if (obj.optString("gender", "") == PersonaVoiceGender.FEMALE.name) {
                PersonaVoiceGender.FEMALE
            } else {
                PersonaVoiceGender.MALE
            }
            val note = obj.optString("style_note", "").trim()
            out.add(ElevenLabsVoiceOption(voiceId = id, displayName = name, gender = gender, styleNote = note))
        }
        return out
    }

    /**
     * Synthesizes speech using ElevenLabs API keys in strict round-robin order (1 -> 2 -> 3 -> 1).
     * Automatically rotates to the next key on HTTP 429/quota, 401/403, or timeout errors.
     */
    suspend fun synthesizeToAudioFile(
        context: Context,
        text: String,
        genderOverride: PersonaVoiceGender? = null,
        voiceIdOverride: String? = null,
        isPreview: Boolean = false,
    ): ElevenLabsSynthesisResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        initPrefs(appCtx)
        if (!keyMigrated) {
            warmUpIo(appCtx)
        }

        val cleanedText = GeminiTtsClient.sanitizeForSpeech(text)
        if (cleanedText.isEmpty()) {
            return@withContext ElevenLabsSynthesisResult.Failure(null, "Empty speech text")
        }

        val candidateKeys: List<ApiKeyEntry> = ApiKeyManager.getRoundRobinWorkingKeys(ApiProvider.ELEVENLABS)
        if (candidateKeys.isEmpty()) {
            return@withContext ElevenLabsSynthesisResult.Failure(null, "No ElevenLabs API key saved")
        }

        val targetGender = genderOverride ?: PersonaRegistry.getActiveVoiceGender(appCtx)
        val voiceId = voiceIdOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: getVoiceIdForGender(appCtx, targetGender)

        val payload = JSONObject()
            .put("text", cleanedText)
            .put("model_id", MODEL_MULTILINGUAL)
            .put(
                "voice_settings",
                JSONObject()
                    .put("stability", 0.45)
                    .put("similarity_boost", 0.75),
            )
            .toString()

        var lastHttpCode: Int? = null
        var lastDetail = "ElevenLabs synthesis failed"

        for (entry in candidateKeys) {
            val startMs = System.currentTimeMillis()
            try {
                val request = Request.Builder()
                    .url("https://api.elevenlabs.io/v1/text-to-speech/$voiceId")
                    .addHeader("xi-api-key", entry.keyValue)
                    .addHeader("Accept", "audio/mpeg")
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val rawBody = response.body?.string().orEmpty()
                        lastHttpCode = response.code
                        lastDetail = extractError(rawBody).ifBlank { "HTTP ${response.code}" }
                        ApiKeyManager.markKeyFailed(entry.id, response.code, lastDetail)
                        ApiKeyManager.advanceRoundRobinCursor(ApiProvider.ELEVENLABS, entry.id)
                        return@use
                    }

                    val audioBytes = response.body?.bytes()
                    if (audioBytes == null || audioBytes.isEmpty()) {
                        lastHttpCode = response.code
                        lastDetail = "Empty audio returned by ElevenLabs"
                        ApiKeyManager.advanceRoundRobinCursor(ApiProvider.ELEVENLABS, entry.id)
                        return@use
                    }

                    val baseName = if (isPreview) "daksh_el_preview" else "daksh_el_${System.nanoTime()}"
                    val outFile = File(appCtx.cacheDir, "$baseName.mp3")
                    val tempFile = File(appCtx.cacheDir, "$baseName.tmp")
                    FileOutputStream(tempFile).use { out ->
                        out.write(audioBytes)
                        out.flush()
                    }
                    if (outFile.exists()) runCatching { outFile.delete() }
                    if (!tempFile.renameTo(outFile)) {
                        tempFile.copyTo(outFile, overwrite = true)
                        runCatching { tempFile.delete() }
                    }

                    ApiKeyManager.markKeySuccess(entry.id, System.currentTimeMillis() - startMs)
                    ApiKeyManager.advanceRoundRobinCursor(ApiProvider.ELEVENLABS, entry.id)
                    return@withContext ElevenLabsSynthesisResult.Success(outFile, entry.label)
                }
            } catch (_: SocketTimeoutException) {
                lastHttpCode = null
                lastDetail = "ElevenLabs timeout"
                ApiKeyManager.markKeyFailed(entry.id, null, lastDetail)
                ApiKeyManager.advanceRoundRobinCursor(ApiProvider.ELEVENLABS, entry.id)
            } catch (e: IOException) {
                lastHttpCode = null
                lastDetail = e.localizedMessage ?: "Network I/O error"
                ApiKeyManager.advanceRoundRobinCursor(ApiProvider.ELEVENLABS, entry.id)
            } catch (e: Exception) {
                lastHttpCode = null
                lastDetail = e.localizedMessage ?: e.javaClass.simpleName
                ApiKeyManager.advanceRoundRobinCursor(ApiProvider.ELEVENLABS, entry.id)
            }
        }

        ElevenLabsSynthesisResult.Failure(lastHttpCode, lastDetail)
    }

    private fun extractError(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return try {
            val root = JSONObject(rawBody)
            root.optJSONObject("detail")?.optString("message").orEmpty()
                .ifBlank { root.optString("detail") }
                .ifBlank { root.optString("message") }
        } catch (_: Exception) {
            ""
        }
    }
}
