package com.daksh.assistant.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.app.AlarmManager
import androidx.core.content.ContextCompat
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.MediaApiPrefs
import com.daksh.assistant.voice.ElevenLabsVoiceClient
import com.daksh.assistant.voice.GeminiTtsClient
import org.json.JSONArray
import org.json.JSONObject

data class InstalledAppCapability(
    val label: String,
    val packageName: String,
)

data class LiveCapabilityInventory(
    val capturedAtMs: Long,
    val geminiLlmEnabledKeys: Int,
    val geminiLlmReadyKeys: Int,
    val geminiLlmCoolingKeys: Int,
    val geminiTtsReady: Boolean,
    val elevenLabsReady: Boolean,
    val elevenLabsEnabledKeys: Int,
    val imagenAvailableNow: Boolean,
    val imagenModel: String,
    val veoAvailableNow: Boolean,
    val veoModel: String,
    val alarmExactReady: Boolean,
    val phoneCallReady: Boolean,
    val smsReady: Boolean,
    val accessibilityUiReady: Boolean,
    val currentForegroundPackage: String,
    val installedApps: List<InstalledAppCapability>,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put(
            "builtin_apis",
            JSONObject().apply {
                put(
                    "gemini_llm",
                    JSONObject()
                        .put("available", geminiLlmEnabledKeys > 0)
                        .put("enabled_keys", geminiLlmEnabledKeys)
                        .put("ready_keys_no_cooldown", geminiLlmReadyKeys)
                        .put("cooling_429_keys", geminiLlmCoolingKeys),
                )
                put(
                    "gemini_tts",
                    JSONObject().put("available", geminiTtsReady),
                )
                put(
                    "elevenlabs_tts",
                    JSONObject()
                        .put("available", elevenLabsReady)
                        .put("enabled_keys", elevenLabsEnabledKeys),
                )
                put(
                    "android_tts_offline_hi_in",
                    JSONObject().put("available", true),
                )
                put(
                    "imagen_photo_gen",
                    JSONObject()
                        .put("available_now", imagenAvailableNow)
                        .put("model", imagenModel),
                )
                put(
                    "veo_video_gen",
                    JSONObject()
                        .put("available_now", veoAvailableNow)
                        .put("model", veoModel),
                )
                put("alarm_manager_exact", JSONObject().put("available", alarmExactReady))
                put("phone_call_direct", JSONObject().put("available", phoneCallReady))
                put("sms_send", JSONObject().put("available", smsReady))
                put(
                    "accessibility_ui_control",
                    JSONObject()
                        .put("available", accessibilityUiReady)
                        .put("foreground_package", currentForegroundPackage),
                )
            },
        )
        put(
            "installed_apps",
            JSONArray().apply {
                installedApps.forEach { app ->
                    put(
                        JSONObject()
                            .put("name", app.label)
                            .put("package", app.packageName),
                    )
                }
            },
        )
    }

    fun compactSummaryForPrompt(): String = toJson().toString()
}

/**
 * Dynamically inspects live built-in APIs (enabled keys, quota cooldowns, toggles, permissions)
 * and launchable installed apps via PackageManager so the LLM plans ONLY from real capabilities.
 */
object CapabilityInventory {

    private const val APP_CACHE_TTL_MS = 10_000L
    private const val MAX_REPORTED_APPS = 45

    @Volatile
    private var cachedApps: List<InstalledAppCapability> = emptyList()

    @Volatile
    private var cachedAppsAtMs: Long = 0L

    private val HIGH_PRIORITY_HINTS = listOf(
        "gemini", "chatgpt", "bard", "copilot", "perplexity", "claude", "aistudio", "studio",
        "youtube", "whatsapp", "instagram", "telegram", "chrome", "browser",
        "meesho", "amazon", "flipkart", "myntra", "blinkit", "zepto", "swiggy", "zomato",
        "spotify", "netflix", "hotstar", "gallery", "photos", "camera", "maps", "clock",
        "contacts", "dialer", "phone", "play", "vending", "drive", "gmail", "docs", "notes",
        "canva", "capcut", "inshot", "grok", "meta",
    )

    fun collect(context: Context): LiveCapabilityInventory {
        val appCtx = context.applicationContext
        runCatching { MediaApiPrefs.init(appCtx) }
        runCatching { ElevenLabsVoiceClient.initPrefs(appCtx) }
        runCatching { GeminiTtsClient.initPrefs(appCtx) }

        val allKeys = runCatching { ApiKeyManager.getAllKeys() }.getOrDefault(emptyList())
        val now = System.currentTimeMillis()

        val geminiKeys = allKeys.filter { it.provider == ApiProvider.GEMINI && it.isEnabled && it.keyValue.isNotBlank() }
        val geminiCooling = geminiKeys.count { it.cooldownUntilMs > now }
        val geminiReady = (geminiKeys.size - geminiCooling).coerceAtLeast(0)

        val elKeys = allKeys.filter { it.provider == ApiProvider.ELEVENLABS && it.isEnabled && it.keyValue.isNotBlank() }
        val elReady = runCatching { ElevenLabsVoiceClient.isReadyForSpeech(appCtx) }.getOrDefault(false)
        val geminiTtsReady = runCatching { GeminiTtsClient.isReadyForSpeech(appCtx) }.getOrDefault(false)

        val imagenEnabled = MediaApiPrefs.imagenEnabledFlow.value
        val imagenKeyPresent = MediaApiPrefs.imagenKeyFlow.value.isNotBlank() || geminiKeys.isNotEmpty()
        val veoEnabled = MediaApiPrefs.veoEnabledFlow.value
        val veoKeyPresent = MediaApiPrefs.veoKeyFlow.value.isNotBlank() || geminiKeys.isNotEmpty()

        val alarmExactReady = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.canScheduleExactAlarms() == true
        } else {
            true
        }

        val phoneReady = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED

        val smsReady = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.SEND_SMS,
        ) == PackageManager.PERMISSION_GRANTED

        val a11y = DakshAccessibilityService.instance
        val fgPkg = runCatching { a11y?.getForegroundPackage().orEmpty() }.getOrDefault("")

        return LiveCapabilityInventory(
            capturedAtMs = now,
            geminiLlmEnabledKeys = geminiKeys.size,
            geminiLlmReadyKeys = geminiReady,
            geminiLlmCoolingKeys = geminiCooling,
            geminiTtsReady = geminiTtsReady,
            elevenLabsReady = elReady,
            elevenLabsEnabledKeys = elKeys.size,
            imagenAvailableNow = imagenEnabled && imagenKeyPresent && geminiReady > 0,
            imagenModel = MediaApiPrefs.imagenModelFlow.value,
            veoAvailableNow = veoEnabled && veoKeyPresent && geminiReady > 0,
            veoModel = MediaApiPrefs.veoModelFlow.value,
            alarmExactReady = alarmExactReady,
            phoneCallReady = phoneReady,
            smsReady = smsReady,
            accessibilityUiReady = a11y != null,
            currentForegroundPackage = fgPkg,
            installedApps = loadInstalledLaunchableApps(appCtx),
        )
    }

    private fun loadInstalledLaunchableApps(context: Context): List<InstalledAppCapability> {
        val now = System.currentTimeMillis()
        if (cachedApps.isNotEmpty() && now - cachedAppsAtMs < APP_CACHE_TTL_MS) {
            return cachedApps
        }
        val pm = context.packageManager
        val selfPkg = context.packageName
        val launcherIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = runCatching {
            pm.queryIntentActivities(launcherIntent, 0)
        }.getOrDefault(emptyList())

        val seenPackages = HashSet<String>()
        val collected = ArrayList<InstalledAppCapability>()
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == selfPkg || !seenPackages.add(pkg)) continue
            val lowerPkg = pkg.lowercase()
            if (lowerPkg.contains("launcher") && !lowerPkg.contains("chrome")) continue
            val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault("")
            if (label.isBlank()) continue
            collected.add(InstalledAppCapability(label = label.take(40), packageName = pkg))
        }

        val prioritized = collected.sortedWith(
            compareByDescending<InstalledAppCapability> { app ->
                val hay = "${app.label.lowercase()} ${app.packageName.lowercase()}"
                HIGH_PRIORITY_HINTS.any { hay.contains(it) }
            }.thenBy { it.label.lowercase() },
        ).take(MAX_REPORTED_APPS)

        cachedApps = prioritized
        cachedAppsAtMs = now
        return prioritized
    }
}
