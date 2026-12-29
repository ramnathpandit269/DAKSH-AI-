package com.daksh.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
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
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class ApiProvider(
    val id: String,
    val displayName: String,
    val shortBadge: String,
    val keyHint: String,
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        shortBadge = "GEMINI",
        keyHint = "AIza…",
    ),
    GROQ(
        id = "groq",
        displayName = "Groq",
        shortBadge = "GROQ",
        keyHint = "gsk_…",
    ),
    FIREWORKS(
        id = "fireworks",
        displayName = "Fireworks AI",
        shortBadge = "FIREWORKS",
        keyHint = "fw_…",
    ),
    ELEVENLABS(
        id = "elevenlabs",
        displayName = "ElevenLabs",
        shortBadge = "ELEVENLABS",
        keyHint = "sk_…",
    ),
    ;

    companion object {
        fun fromId(raw: String): ApiProvider =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: GEMINI
    }
}

data class ApiKeyEntry(
    val id: String = UUID.randomUUID().toString(),
    val provider: ApiProvider = ApiProvider.GEMINI,
    val label: String = "",
    val keyValue: String = "",
    val isEnabled: Boolean = true,
    val cooldownUntilMs: Long = 0L,
    val lastStatus: String = "READY",
    val lastLatencyMs: Long = 0L,
    val lastTestedAtMs: Long = 0L,
    val failureCount: Int = 0,
    val successCount: Int = 0,
) {
    val isCoolingDown: Boolean
        get() = cooldownUntilMs > System.currentTimeMillis()

    val cooldownRemainingSec: Int
        get() = ((cooldownUntilMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)

    val maskedKey: String
        get() = if (keyValue.length <= 10) {
            "••••••"
        } else {
            "${keyValue.take(6)}••••${keyValue.takeLast(4)}"
        }
}

data class ApiKeyTestResult(
    val keyId: String,
    val success: Boolean,
    val httpCode: Int?,
    val latencyMs: Long,
    val message: String,
)

/**
 * Persistent Multi-API Key Manager supporting 10+ keys across Gemini, Groq, and Fireworks AI.
 * Automatically tracks the active key, marks failed/429/timed-out keys in temporary cooldown,
 * and silently rotates to the next working key without interrupting the user's task.
 */
object ApiKeyManager {

    private const val ENCRYPTED_PREFS_NAME = "daksh_multi_api_keys_secure"
    private const val FALLBACK_PREFS_NAME = "daksh_multi_api_keys_fallback"
    private const val KEY_LIST_JSON = "api_keys_json"
    private const val KEY_ACTIVE_ID = "active_key_id"
    private const val KEY_MIGRATED_LEGACY = "migrated_legacy_single_key"

    private const val COOLDOWN_RATE_LIMIT_MS = 60_000L
    private const val COOLDOWN_NETWORK_MS = 25_000L
    private const val COOLDOWN_AUTH_MS = 120_000L

    private const val GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
    private val GEMINI_TEST_CHAIN = listOf(
        GeminiModels.FLASH_LITE, // gemini-3.5-flash-lite
        GeminiModels.FLASH_31,   // gemini-3.1-flash-lite
        GeminiModels.FLASH_38,   // gemini-3.8-flash
    )
    const val AI_STUDIO_API_KEY_URL = "https://aistudio.google.com/app/apikey"
    private const val GROQ_TEST_URL = "https://api.groq.com/openai/v1/chat/completions"
    private const val FIREWORKS_TEST_URL = "https://api.fireworks.ai/inference/v1/chat/completions"
    private const val ELEVENLABS_TEST_URL = "https://api.elevenlabs.io/v1/user"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val roundRobinCursorMap = java.util.concurrent.ConcurrentHashMap<ApiProvider, java.util.concurrent.atomic.AtomicInteger>()

    private val fastKeyTestClient: OkHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val lock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _keysFlow = MutableStateFlow<List<ApiKeyEntry>>(emptyList())
    val keysFlow: StateFlow<List<ApiKeyEntry>> = _keysFlow.asStateFlow()

    private val _activeKeyIdFlow = MutableStateFlow<String?>(null)
    val activeKeyIdFlow: StateFlow<String?> = _activeKeyIdFlow.asStateFlow()

    fun init(context: Context, legacyGeminiKey: String = "") {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val appCtx = context.applicationContext
            try {
                val store = createEncryptedPrefsOrFallback(appCtx)
                prefs = store

                val loaded = loadEntriesLocked(store).toMutableList()
                var activeId = store.getString(KEY_ACTIVE_ID, null)

                // One-time migration from legacy single Gemini key passed by caller
                // (never instantiate SecurePrefsManager here — that caused infinite recursion).
                val migrated = store.getBoolean(KEY_MIGRATED_LEGACY, false)
                if (!migrated) {
                    val cleanedLegacy = legacyGeminiKey.trim()
                    if (cleanedLegacy.isNotEmpty() && loaded.none { it.keyValue == cleanedLegacy }) {
                        val entry = ApiKeyEntry(
                            provider = ApiProvider.GEMINI,
                            label = "Primary Gemini",
                            keyValue = cleanedLegacy,
                            isEnabled = true,
                            lastStatus = "READY",
                        )
                        loaded.add(0, entry)
                        if (activeId.isNullOrBlank()) {
                            activeId = entry.id
                        }
                        saveEntriesLocked(store, loaded)
                    }
                    store.edit().putBoolean(KEY_MIGRATED_LEGACY, true).apply()
                }

                if (activeId.isNullOrBlank() || loaded.none { it.id == activeId }) {
                    activeId = loaded.firstOrNull { it.isEnabled }?.id ?: loaded.firstOrNull()?.id
                    store.edit().putString(KEY_ACTIVE_ID, activeId).apply()
                }

                _keysFlow.value = loaded.toList()
                _activeKeyIdFlow.value = activeId
            } catch (_: Throwable) {
                if (prefs == null) {
                    prefs = runCatching {
                        appCtx.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
                    }.getOrNull()
                }
            } finally {
                initialized = true
            }
        }
    }

    fun getAllKeys(): List<ApiKeyEntry> = _keysFlow.value

    fun getActiveKey(provider: ApiProvider = ApiProvider.GEMINI): ApiKeyEntry? {
        val current = _keysFlow.value
        val activeId = _activeKeyIdFlow.value
        val now = System.currentTimeMillis()
        val chosen = current.firstOrNull {
            it.id == activeId && it.provider == provider && it.isEnabled && it.cooldownUntilMs <= now
        }
        return chosen ?: getNextWorkingKey(provider, emptySet())
    }

    /**
     * Picks the next available working key for [provider], skipping disabled keys,
     * keys in [excludeIds], and cooled-down keys. If every enabled key is currently
     * cooling down, returns the one whose cooldown expires earliest so tasks never stall completely.
     */
    fun getNextWorkingKey(
        provider: ApiProvider = ApiProvider.GEMINI,
        excludeIds: Set<String> = emptySet(),
    ): ApiKeyEntry? {
        val now = System.currentTimeMillis()
        val providerKeys = _keysFlow.value.filter {
            it.provider == provider && it.isEnabled && it.keyValue.isNotBlank()
        }
        if (providerKeys.isEmpty()) return null

        val nonExcludedReady = providerKeys.filter { it.id !in excludeIds && it.cooldownUntilMs <= now }
        if (nonExcludedReady.isNotEmpty()) {
            val activeId = _activeKeyIdFlow.value
            return nonExcludedReady.firstOrNull { it.id == activeId } ?: nonExcludedReady.first()
        }

        // All non-excluded keys are cooling down -> pick the one closest to expiry
        val nonExcludedCooling = providerKeys.filter { it.id !in excludeIds }
        if (nonExcludedCooling.isNotEmpty()) {
            return nonExcludedCooling.minByOrNull { it.cooldownUntilMs }
        }
        return null
    }

    fun getOrderedWorkingKeys(provider: ApiProvider = ApiProvider.GEMINI): List<ApiKeyEntry> {
        val now = System.currentTimeMillis()
        val activeId = _activeKeyIdFlow.value
        val enabled = _keysFlow.value.filter {
            it.provider == provider && it.isEnabled && it.keyValue.isNotBlank()
        }
        if (enabled.isEmpty()) return emptyList()

        val ready = enabled.filter { it.cooldownUntilMs <= now }
        val cooling = enabled.filter { it.cooldownUntilMs > now }.sortedBy { it.cooldownUntilMs }

        val activeFirst = buildList {
            ready.firstOrNull { it.id == activeId }?.let { add(it) }
            addAll(ready.filter { it.id != activeId })
            addAll(cooling)
        }
        return activeFirst
    }

    /**
     * Sequential round-robin key rotation (Key 1 -> Key 2 -> Key 3 -> Key 1).
     * Ready keys are returned first in cyclic order starting from the current cursor,
     * followed by cooled-down keys so cycling still wraps cleanly when all hit quota.
     */
    fun getRoundRobinWorkingKeys(provider: ApiProvider): List<ApiKeyEntry> {
        val now = System.currentTimeMillis()
        val enabled = _keysFlow.value.filter {
            it.provider == provider && it.isEnabled && it.keyValue.isNotBlank()
        }
        if (enabled.isEmpty()) return emptyList()

        val cursor = roundRobinCursorMap.getOrPut(provider) { java.util.concurrent.atomic.AtomicInteger(0) }
        val startIdx = (cursor.get() and 0x7FFFFFFF) % enabled.size
        val rotated = buildList(enabled.size) {
            for (offset in enabled.indices) {
                add(enabled[(startIdx + offset) % enabled.size])
            }
        }
        val ready = rotated.filter { it.cooldownUntilMs <= now }
        val cooling = rotated.filter { it.cooldownUntilMs > now }.sortedBy { it.cooldownUntilMs }
        return ready + cooling
    }

    fun advanceRoundRobinCursor(provider: ApiProvider, lastUsedKeyId: String? = null) {
        val enabled = _keysFlow.value.filter {
            it.provider == provider && it.isEnabled && it.keyValue.isNotBlank()
        }
        if (enabled.isEmpty()) return
        val cursor = roundRobinCursorMap.getOrPut(provider) { java.util.concurrent.atomic.AtomicInteger(0) }
        if (!lastUsedKeyId.isNullOrBlank()) {
            val idx = enabled.indexOfFirst { it.id == lastUsedKeyId }
            if (idx >= 0) {
                cursor.set((idx + 1) % enabled.size)
                return
            }
        }
        cursor.set(((cursor.get() and 0x7FFFFFFF) + 1) % enabled.size)
    }

    fun hasAnyEnabledKey(provider: ApiProvider = ApiProvider.GEMINI): Boolean =
        _keysFlow.value.any { it.provider == provider && it.isEnabled && it.keyValue.isNotBlank() }

    fun addKey(
        provider: ApiProvider,
        label: String,
        keyValue: String,
    ): ApiKeyEntry? {
        val cleanedKey = keyValue.trim()
        if (cleanedKey.isEmpty()) return null
        val store = prefs ?: return null

        synchronized(lock) {
            val entries = _keysFlow.value.toMutableList()
            val duplicateIdx = entries.indexOfFirst {
                it.provider == provider && it.keyValue == cleanedKey
            }
            if (duplicateIdx >= 0) {
                val updated = entries[duplicateIdx].copy(
                    label = label.trim().ifBlank { entries[duplicateIdx].label },
                    isEnabled = true,
                    cooldownUntilMs = 0L,
                    lastStatus = "READY",
                )
                entries[duplicateIdx] = updated
                persistLocked(store, entries, _activeKeyIdFlow.value ?: updated.id)
                return updated
            }
            val autoLabel = label.trim().ifBlank {
                val sameCount = entries.count { it.provider == provider } + 1
                "${provider.shortBadge} Key #$sameCount"
            }
            val newEntry = ApiKeyEntry(
                provider = provider,
                label = autoLabel,
                keyValue = cleanedKey,
                isEnabled = true,
                lastStatus = "READY",
            )
            entries.add(newEntry)
            val newActiveId = if (_activeKeyIdFlow.value.isNullOrBlank()) newEntry.id else _activeKeyIdFlow.value
            persistLocked(store, entries, newActiveId)
            return newEntry
        }
    }

    fun syncLegacyGeminiKey(legacyKey: String) {
        val cleaned = legacyKey.trim()
        if (cleaned.isEmpty()) return
        val existing = _keysFlow.value.firstOrNull {
            it.provider == ApiProvider.GEMINI && it.keyValue == cleaned
        }
        if (existing != null) {
            setActiveKey(existing.id)
        } else {
            val added = addKey(ApiProvider.GEMINI, "Primary Gemini", cleaned)
            if (added != null) {
                setActiveKey(added.id)
            }
        }
    }

    fun deleteKey(id: String) {
        val store = prefs ?: return
        synchronized(lock) {
            val entries = _keysFlow.value.filterNot { it.id == id }
            val currentActive = _activeKeyIdFlow.value
            val nextActive = if (currentActive == id) {
                entries.firstOrNull { it.isEnabled }?.id ?: entries.firstOrNull()?.id
            } else {
                currentActive
            }
            persistLocked(store, entries, nextActive)
        }
    }

    fun toggleKeyEnabled(id: String, enabled: Boolean) {
        val store = prefs ?: return
        synchronized(lock) {
            val entries = _keysFlow.value.map { entry ->
                if (entry.id == id) entry.copy(isEnabled = enabled) else entry
            }
            val currentActive = _activeKeyIdFlow.value
            val nextActive = if (!enabled && currentActive == id) {
                entries.firstOrNull { it.isEnabled }?.id
            } else if (enabled && currentActive.isNullOrBlank()) {
                id
            } else {
                currentActive
            }
            persistLocked(store, entries, nextActive)
        }
    }

    fun setActiveKey(id: String) {
        val store = prefs ?: return
        synchronized(lock) {
            if (_keysFlow.value.any { it.id == id }) {
                val entries = _keysFlow.value.map { entry ->
                    if (entry.id == id) entry.copy(cooldownUntilMs = 0L, isEnabled = true) else entry
                }
                persistLocked(store, entries, id)
            }
        }
    }

    fun markKeySuccess(id: String, latencyMs: Long = 0L) {
        val store = prefs ?: return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val entries = _keysFlow.value.map { entry ->
                if (entry.id == id) {
                    entry.copy(
                        cooldownUntilMs = 0L,
                        lastStatus = "ACTIVE ✅",
                        lastLatencyMs = if (latencyMs > 0L) latencyMs else entry.lastLatencyMs,
                        lastTestedAtMs = now,
                        failureCount = 0,
                        successCount = entry.successCount + 1,
                    )
                } else {
                    entry
                }
            }
            persistLocked(store, entries, id)
        }
    }

    /**
     * Places a failed key in temporary cooldown and immediately rotates the active key pointer
     * to the next working key of the same provider without surfacing an error to the user.
     */
    fun markKeyFailed(
        id: String,
        httpCode: Int?,
        errorDetail: String,
    ): ApiKeyEntry? {
        val store = prefs ?: return null
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val cooldownMs = when (httpCode) {
                429 -> COOLDOWN_RATE_LIMIT_MS
                401, 403 -> COOLDOWN_AUTH_MS
                else -> COOLDOWN_NETWORK_MS
            }
            val statusLabel = when {
                httpCode == 429 -> "429 LIMIT"
                httpCode == 401 || httpCode == 403 ||
                    errorDetail.contains("API_KEY_INVALID", ignoreCase = true) ||
                    errorDetail.contains("API key not valid", ignoreCase = true) -> "INVALID KEY"
                httpCode == 503 -> "503 BUSY"
                httpCode == null -> "TIMEOUT"
                else -> "HTTP $httpCode"
            }

            var failedProvider = ApiProvider.GEMINI
            val updated = _keysFlow.value.map { entry ->
                if (entry.id == id) {
                    failedProvider = entry.provider
                    entry.copy(
                        cooldownUntilMs = now + cooldownMs,
                        lastStatus = statusLabel,
                        lastTestedAtMs = now,
                        failureCount = entry.failureCount + 1,
                    )
                } else {
                    entry
                }
            }

            val nextWorking = updated.firstOrNull {
                it.id != id && it.provider == failedProvider && it.isEnabled && it.cooldownUntilMs <= now
            }
            val nextActiveId = if (_activeKeyIdFlow.value == id && nextWorking != null) {
                nextWorking.id
            } else {
                _activeKeyIdFlow.value
            }

            persistLocked(store, updated, nextActiveId)
            ConnectionLogStore.append(
                "KEY FAILOVER ${failedProvider.shortBadge} ($statusLabel: ${errorDetail.take(60)})" +
                    if (nextWorking != null) " -> switched to ${nextWorking.label}" else " (no alternate key ready)",
            )
            return nextWorking
        }
    }

    fun recordExternalTestResult(
        provider: ApiProvider,
        keyValue: String,
        result: ConnectionResult,
    ) {
        val cleaned = keyValue.trim()
        if (cleaned.isEmpty()) return
        val match = _keysFlow.value.firstOrNull {
            it.provider == provider && it.keyValue == cleaned
        } ?: return
        when (result) {
            is ConnectionResult.Success -> markKeySuccess(match.id, result.latencyMs)
            is ConnectionResult.Failure -> markKeyFailed(match.id, result.httpCode, result.message)
        }
    }

    suspend fun testKey(id: String): ApiKeyTestResult = withContext(Dispatchers.IO) {
        val entry = _keysFlow.value.firstOrNull { it.id == id }
            ?: return@withContext ApiKeyTestResult(id, false, null, 0L, "Key not found")

        val startMs = System.currentTimeMillis()
        try {
            if (entry.provider == ApiProvider.GEMINI) {
                val payload = JSONObject()
                    .put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", "Reply OK")),
                            ),
                        ),
                    )
                    .put("generationConfig", JSONObject().put("maxOutputTokens", 8))
                    .toString()

                var lastHttpCode: Int? = null
                var lastDetail = "No model responded"

                for (modelId in GEMINI_TEST_CHAIN) {
                    val req = Request.Builder()
                        .url("$GEMINI_API_BASE/$modelId:generateContent")
                        .addHeader("Content-Type", "application/json")
                        .addHeader("x-goog-api-key", entry.keyValue)
                        .post(payload.toRequestBody(JSON_MEDIA))
                        .build()

                    try {
                        fastKeyTestClient.newCall(req).execute().use { response ->
                            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                            val bodyText = response.body?.string().orEmpty()
                            if (response.isSuccessful) {
                                markKeySuccess(entry.id, latency)
                                return@withContext ApiKeyTestResult(
                                    keyId = entry.id,
                                    success = true,
                                    httpCode = response.code,
                                    latencyMs = latency,
                                    message = "ACTIVE ✅ ($modelId · ${latency}ms)",
                                )
                            } else {
                                lastHttpCode = response.code
                                lastDetail = extractErrorMessage(bodyText).ifBlank { "HTTP ${response.code}" }
                                val isInvalidKey = response.code == 401 ||
                                    response.code == 403 ||
                                    lastDetail.contains("API_KEY_INVALID", ignoreCase = true) ||
                                    lastDetail.contains("API key not valid", ignoreCase = true)
                                if (isInvalidKey) {
                                    markKeyFailed(entry.id, 401, lastDetail)
                                    return@withContext ApiKeyTestResult(
                                        keyId = entry.id,
                                        success = false,
                                        httpCode = response.code,
                                        latencyMs = latency,
                                        message = "INVALID KEY (HTTP ${response.code})",
                                    )
                                }
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        lastHttpCode = null
                        lastDetail = "6s Timeout ($modelId)"
                    } catch (_: InterruptedIOException) {
                        lastHttpCode = null
                        lastDetail = "6s Timeout ($modelId)"
                    }
                }

                val totalLatency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                markKeyFailed(entry.id, lastHttpCode, lastDetail)
                val finalMsg = when (lastHttpCode) {
                    429 -> "429 LIMIT: ${lastDetail.take(70)}"
                    null -> lastDetail
                    else -> "HTTP $lastHttpCode: ${lastDetail.take(70)}"
                }
                return@withContext ApiKeyTestResult(
                    keyId = entry.id,
                    success = false,
                    httpCode = lastHttpCode,
                    latencyMs = totalLatency,
                    message = finalMsg,
                )
            }

            val request = when (entry.provider) {
                ApiProvider.GROQ -> {
                    val body = JSONObject()
                        .put("model", "llama-3.1-8b-instant")
                        .put(
                            "messages",
                            JSONArray().put(
                                JSONObject()
                                    .put("role", "user")
                                    .put("content", "Reply OK"),
                            ),
                        )
                        .put("max_tokens", 8)
                        .toString()
                    Request.Builder()
                        .url(GROQ_TEST_URL)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Authorization", "Bearer ${entry.keyValue}")
                        .post(body.toRequestBody(JSON_MEDIA))
                        .build()
                }
                ApiProvider.FIREWORKS -> {
                    val body = JSONObject()
                        .put("model", "accounts/fireworks/models/llama-v3p1-8b-instruct")
                        .put(
                            "messages",
                            JSONArray().put(
                                JSONObject()
                                    .put("role", "user")
                                    .put("content", "Reply OK"),
                            ),
                        )
                        .put("max_tokens", 8)
                        .toString()
                    Request.Builder()
                        .url(FIREWORKS_TEST_URL)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Authorization", "Bearer ${entry.keyValue}")
                        .post(body.toRequestBody(JSON_MEDIA))
                        .build()
                }
                ApiProvider.ELEVENLABS -> {
                    Request.Builder()
                        .url(ELEVENLABS_TEST_URL)
                        .addHeader("xi-api-key", entry.keyValue)
                        .get()
                        .build()
                }
                ApiProvider.GEMINI -> error("Handled above")
            }

            fastKeyTestClient.newCall(request).execute().use { response ->
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                val bodyText = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    markKeySuccess(entry.id, latency)
                    ApiKeyTestResult(
                        keyId = entry.id,
                        success = true,
                        httpCode = response.code,
                        latencyMs = latency,
                        message = "ACTIVE ✅ (${latency}ms)",
                    )
                } else {
                    val detail = extractErrorMessage(bodyText).ifBlank { "HTTP ${response.code}" }
                    markKeyFailed(entry.id, response.code, detail)
                    ApiKeyTestResult(
                        keyId = entry.id,
                        success = false,
                        httpCode = response.code,
                        latencyMs = latency,
                        message = "HTTP ${response.code}: ${detail.take(80)}",
                    )
                }
            }
        } catch (_: SocketTimeoutException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            markKeyFailed(entry.id, null, "Timeout")
            ApiKeyTestResult(entry.id, false, null, latency, "Timeout (${latency}ms)")
        } catch (_: InterruptedIOException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            markKeyFailed(entry.id, null, "Timeout")
            ApiKeyTestResult(entry.id, false, null, latency, "Timeout (${latency}ms)")
        } catch (e: IOException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val detail = e.localizedMessage ?: "Network error"
            markKeyFailed(entry.id, null, detail)
            ApiKeyTestResult(entry.id, false, null, latency, detail.take(80))
        } catch (e: Exception) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val detail = e.localizedMessage ?: e.javaClass.simpleName
            ApiKeyTestResult(entry.id, false, null, latency, detail.take(80))
        }
    }

    private fun extractErrorMessage(rawBody: String): String = try {
        val root = JSONObject(rawBody)
        root.optJSONObject("error")?.optString("message").orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun persistLocked(
        store: SharedPreferences,
        entries: List<ApiKeyEntry>,
        activeId: String?,
    ) {
        saveEntriesLocked(store, entries)
        store.edit().putString(KEY_ACTIVE_ID, activeId).apply()
        _keysFlow.value = entries
        _activeKeyIdFlow.value = activeId
    }

    private fun loadEntriesLocked(store: SharedPreferences): List<ApiKeyEntry> {
        val raw = store.getString(KEY_LIST_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val keyVal = obj.optString("keyValue", "").trim()
                    if (keyVal.isEmpty()) continue
                    add(
                        ApiKeyEntry(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            provider = ApiProvider.fromId(obj.optString("provider", "gemini")),
                            label = obj.optString("label", ""),
                            keyValue = keyVal,
                            isEnabled = obj.optBoolean("isEnabled", true),
                            cooldownUntilMs = obj.optLong("cooldownUntilMs", 0L),
                            lastStatus = obj.optString("lastStatus", "READY"),
                            lastLatencyMs = obj.optLong("lastLatencyMs", 0L),
                            lastTestedAtMs = obj.optLong("lastTestedAtMs", 0L),
                            failureCount = obj.optInt("failureCount", 0),
                            successCount = obj.optInt("successCount", 0),
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveEntriesLocked(store: SharedPreferences, entries: List<ApiKeyEntry>) {
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("provider", entry.provider.id)
                    .put("label", entry.label)
                    .put("keyValue", entry.keyValue)
                    .put("isEnabled", entry.isEnabled)
                    .put("cooldownUntilMs", entry.cooldownUntilMs)
                    .put("lastStatus", entry.lastStatus)
                    .put("lastLatencyMs", entry.lastLatencyMs)
                    .put("lastTestedAtMs", entry.lastTestedAtMs)
                    .put("failureCount", entry.failureCount)
                    .put("successCount", entry.successCount),
            )
        }
        store.edit().putString(KEY_LIST_JSON, arr.toString()).apply()
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefsOrFallback(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                ENCRYPTED_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Throwable) {
            context.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
        }
    }
}
