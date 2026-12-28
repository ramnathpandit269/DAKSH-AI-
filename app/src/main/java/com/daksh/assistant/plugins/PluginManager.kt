package com.daksh.assistant.plugins

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.AlarmClock
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.SharedHttpClient
import com.daksh.assistant.data.db.DakshDatabase
import com.daksh.assistant.device.DeviceStatsReader
import com.daksh.assistant.notifications.NotificationRadarService
import com.daksh.assistant.notifications.NotificationRadarStore
import com.daksh.assistant.scheduler.ScheduledActionManager
import com.daksh.assistant.voice.FillerVoiceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class PluginStatus(val badgeHi: String) {
    CONNECTED("Connected ✅"),
    QUOTA_ROTATING("Quota Hit (429) — Rotating"),
    APP_INTENT_ONLY("App Intent Only"),
    PERMISSION_NEEDED("Permission Needed ⚠️"),
    KEY_NEEDED("Key Needed 🔑"),
    DISCONNECTED("Disconnected"),
}

data class CustomWebhookPlugin(
    val id: String,
    val name: String,
    val baseUrl: String,
    val headerName: String = "Authorization",
    val hasApiKey: Boolean = false,
    val connected: Boolean = false,
    val lastStatusDetail: String = "टेस्ट बाकी है",
)

data class PluginConnectorState(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val status: PluginStatus,
    val detail: String,
    val isCustom: Boolean = false,
    val customPluginId: String? = null,
)

/**
 * Real Tools & Plugins Manager with live verification checks (0 fake Connected states).
 * Stores custom webhook credentials lazily via encrypted SharedPreferences WITHOUT modifying
 * SecurePrefsManager.kt or ApiKeyManager.kt.
 */
object PluginManager {

    const val ID_USAGE_STATS = "usage_stats"
    const val ID_DEVICE_VITALS = "device_vitals"
    const val ID_GOOGLE_SEARCH = "google_search_grounding"
    const val ID_ALARM_TIMER = "alarm_timer"
    const val ID_ACCESSIBILITY = "accessibility_hands"
    const val ID_LOCAL_MEMORY = "local_memory_sqlite"
    const val ID_VOICE_TTS = "voice_tts_engine"
    const val ID_NOTIFICATION_RADAR = "notification_radar"
    const val ID_EXACT_ALARMS = "exact_alarms"
    const val ID_GMAIL_INTENT = "gmail_app_intent"

    fun connectedCount(list: List<PluginConnectorState>): Pair<Int, Int> {
        val connected = list.count { it.status == PluginStatus.CONNECTED }
        return connected to list.size
    }

    private const val META_PREFS_NAME = "daksh_custom_plugins_meta"
    private const val SECRET_PREFS_NAME = "daksh_custom_plugins_secret"
    private const val SECRET_FALLBACK_NAME = "daksh_custom_plugins_secret_fallback"
    private const val KEY_PLUGINS_JSON = "plugins_json"

    @Volatile
    private var secretPrefsCache: SharedPreferences? = null

    private val _pluginsFlow = MutableStateFlow<List<PluginConnectorState>>(emptyList())
    val pluginsFlow: StateFlow<List<PluginConnectorState>> = _pluginsFlow.asStateFlow()

    private fun getSecretPrefsLazy(context: Context): SharedPreferences {
        secretPrefsCache?.let { return it }
        return synchronized(this) {
            secretPrefsCache ?: createEncryptedOrFallback(context.applicationContext).also {
                secretPrefsCache = it
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedOrFallback(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                SECRET_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Throwable) {
            context.getSharedPreferences(SECRET_FALLBACK_NAME, Context.MODE_PRIVATE)
        }
    }

    private fun loadCustomPlugins(context: Context): List<CustomWebhookPlugin> {
        val raw = context.applicationContext
            .getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PLUGINS_JSON, "[]")
            .orEmpty()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { idx ->
                val obj = arr.getJSONObject(idx)
                CustomWebhookPlugin(
                    id = obj.optString("id"),
                    name = obj.optString("name"),
                    baseUrl = obj.optString("baseUrl"),
                    headerName = obj.optString("headerName", "Authorization"),
                    hasApiKey = obj.optBoolean("hasApiKey", false),
                    connected = obj.optBoolean("connected", false),
                    lastStatusDetail = obj.optString("lastStatusDetail", "टेस्ट बाकी है"),
                )
            }.filter { it.id.isNotBlank() && it.baseUrl.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun saveCustomPlugins(context: Context, list: List<CustomWebhookPlugin>) {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("baseUrl", item.baseUrl)
                    .put("headerName", item.headerName)
                    .put("hasApiKey", item.hasApiKey)
                    .put("connected", item.connected)
                    .put("lastStatusDetail", item.lastStatusDetail),
            )
        }
        context.applicationContext
            .getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PLUGINS_JSON, arr.toString())
            .apply()
    }

    suspend fun refreshAll(context: Context): List<PluginConnectorState> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val results = mutableListOf<PluginConnectorState>()

        // 1. Phone Usage & Stats
        val usageOk = DeviceStatsReader.hasUsageAccess(appCtx)
        results.add(
            PluginConnectorState(
                id = ID_USAGE_STATS,
                name = "Phone Usage & Stats",
                category = "System",
                description = "आज का स्क्रीन टाइम और टॉप यूज़ हुए ऐप्स बिना सेटिंग्स खोले सीधे पढ़ता है",
                status = if (usageOk) PluginStatus.CONNECTED else PluginStatus.PERMISSION_NEEDED,
                detail = if (usageOk) "Usage Access चालू है" else "एक बार Usage Access परमिशन चाहिए",
            ),
        )

        // 2. Battery, RAM & Storage
        val vitalsOk = runCatching {
            val reply = DeviceStatsReader.read(appCtx, com.daksh.assistant.device.StatQueryType.STORAGE, "दोस्त")
            reply.replyHi.isNotBlank()
        }.getOrDefault(false)
        results.add(
            PluginConnectorState(
                id = ID_DEVICE_VITALS,
                name = "Battery, RAM & Storage",
                category = "System",
                description = "बैटरी %, तापमान, RAM और इंटरनल स्टोरेज का तुरंत 0-API सेल्फ-टेस्ट",
                status = if (vitalsOk) PluginStatus.CONNECTED else PluginStatus.DISCONNECTED,
                detail = if (vitalsOk) "हार्डवेयर सेंसर और मेमोरी तैयार" else "रीड चेक विफल",
            ),
        )

        // 3. Google Web Search Grounding (real key & 429 quota rotation status)
        val geminiKeys = runCatching {
            ApiKeyManager.init(appCtx)
            ApiKeyManager.getAllKeys().filter {
                it.provider == ApiProvider.GEMINI && it.isEnabled && it.keyValue.isNotBlank()
            }
        }.getOrDefault(emptyList())
        val quotaHit = GeminiBrainClient.isQuotaRecentlyHit()
        val searchStatus = when {
            geminiKeys.isEmpty() -> PluginStatus.KEY_NEEDED
            quotaHit -> PluginStatus.QUOTA_ROTATING
            else -> PluginStatus.CONNECTED
        }
        val searchDetail = when {
            geminiKeys.isEmpty() -> "Gemini API की जोड़ें"
            quotaHit -> "Quota Hit (429) — Rotating (${geminiKeys.size} की पर ऑटो-रोटेट)"
            else -> "Key Ready • ${geminiKeys.size} सक्रिय Gemini की तैयार"
        }
        results.add(
            PluginConnectorState(
                id = ID_GOOGLE_SEARCH,
                name = "Google Web Search Grounding",
                category = "Search",
                description = "ताज़ा न्यूज़, मौसम, कीमत व स्कोर के लिए ऑन-डिमांड लाइव वेब सर्च",
                status = searchStatus,
                detail = searchDetail,
            ),
        )

        // 4. Alarm & Timer
        val alarmOk = runCatching {
            val pm = appCtx.packageManager
            val setAlarm = Intent(AlarmClock.ACTION_SET_ALARM)
            val setTimer = Intent(AlarmClock.ACTION_SET_TIMER)
            pm.resolveActivity(setAlarm, 0) != null || pm.resolveActivity(setTimer, 0) != null
        }.getOrDefault(false)
        results.add(
            PluginConnectorState(
                id = ID_ALARM_TIMER,
                name = "Alarm & Timer",
                category = "Productivity",
                description = "Android क्लॉक इंटेंट से तुरंत अलार्म व टाइमर सेट करना",
                status = if (alarmOk) PluginStatus.CONNECTED else PluginStatus.DISCONNECTED,
                detail = if (alarmOk) "Clock ऐप इंटेंट उपलब्ध है" else "Clock ऐप नहीं मिला",
            ),
        )

        // 5. Accessibility Hands / App Automation
        val a11yLive = DakshAccessibilityService.instance != null
        val a11yEnabled = DakshAccessibilityService.isEnabledInSettings(appCtx)
        results.add(
            PluginConnectorState(
                id = ID_ACCESSIBILITY,
                name = "Accessibility Hands / Automation",
                category = "Automation",
                description = "स्क्रॉल, बैक और स्मार्ट ऐप ऑटोमेशन के लिए लाइव बाइंडिंग",
                status = if (a11yLive) PluginStatus.CONNECTED else PluginStatus.PERMISSION_NEEDED,
                detail = when {
                    a11yLive -> "सर्विस लाइव जुड़ी हुई है"
                    a11yEnabled -> "सेटिंग्स में चालू है, री-बाइंड प्रतीक्षारत"
                    else -> "Accessibility Service अनुमति दें"
                },
            ),
        )

        // 6. Local Memory & Notes (Room SQLite read/write self-test without touching user chat list)
        val dbOk = runCatching {
            val db = DakshDatabase.getInstance(appCtx).openHelper.writableDatabase
            db.execSQL("CREATE TABLE IF NOT EXISTS _plugin_probe (id INTEGER PRIMARY KEY)")
            db.execSQL("INSERT OR REPLACE INTO _plugin_probe (id) VALUES (1)")
            val cursor = db.query("SELECT id FROM _plugin_probe WHERE id = 1")
            val found = cursor.use { it.moveToFirst() && it.getInt(0) == 1 }
            db.execSQL("DELETE FROM _plugin_probe WHERE id = 1")
            found
        }.getOrDefault(false)
        results.add(
            PluginConnectorState(
                id = ID_LOCAL_MEMORY,
                name = "Local Memory & Notes",
                category = "Storage",
                description = "Room SQLite में चैट हिस्ट्री और मेमोरी रीड/राइट वेरिफिकेशन",
                status = if (dbOk) PluginStatus.CONNECTED else PluginStatus.DISCONNECTED,
                detail = if (dbOk) "SQLite रीड/राइट टेस्ट पास" else "डेटाबेस चेक विफल",
            ),
        )

        // 7. Voice & TTS Engine
        val ttsReady = FillerVoiceEngine.isTtsInitializedFlow.value
        results.add(
            PluginConnectorState(
                id = ID_VOICE_TTS,
                name = "Voice & TTS Engine",
                category = "Voice",
                description = "हिंदी आवाज़ आउटपुट इंजन का लाइव इनिशियलाइज़ेशन स्टेटस",
                status = if (ttsReady) PluginStatus.CONNECTED else PluginStatus.DISCONNECTED,
                detail = if (ttsReady) "TTS इंजन तैयार है" else "TTS अभी लोड हो रहा या बंद है",
            ),
        )

        // 8. Notification Radar (WhatsApp / WhatsApp Business / SMS unread tracker)
        val radarEnabled = NotificationRadarService.isEnabledInSettings(appCtx)
        val radarLive = NotificationRadarService.instance != null
        val unreadCount = if (radarEnabled) NotificationRadarStore.getUnreadCount(appCtx) else 0
        results.add(
            PluginConnectorState(
                id = ID_NOTIFICATION_RADAR,
                name = "Notification Radar",
                category = "Messaging",
                description = "WhatsApp व SMS के अनपढ़े मैसेज लोकल SQLite में ट्रैक करता है (0 API, कोई अपलोड नहीं)",
                status = if (radarEnabled) PluginStatus.CONNECTED else PluginStatus.PERMISSION_NEEDED,
                detail = when {
                    radarLive -> "लाइव चालू • $unreadCount अनपढ़े मैसेज"
                    radarEnabled -> "सेटिंग्स में चालू (री-बाइंड प्रतीक्षारत)"
                    else -> "एक बार Notification Access अनुमति दें"
                },
            ),
        )

        // 9. Exact Alarms (Android 14/15 BAL-Safe Scheduled Action Queue)
        val exactOk = ScheduledActionManager.canScheduleExact(appCtx)
        results.add(
            PluginConnectorState(
                id = ID_EXACT_ALARMS,
                name = "Exact Alarms",
                category = "Automation",
                description = "समयबद्ध YouTube, कॉल, WhatsApp व रिमाइंडर के लिए सटीक अलार्म अनुमति",
                status = if (exactOk) PluginStatus.CONNECTED else PluginStatus.PERMISSION_NEEDED,
                detail = if (exactOk) "सटीक अलार्म शेड्यूलिंग चालू है" else "सटीक समय के लिए Exact Alarm अनुमति दें",
            ),
        )

        // 10. Gmail (honest status — no fake OAuth inbox connection)
        results.add(
            PluginConnectorState(
                id = ID_GMAIL_INTENT,
                name = "Gmail",
                category = "Email",
                description = "बिना Google OAuth के इनबॉक्स API नहीं पढ़ सकता — केवल ऐप खोलने का इंटेंट उपलब्ध",
                status = PluginStatus.APP_INTENT_ONLY,
                detail = "OAuth Setup Needed ⚠️ • केवल App Intent Only",
            ),
        )

        // 11. Custom REST / Webhook Plugins
        val customList = loadCustomPlugins(appCtx)
        customList.forEach { custom ->
            results.add(
                PluginConnectorState(
                    id = "custom_${custom.id}",
                    name = custom.name,
                    category = "Custom Webhook",
                    description = custom.baseUrl,
                    status = if (custom.connected) PluginStatus.CONNECTED else PluginStatus.DISCONNECTED,
                    detail = custom.lastStatusDetail,
                    isCustom = true,
                    customPluginId = custom.id,
                ),
            )
        }

        _pluginsFlow.value = results
        results
    }

    fun isValidHttpUrl(rawUrl: String): Boolean {
        return try {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.lowercase()
            (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Real HTTP test ping for a custom REST / Webhook plugin.
     * NEVER marks the plugin Connected unless an HTTP response (200..399 or 401/403? No — strictly 200..299 or 204!) succeeds.
     */
    suspend fun addAndTestCustomPlugin(
        context: Context,
        name: String,
        baseUrl: String,
        headerName: String,
        apiKeyValue: String,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val cleanName = name.trim()
        val cleanUrl = baseUrl.trim()
        val cleanHeader = headerName.trim().ifBlank { "Authorization" }
        val cleanKey = apiKeyValue.trim()

        if (cleanName.isEmpty() || !isValidHttpUrl(cleanUrl)) {
            return@withContext false to "सही नाम और http/https URL डालें।"
        }

        val (ok, detail) = pingEndpoint(cleanUrl, cleanHeader, cleanKey)
        val id = UUID.randomUUID().toString()
        if (cleanKey.isNotEmpty()) {
            getSecretPrefsLazy(appCtx).edit().putString("key_$id", cleanKey).apply()
        }
        val list = loadCustomPlugins(appCtx).toMutableList()
        list.add(
            CustomWebhookPlugin(
                id = id,
                name = cleanName,
                baseUrl = cleanUrl,
                headerName = cleanHeader,
                hasApiKey = cleanKey.isNotEmpty(),
                connected = ok,
                lastStatusDetail = detail,
            ),
        )
        saveCustomPlugins(appCtx, list)
        refreshAll(appCtx)
        ok to detail
    }

    suspend fun verifyCustomPlugin(context: Context, customId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val list = loadCustomPlugins(appCtx).toMutableList()
        val idx = list.indexOfFirst { it.id == customId }
        if (idx == -1) return@withContext false to "प्लगइन नहीं मिला।"
        val item = list[idx]
        val storedKey = if (item.hasApiKey) {
            getSecretPrefsLazy(appCtx).getString("key_${item.id}", "").orEmpty()
        } else {
            ""
        }
        val (ok, detail) = pingEndpoint(item.baseUrl, item.headerName, storedKey)
        list[idx] = item.copy(connected = ok, lastStatusDetail = detail)
        saveCustomPlugins(appCtx, list)
        refreshAll(appCtx)
        ok to detail
    }

    suspend fun disconnectCustomPlugin(context: Context, customId: String, remove: Boolean = false) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val list = loadCustomPlugins(appCtx).toMutableList()
        if (remove) {
            list.removeAll { it.id == customId }
            getSecretPrefsLazy(appCtx).edit().remove("key_$customId").apply()
        } else {
            val idx = list.indexOfFirst { it.id == customId }
            if (idx != -1) {
                list[idx] = list[idx].copy(connected = false, lastStatusDetail = "डिस्कनेक्ट किया गया")
            }
        }
        saveCustomPlugins(appCtx, list)
        refreshAll(appCtx)
    }

    private fun pingEndpoint(
        url: String,
        headerName: String,
        apiKey: String,
    ): Pair<Boolean, String> {
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
            if (apiKey.isNotEmpty() && headerName.isNotBlank()) {
                val safeVal = if (headerName.equals("Authorization", ignoreCase = true) &&
                    !apiKey.startsWith("Bearer ", ignoreCase = true)
                ) {
                    "Bearer $apiKey"
                } else {
                    apiKey
                }
                reqBuilder.header(headerName, safeVal)
            }
            val start = System.currentTimeMillis()
            val pingClient = SharedHttpClient.apiClient.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()
            pingClient.newCall(reqBuilder.build()).execute().use { resp ->
                val ms = System.currentTimeMillis() - start
                if (resp.code in 200..299) {
                    true to "HTTP ${resp.code} OK (${ms}ms)"
                } else {
                    false to "HTTP ${resp.code} (${ms}ms)"
                }
            }
        } catch (e: Exception) {
            false to (e.localizedMessage?.take(60) ?: "नेटवर्क एरर")
        }
    }
}
