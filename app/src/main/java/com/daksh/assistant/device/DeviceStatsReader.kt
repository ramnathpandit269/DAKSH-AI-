package com.daksh.assistant.device

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.Locale

enum class StatQueryType {
    SCREEN_TIME,
    TOP_APPS,
    BATTERY,
    STORAGE,
    RAM,
    VOLUME_RINGER,
    NETWORK,
    BRIGHTNESS,
}

data class DeviceStatReply(
    val type: StatQueryType,
    val replyHi: String,
    val needsUsagePermission: Boolean = false,
)

/**
 * Direct native Android device-stats reader (0 API calls, 0 screenshots).
 * NEVER launches com.android.settings to inspect information.
 */
object DeviceStatsReader {

    private val _usageAccessNeededFlow = MutableStateFlow(false)
    val usageAccessNeededFlow: StateFlow<Boolean> = _usageAccessNeededFlow.asStateFlow()

    fun setUsageAccessNeeded(needed: Boolean) {
        _usageAccessNeededFlow.value = needed
    }

    private val ACTION_OVERRIDE_REGEX = Regex(
        "(बढ़ाओ|बढ़ा दो|बढ़ा|कम करो|कम कर दो|फुल करो|म्यूट करो|बंद करो|चालू करो|ऑन करो|ऑफ करो|खोलो|खोल दो|सेटिंग्स|" +
            "badhao|badha do|kam karo|full karo|mute karo|band karo|chalu karo|on karo|off karo|kholo|open|turn on|turn off|increase|decrease|set volume|set brightness|brightness up|brightness down|volume up|volume down)",
        RegexOption.IGNORE_CASE,
    )

    private val TOP_APPS_REGEX = Regex(
        "(top\\s+apps?|most\\s+used\\s+apps?|सबसे\\s*ज़्यादा.*(?:ऐप|एप|यूज़|यूज|इस्तेमाल|चला)|सबसे\\s*ज्यादा.*(?:ऐप|एप|यूज़|यूज|इस्तेमाल|चला)|कौन\\s*सा\\s*(?:ऐप|एप).*(?:ज़्यादा|ज्यादा|चला)|sabse\\s*zyada.*(?:app|use|chala))",
        RegexOption.IGNORE_CASE,
    )

    private val SCREEN_TIME_REGEX = Regex(
        "(screen\\s*time|phone\\s*usage|app\\s*usage|usage\\s*stats|स्क्रीन\\s*टाइम|आज.*फोन.*कितन|फोन.*कितन.*चला|कितन.*देर.*चला|मोबाइल.*कितन.*चला|phone\\s*kitna\\s*chala|mobile\\s*kitna\\s*chala|aaj.*kitna\\s*use|kitni\\s*der\\s*chala)",
        RegexOption.IGNORE_CASE,
    )

    private val BATTERY_REGEX = Regex(
        "(बैटरी|battery|चार्जिंग|charging|charge\\s*kitna|चार्ज\\s*कितन|battery\\s*percent|battery\\s*temp|battery\\s*temperature|बैटरी\\s*तापमान)",
        RegexOption.IGNORE_CASE,
    )

    private val STORAGE_REGEX = Regex(
        "(स्टोरेज|storage|disk\\s*space|free\\s*space|space\\s*left|available\\s*storage|खाली\\s*जगह|स्पेस\\s*कितन|स्टोरेज\\s*कितन|kitna\\s*storage|storage\\s*kitna)",
        RegexOption.IGNORE_CASE,
    )

    private val RAM_REGEX = Regex(
        "(\\bram\\b|रैम|मेमोरी\\s*कितन|memory\\s*usage|free\\s*ram|available\\s*ram|ram\\s*kitni|kitni\\s*ram)",
        RegexOption.IGNORE_CASE,
    )

    private val VOLUME_RINGER_REGEX = Regex(
        "(वॉल्यूम\\s*कितन|आवाज़\\s*कितन|आवाज\\s*कितन|volume\\s*level|volume\\s*kitna|ringer\\s*mode|रिंगर|साइलेंट\\s*मोड|silent\\s*mode|mute\\s*hai|म्यूट\\s*है|वाइब्रेट\\s*मोड|vibrate\\s*mode)",
        RegexOption.IGNORE_CASE,
    )

    private val NETWORK_REGEX = Regex(
        "(wi[-\\s]?fi\\s*(?:status|connected|on|hai)|वाईफाई\\s*(?:स्टेटस|चालू|कनेक्ट|है)|नेटवर्क\\s*(?:स्टेटस|कैसा|कौन|है)|network\\s*status|internet\\s*(?:status|chal|on|hai|connected)|मोबाइल\\s*डेटा\\s*(?:चालू|ऑन|है)|data\\s*(?:on\\s*hai|status)|online\\s*hai)",
        RegexOption.IGNORE_CASE,
    )

    private val BRIGHTNESS_INFO_REGEX = Regex(
        "(ब्राइटनेस\\s*कितन|रोशनी\\s*कितन|brightness\\s*level|brightness\\s*kitni|screen\\s*brightness\\s*level)",
        RegexOption.IGNORE_CASE,
    )

    fun classify(rawInput: String): StatQueryType? {
        val clean = rawInput.trim()
        if (clean.isEmpty()) return null
        // Skip action commands like "वॉल्यूम बढ़ाओ", "वाईफाई सेटिंग्स खोलो", "ब्राइटनेस कम करो"
        if (ACTION_OVERRIDE_REGEX.containsMatchIn(clean)) return null

        return when {
            TOP_APPS_REGEX.containsMatchIn(clean) -> StatQueryType.TOP_APPS
            SCREEN_TIME_REGEX.containsMatchIn(clean) -> StatQueryType.SCREEN_TIME
            BATTERY_REGEX.containsMatchIn(clean) -> StatQueryType.BATTERY
            STORAGE_REGEX.containsMatchIn(clean) -> StatQueryType.STORAGE
            RAM_REGEX.containsMatchIn(clean) -> StatQueryType.RAM
            VOLUME_RINGER_REGEX.containsMatchIn(clean) -> StatQueryType.VOLUME_RINGER
            NETWORK_REGEX.containsMatchIn(clean) -> StatQueryType.NETWORK
            BRIGHTNESS_INFO_REGEX.containsMatchIn(clean) -> StatQueryType.BRIGHTNESS
            else -> null
        }
    }

    fun hasUsageAccess(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName,
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName,
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Throwable) {
            false
        }
    }

    fun openUsageAccessSettings(context: Context): Boolean {
        return try {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun read(
        context: Context,
        type: StatQueryType,
        userTitle: String,
        fromOverlay: Boolean = false,
    ): DeviceStatReply {
        val safeTitle = userTitle.trim().ifBlank { "दोस्त" }
        return try {
            when (type) {
                StatQueryType.SCREEN_TIME, StatQueryType.TOP_APPS -> readUsageStats(context, type, safeTitle, fromOverlay)
                StatQueryType.BATTERY -> DeviceStatReply(type, readBatteryHindi(context, safeTitle))
                StatQueryType.STORAGE -> DeviceStatReply(type, readStorageHindi(safeTitle))
                StatQueryType.RAM -> DeviceStatReply(type, readRamHindi(context, safeTitle))
                StatQueryType.VOLUME_RINGER -> DeviceStatReply(type, readVolumeRingerHindi(context, safeTitle))
                StatQueryType.NETWORK -> DeviceStatReply(type, readNetworkHindi(context, safeTitle))
                StatQueryType.BRIGHTNESS -> DeviceStatReply(type, readBrightnessHindi(context, safeTitle))
            }
        } catch (_: Throwable) {
            DeviceStatReply(
                type = type,
                replyHi = "$safeTitle, अभी डिवाइस की जानकारी नहीं पढ़ पाया। कृपया थोड़ी देर में फिर पूछें।",
            )
        }
    }

    private fun readUsageStats(
        context: Context,
        type: StatQueryType,
        title: String,
        fromOverlay: Boolean,
    ): DeviceStatReply {
        if (!hasUsageAccess(context)) {
            setUsageAccessNeeded(true)
            val actionHint = if (fromOverlay) {
                "Daksh ऐप खोलकर Usage Access बटन से सीधे अनुमति दें।"
            } else {
                "नीचे दिए बटन से सीधे अनुमति दें।"
            }
            return DeviceStatReply(
                type = type,
                replyHi = "$title, आज का स्क्रीन टाइम और टॉप ऐप्स बताने के लिए एक बार Usage Access परमिशन चाहिए। $actionHint",
                needsUsagePermission = true,
            )
        }
        setUsageAccessNeeded(false)
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return DeviceStatReply(type, "$title, इस फ़ोन पर Usage Stats उपलब्ध नहीं है।")

        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfDay = cal.timeInMillis

        val statsList = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, now)
            .orEmpty()
        val mergedByPkg = LinkedHashMap<String, Long>()
        for (stat in statsList) {
            val fg = stat.totalTimeInForeground
            val pkg = stat.packageName ?: continue
            if (fg <= 0L || stat.lastTimeUsed < startOfDay) continue
            if (pkg == context.packageName || pkg.contains("launcher", ignoreCase = true) || pkg == "android") {
                continue
            }
            mergedByPkg[pkg] = (mergedByPkg[pkg] ?: 0L) + fg
        }

        val sorted = mergedByPkg.entries.sortedByDescending { it.value }
        val totalMs = sorted.sumOf { it.value }
        if (sorted.isEmpty() || totalMs < 60_000L) {
            return DeviceStatReply(type, "आज अभी तक बहुत कम स्क्रीन टाइम रिकॉर्ड हुआ है, $title।")
        }

        val pm = context.packageManager
        val topNames = sorted.take(3).mapNotNull { entry ->
            if (entry.value < 60_000L) null else resolveAppLabel(pm, entry.key)
        }.distinct()

        val durationText = formatDurationHi(totalMs)
        val topLine = when (topNames.size) {
            0 -> ""
            1 -> "सबसे ज़्यादा ${topNames[0]} यूज़ हुआ है।"
            2 -> "सबसे ज़्यादा ${topNames[0]} और ${topNames[1]} यूज़ हुए हैं।"
            else -> "सबसे ज़्यादा ${topNames[0]}, ${topNames[1]} और ${topNames[2]} यूज़ हुए हैं।"
        }

        val reply = if (type == StatQueryType.TOP_APPS && topNames.isNotEmpty()) {
            "आज $topLine कुल स्क्रीन टाइम $durationText है।"
        } else {
            if (topLine.isNotEmpty()) {
                "आज आपका फोन $durationText चला है। $topLine"
            } else {
                "आज आपका फोन $durationText चला है, $title।"
            }
        }
        return DeviceStatReply(type, reply.trim(), needsUsagePermission = false)
    }

    private fun readBatteryHindi(context: Context, title: String): String {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return "$title, बैटरी जानकारी अभी नहीं मिल सकी।"
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) (level * 100) / scale else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val tempC = tempTenths / 10f

        val chargeState = when {
            status == BatteryManager.BATTERY_STATUS_FULL -> "फुल चार्ज है"
            isCharging -> "चार्ज हो रही है"
            else -> "डिसचार्ज हो रही है"
        }
        val tempNote = if (tempC > 0f) {
            " तापमान ${String.format(Locale.US, "%.1f", tempC)}°C है।"
        } else {
            ""
        }
        return if (pct >= 0) {
            "बैटरी अभी $pct% है और $chargeState।$tempNote"
        } else {
            "$title, बैटरी प्रतिशत नहीं पढ़ सका।"
        }
    }

    private fun readStorageHindi(title: String): String {
        val stat = StatFs(Environment.getDataDirectory().path)
        val blockSize = stat.blockSizeLong
        val totalBytes = stat.blockCountLong * blockSize
        val freeBytes = stat.availableBlocksLong * blockSize
        val totalGb = totalBytes / (1024.0 * 1024.0 * 1024.0)
        val freeGb = freeBytes / (1024.0 * 1024.0 * 1024.0)
        return "फ़ोन में ${String.format(Locale.US, "%.1f", freeGb)} GB स्टोरेज खाली है, कुल ${String.format(Locale.US, "%.1f", totalGb)} GB में से।"
            .ifBlank { "$title, स्टोरेज जानकारी उपलब्ध नहीं है।" }
    }

    private fun readRamHindi(context: Context, title: String): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return "$title, RAM जानकारी उपलब्ध नहीं है।"
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        val freeGb = memInfo.availMem / (1024.0 * 1024.0 * 1024.0)
        val usedGb = (totalGb - freeGb).coerceAtLeast(0.0)
        return "अभी ${String.format(Locale.US, "%.1f", freeGb)} GB RAM खाली है (${String.format(Locale.US, "%.1f", usedGb)}/${String.format(Locale.US, "%.1f", totalGb)} GB उपयोग में)।"
    }

    private fun readVolumeRingerHindi(context: Context, title: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "$title, वॉल्यूम स्थिति उपलब्ध नहीं है।"
        val maxMedia = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curMedia = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val mediaPct = (curMedia * 100) / maxMedia
        val ringerHi = when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "साइलेंट"
            AudioManager.RINGER_MODE_VIBRATE -> "वाइब्रेट"
            else -> "सामान्य"
        }
        return "मीडिया वॉल्यूम $mediaPct% पर है और फ़ोन $ringerHi मोड में है।"
    }

    private fun readNetworkHindi(context: Context, title: String): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "$title, नेटवर्क स्थिति उपलब्ध नहीं है।"
        val active = cm.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return "फ़ोन अभी ऑफ़लाइन है, कोई इंटरनेट कनेक्शन नहीं मिला।"
        }
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "फ़ोन Wi-Fi से ऑनलाइन है।"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "फ़ोन मोबाइल डेटा से ऑनलाइन है।"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "फ़ोन ईथरनेट से ऑनलाइन है।"
            else -> "फ़ोन इंटरनेट से कनेक्ट है।"
        }
    }

    private fun readBrightnessHindi(context: Context, title: String): String {
        return try {
            val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            val pct = ((raw.coerceIn(0, 255)) * 100) / 255
            val mode = try {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
            } catch (_: Throwable) {
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            }
            val modeHi = if (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) " (ऑटो मोड)" else ""
            "स्क्रीन ब्राइटनेस अभी $pct%$modeHi पर है।"
        } catch (_: Throwable) {
            "$title, ब्राइटनेस स्तर अभी नहीं पढ़ पाया।"
        }
    }

    private fun formatDurationHi(ms: Long): String {
        val totalMinutes = (ms / 60_000L).coerceAtLeast(1L)
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return when {
            hours > 0 && mins > 0 -> "$hours घंटे $mins मिनट"
            hours > 0 -> "$hours घंटे"
            else -> "$mins मिनट"
        }
    }

    private fun resolveAppLabel(pm: PackageManager, packageName: String): String {
        return try {
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString().trim().ifBlank { shortPkgName(packageName) }
        } catch (_: Throwable) {
            shortPkgName(packageName)
        }
    }

    private fun shortPkgName(pkg: String): String =
        pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
}
