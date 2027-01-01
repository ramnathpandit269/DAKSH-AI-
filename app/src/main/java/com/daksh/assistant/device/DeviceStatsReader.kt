package com.daksh.assistant.device

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

enum class StatQueryType {
    SCREEN_TIME,
    TOP_APPS,
    BATTERY,
    STORAGE,
    RAM,
    VOLUME_RINGER,
    NETWORK,
    BRIGHTNESS,
    DEVICE_INFO,
    TORCH_ON,
    TORCH_OFF,
    TORCH_TOGGLE,
    VOLUME_UP,
    VOLUME_DOWN,
    VOLUME_MAX,
    VOLUME_SILENT,
    VOLUME_PANEL,
    CONNECTIVITY_PANEL,
    CURRENT_TIME,
}

data class DeviceStatReply(
    val type: StatQueryType,
    val replyHi: String,
    val needsUsagePermission: Boolean = false,
)

/**
 * Direct native Android device-stats reader, hardware identity/specs inspector,
 * and zero-search Quick Settings controller (0 API calls, 0 screenshots).
 * NEVER launches com.android.settings main app or types in its search bar to read info
 * or toggle quick settings.
 */
object DeviceStatsReader {

    private enum class VolumeAction {
        UP,
        DOWN,
        MAX,
        SILENT,
    }

    private val _usageAccessNeededFlow = MutableStateFlow(false)
    val usageAccessNeededFlow: StateFlow<Boolean> = _usageAccessNeededFlow.asStateFlow()

    private val torchStateMap = ConcurrentHashMap<String, Boolean>()
    private val torchCallbackRegistered = AtomicBoolean(false)
    @Volatile
    private var lastKnownTorchOn = false

    fun setUsageAccessNeeded(needed: Boolean) {
        _usageAccessNeededFlow.value = needed
    }

    private val ACTION_OVERRIDE_REGEX = Regex(
        "(बढ़ाओ|बढ़ा दो|बढ़ा|कम करो|कम कर दो|फुल करो|म्यूट करो|साइलेंट करो|बंद करो|चालू करो|ऑन करो|ऑफ करो|खोलो|खोल दो|सेटिंग्स|" +
            "badhao|badha do|kam karo|full karo|mute karo|silent karo|band karo|chalu karo|on karo|off karo|kholo|open|turn on|turn off|increase|decrease|set volume|set brightness|brightness up|brightness down|volume up|volume down)",
        RegexOption.IGNORE_CASE,
    )

    private val EXTERNAL_SHOPPING_COMPARE_REGEX = Regex(
        "(कीमत|price|खरीद|buy|तुलना|compare|review|रिव्यू|launch|लॉन्च|iphone|आईफोन|ipad|laptop|लैपटॉप|नया\\s*फोन|new\\s*phone)",
        RegexOption.IGNORE_CASE,
    )

    private val STATUS_QUESTION_TAIL_REGEX = Regex(
        "(है\\s*क्या|क्या\\s*है|कितना\\s*है|कितनी\\s*है|स्टेटस|status|hai\\s*kya|kya\\s*hai|kitna|kitni|check|बताओ|batao|क्यों\\s*नहीं|why)",
        RegexOption.IGNORE_CASE,
    )

    // --- Quick Settings Controls (Part 2) ---
    private val TORCH_MENTION_REGEX = Regex(
        "(टॉर्च|फ्लैशलाइट|फ्लैश\\s*लाइट|torch|flashlight|flash\\s*light)",
        RegexOption.IGNORE_CASE,
    )
    private val TORCH_TOGGLE_REGEX = Regex(
        "(चालू\\s*(?:या|अथवा|/)\\s*बंद|ऑन\\s*(?:या|अथवा|/)\\s*ऑफ|टॉगल|on\\s*(?:or|/)\\s*off|toggle)",
        RegexOption.IGNORE_CASE,
    )
    private val TORCH_OFF_REGEX = Regex(
        "(बंद|ऑफ|बुझा|बुझाओ|off|band|bujhao|bujha|stop|disable)",
        RegexOption.IGNORE_CASE,
    )
    private val TORCH_ON_REGEX = Regex(
        "(चालू|ऑन|जलाओ|जला|लगाओ|खोलो|on|chalu|jalao|jala|start|enable)",
        RegexOption.IGNORE_CASE,
    )

    private val VOLUME_WORD_REGEX = Regex(
        "(वॉल्यूम|आवाज़|आवाज|साउंड|volume|sound|awaz)",
        RegexOption.IGNORE_CASE,
    )
    private val VOLUME_PANEL_REGEX = Regex(
        "((?:वॉल्यूम|आवाज़|आवाज|volume).*(?:पैनल|स्लाइडर|सेटिंग|panel|slider|settings).*(?:खोल|दिखा|open|show)|(?:पैनल|panel).*(?:वॉल्यूम|volume))",
        RegexOption.IGNORE_CASE,
    )
    private val VOLUME_MAX_REGEX = Regex(
        "(फुल|मैक्स|अधिकतम|पूरी|पूरा|max|full|maximum|100)",
        RegexOption.IGNORE_CASE,
    )
    private val VOLUME_UP_REGEX = Regex(
        "(बढ़ा|तेज|तेज़|ज्यादा|ज़्यादा|ऊपर|अप|बड़ा|up|badha|badhao|increase|raise|high|tez|zyada)",
        RegexOption.IGNORE_CASE,
    )
    private val VOLUME_DOWN_REGEX = Regex(
        "(कम|धीमी|धीमा|नीचे|डाउन|घटा|down|kam|decrease|lower|low|dheema|dheemi|ghata)",
        RegexOption.IGNORE_CASE,
    )
    private val SILENT_ACTION_REGEX = Regex(
        "((?:साइलेंट|म्यूट|silent|silence|mute).*(?:करो|कर\\s*दो|कर\\s*दे|लगा|डाल|बंद|मोड\\s*(?:चालू|ऑन|लगा)|karo|kar\\s*do|kar\\s*de|enable|turn\\s*on|put)|" +
            "(?:फोन|फ़ोन|मोबाइल|वॉल्यूम|आवाज़|आवाज|रिंगर|phone|mobile|volume|ringer)\\s*(?:को\\s*)?(?:साइलेंट|म्यूट|silent|mute))",
        RegexOption.IGNORE_CASE,
    )

    private val CONNECTIVITY_TARGET_REGEX = Regex(
        "(वाईफाई|वाई-फाई|वाइफाइ|वाइफ़ाई|वाई\\s*फाई|wifi|wi-fi|wi\\s*fi|" +
            "मोबाइल\\s*डेटा|mobile\\s*data|cellular\\s*data|" +
            "हॉटस्पॉट|hotspot|tether|" +
            "इंटरनेट\\s*(?:चालू|बंद|ऑन|ऑफ|पैनल|सेटिंग)|internet\\s*(?:on|off|panel|toggle|chalu|band))",
        RegexOption.IGNORE_CASE,
    )
    private val CONNECTIVITY_ACTION_REGEX = Regex(
        "(चालू|बंद|ऑन|ऑफ|खोल|कनेक्ट|डिस्कनेक्ट|पैनल|on|off|chalu|band|open|toggle|enable|disable|connect|panel)",
        RegexOption.IGNORE_CASE,
    )

    // --- Phone Identity & Specs (Part 1) ---
    private val DEVICE_INFO_REGEX = Regex(
        "(मेरा\\s*(?:फोन|फ़ोन|मोबाइल|डिवाइस)\\s*कौन\\s*सा\\s*है|" +
            "कौन\\s*सा\\s*(?:फोन|फ़ोन|मोबाइल|डिवाइस)\\s*है|" +
            "यह\\s*कौन\\s*सा\\s*(?:फोन|फ़ोन|मोबाइल)\\s*है|" +
            "(?:फोन|फ़ोन|मोबाइल|डिवाइस|phone|mobile|device)\\s*(?:का|के|की)?\\s*(?:नाम|मॉडल|ब्रांड|वर्ज़न|वर्जन|स्पेक्स|स्पेसिफिकेशन|प्रोसेसर|चिपसेट|जानकारी|डिटेल|model|brand|name|version|specs?|processor|chipset|hardware|details?|info)|" +
            "मॉडल\\s*(?:नंबर|क्या\\s*है|कौन\\s*सा|बताओ|बता)|" +
            "ब्रांड\\s*(?:क्या\\s*है|कौन\\s*सा|बताओ|बता)|" +
            "(?:android|एंड्रॉयड|एंड्रॉइड)\\s*(?:वर्ज़न|वर्जन|version)|" +
            "(?:प्रोसेसर|चिपसेट|स्पेक्स|स्पेसिफिकेशन|processor|chipset|soc|specs?)\\s*(?:क्या|कौन|बताओ|बता|दिखाओ)|" +
            "(?:मेरे|इस)\\s*(?:फोन|फ़ोन|मोबाइल)\\s*(?:के|का|की)\\s*(?:स्पेक्स|स्पेसिफिकेशन|प्रोसेसर|मॉडल|ब्रांड|नाम)|" +
            "mere\\s*(?:phone|mobile)\\s*(?:ka\\s*naam|kaun\\s*sa|model|brand|specs)|" +
            "mera\\s*(?:phone|mobile)\\s*kaun\\s*sa\\s*hai|" +
            "phone\\s*ka\\s*naam|model\\s*number|brand\\s*kya\\s*hai|device\\s*name|about\\s*phone)",
        RegexOption.IGNORE_CASE,
    )

    // --- Existing Local System Stats ---
    private val TOP_APPS_REGEX = Regex(
        "(top\\s+apps?|most\\s+used\\s+apps?|सबसे\\s*ज़्यादा.*(?:ऐप|एप|यूज़|यूज|इस्तेमाल|चला)|सबसे\\s*ज्यादा.*(?:ऐप|एप|यूज़|यूज|इस्तेमाल|चला)|कौन\\s*सा\\s*(?:ऐप|एप).*(?:ज़्यादा|ज्यादा|चला)|sabse\\s*zyada.*(?:app|use|chala))",
        RegexOption.IGNORE_CASE,
    )

    private val CURRENT_TIME_REGEX = Regex(
        "(कितने\\s*बजे|क्या\\s*बजे|अभी\\s*(?:टाइम|समय|वक्त|वक़्त)|टाइम\\s*क्या|समय\\s*क्या|सही\\s*(?:टाइम|समय)|घड़ी\\s*(?:में|का)|what\\s*time\\s*is\\s*it|current\\s*time|time\\s*(?:kya|bat(?:ao|a|aie))|samay\\s*(?:kya|batao)|kitne\\s*baje)",
        RegexOption.IGNORE_CASE,
    )

    private val TIME_EXCLUSION_REGEX = Regex(
        "(अलार्म|alarm|टाइमर|timer|स्क्रीन\\s*टाइम|screen\\s*time|मिनट\\s*बाद|सेकंड\\s*बाद|घंटे\\s*बाद|later|after|weather|मौसम|रिमाइंडर|reminder)",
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
        "(\\bram\\b|रैम|रेम|मेमोरी\\s*कितन|memory\\s*usage|free\\s*ram|available\\s*ram|ram\\s*kitn[ia]|rem\\s*kitn[ia]|kitn[ia]\\s*ram)",
        RegexOption.IGNORE_CASE,
    )

    private val VOLUME_RINGER_REGEX = Regex(
        "(वॉल्यूम\\s*कितन|आवाज़\\s*कितन|आवाज\\s*कितन|volume\\s*level|volume\\s*kitna|ringer\\s*mode|रिंगर|साइलेंट\\s*मोड.*(?:है|क्या)|silent\\s*mode.*(?:status|hai|on)|mute\\s*hai|म्यूट\\s*है|वाइब्रेट\\s*मोड|vibrate\\s*mode)",
        RegexOption.IGNORE_CASE,
    )

    private val NETWORK_REGEX = Regex(
        "(wi[-\\s]?fi\\s*(?:status|connected|on|hai)|वाईफाई\\s*(?:स्टेटस|कनेक्ट|है\\s*क्या)|नेटवर्क\\s*(?:स्टेटस|कैसा|कौन|है)|network\\s*status|internet\\s*(?:status|chal|connected)|मोबाइल\\s*डेटा\\s*(?:ऑन\\s*है|चालू\\s*है)|data\\s*(?:on\\s*hai|status)|online\\s*hai)",
        RegexOption.IGNORE_CASE,
    )

    private val BRIGHTNESS_INFO_REGEX = Regex(
        "(ब्राइटनेस\\s*कितन|रोशनी\\s*कितन|brightness\\s*level|brightness\\s*kitni|screen\\s*brightness\\s*level)",
        RegexOption.IGNORE_CASE,
    )

    fun classify(rawInput: String): StatQueryType? {
        val clean = rawInput.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase(Locale.ROOT)

        // 1. Direct Quick Settings Controls (executed natively without Settings app search)
        classifyQuickSettingControl(clean, lower)?.let { return it }

        // Skip action commands like "ब्राइटनेस कम करो", "ब्लूटूथ सेटिंग्स खोलो"
        if (ACTION_OVERRIDE_REGEX.containsMatchIn(clean) && !CURRENT_TIME_REGEX.containsMatchIn(clean)) return null

        if (CURRENT_TIME_REGEX.containsMatchIn(clean) && !TIME_EXCLUSION_REGEX.containsMatchIn(clean)) {
            return StatQueryType.CURRENT_TIME
        }

        val isExternalShoppingOrCompare = EXTERNAL_SHOPPING_COMPARE_REGEX.containsMatchIn(clean)

        return when {
            !isExternalShoppingOrCompare && DEVICE_INFO_REGEX.containsMatchIn(clean) -> StatQueryType.DEVICE_INFO
            TOP_APPS_REGEX.containsMatchIn(clean) -> StatQueryType.TOP_APPS
            SCREEN_TIME_REGEX.containsMatchIn(clean) -> StatQueryType.SCREEN_TIME
            BATTERY_REGEX.containsMatchIn(clean) -> StatQueryType.BATTERY
            !isExternalShoppingOrCompare && STORAGE_REGEX.containsMatchIn(clean) -> StatQueryType.STORAGE
            !isExternalShoppingOrCompare && RAM_REGEX.containsMatchIn(clean) -> StatQueryType.RAM
            VOLUME_RINGER_REGEX.containsMatchIn(clean) -> StatQueryType.VOLUME_RINGER
            NETWORK_REGEX.containsMatchIn(clean) -> StatQueryType.NETWORK
            BRIGHTNESS_INFO_REGEX.containsMatchIn(clean) -> StatQueryType.BRIGHTNESS
            else -> null
        }
    }

    private fun classifyQuickSettingControl(clean: String, lower: String): StatQueryType? {
        val isTroubleshootingOrQuestion = STATUS_QUESTION_TAIL_REGEX.containsMatchIn(clean) &&
            !Regex("(करो|कर\\s*दो|खोलो|बढ़ाओ|कम\\s*करो|चालू|बंद|karo|open|turn)").containsMatchIn(clean)

        // Flashlight / Torch
        if (TORCH_MENTION_REGEX.containsMatchIn(clean) && !isTroubleshootingOrQuestion) {
            return when {
                TORCH_TOGGLE_REGEX.containsMatchIn(clean) -> StatQueryType.TORCH_TOGGLE
                TORCH_OFF_REGEX.containsMatchIn(clean) -> StatQueryType.TORCH_OFF
                TORCH_ON_REGEX.containsMatchIn(clean) -> StatQueryType.TORCH_ON
                else -> null
            }
        }

        // Compact Volume Panel
        if (VOLUME_PANEL_REGEX.containsMatchIn(clean)) {
            return StatQueryType.VOLUME_PANEL
        }

        // Silent / Mute action (ensure questions like "साइलेंट मोड में है क्या" fall through to VOLUME_RINGER)
        val isExactSilentToken = lower in setOf("साइलेंट", "म्यूट", "silent", "mute", "साइलेंट मोड", "silent mode")
        if ((SILENT_ACTION_REGEX.containsMatchIn(clean) || isExactSilentToken) && !STATUS_QUESTION_TAIL_REGEX.containsMatchIn(clean)) {
            return StatQueryType.VOLUME_SILENT
        }

        // Volume Up / Down / Max
        if (VOLUME_WORD_REGEX.containsMatchIn(clean) && !Regex("(कितन|kitn|level|क्या\\s*है|kya\\s*hai)").containsMatchIn(clean)) {
            when {
                VOLUME_MAX_REGEX.containsMatchIn(clean) -> return StatQueryType.VOLUME_MAX
                VOLUME_UP_REGEX.containsMatchIn(clean) -> return StatQueryType.VOLUME_UP
                VOLUME_DOWN_REGEX.containsMatchIn(clean) -> return StatQueryType.VOLUME_DOWN
            }
        }

        // Wi-Fi / Mobile Data / Hotspot -> direct Settings.Panel.ACTION_INTERNET_CONNECTIVITY
        if (CONNECTIVITY_TARGET_REGEX.containsMatchIn(clean) &&
            CONNECTIVITY_ACTION_REGEX.containsMatchIn(clean) &&
            !Regex("(स्टेटस|status|कैसा\\s*है|है\\s*क्या|hai\\s*kya|चल\\s*रहा)").containsMatchIn(clean)
        ) {
            return StatQueryType.CONNECTIVITY_PANEL
        }

        return null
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
                StatQueryType.DEVICE_INFO -> DeviceStatReply(type, readDeviceInfoHindi(context, safeTitle))
                StatQueryType.TORCH_ON -> DeviceStatReply(type, setTorchHindi(context, safeTitle, requestedState = true))
                StatQueryType.TORCH_OFF -> DeviceStatReply(type, setTorchHindi(context, safeTitle, requestedState = false))
                StatQueryType.TORCH_TOGGLE -> DeviceStatReply(type, setTorchHindi(context, safeTitle, requestedState = null))
                StatQueryType.VOLUME_UP -> DeviceStatReply(type, adjustVolumeHindi(context, safeTitle, VolumeAction.UP))
                StatQueryType.VOLUME_DOWN -> DeviceStatReply(type, adjustVolumeHindi(context, safeTitle, VolumeAction.DOWN))
                StatQueryType.VOLUME_MAX -> DeviceStatReply(type, adjustVolumeHindi(context, safeTitle, VolumeAction.MAX))
                StatQueryType.VOLUME_SILENT -> DeviceStatReply(type, adjustVolumeHindi(context, safeTitle, VolumeAction.SILENT))
                StatQueryType.VOLUME_PANEL -> DeviceStatReply(type, openVolumePanelHindi(context, safeTitle))
                StatQueryType.CONNECTIVITY_PANEL -> DeviceStatReply(type, openConnectivityPanelHindi(context, safeTitle))
                StatQueryType.CURRENT_TIME -> DeviceStatReply(type, readCurrentTimeHindi(safeTitle))
            }
        } catch (_: Throwable) {
            DeviceStatReply(
                type = type,
                replyHi = "$safeTitle, अभी डिवाइस की जानकारी या कंट्रोल पूरा नहीं हो सका।",
            )
        }
    }

    private fun readDeviceInfoHindi(context: Context, title: String): String {
        val deviceDisplay = resolveDeviceIdentity(context)
        val androidRelease = Build.VERSION.RELEASE?.trim().orEmpty().ifBlank { "?" }
        val chipset = resolveChipset()
        val ramPair = readRamGbPair(context)
        val storageTriple = readStorageGbTriple()

        val chipsetPhrase = if (chipset.isNotEmpty()) "$chipset प्रोसेसर, " else ""
        val specsPart = buildString {
            append("इसमें ")
            append(chipsetPhrase)
            if (ramPair != null) {
                val (totalRam, freeRam) = ramPair
                append("कुल $totalRam GB RAM ($freeRam GB खाली)")
            }
            if (storageTriple != null) {
                val (totalStorage, _, freeStorage) = storageTriple
                if (ramPair != null) append(" और ")
                val marketedStorage = snapToMarketingStorageTier(totalStorage.toDoubleOrNull() ?: 0.0)
                append("$marketedStorage GB स्टोरेज (लगभग $totalStorage GB यूज़ेबल, $freeStorage GB खाली)")
            }
            append(" है।")
        }

        val sentence1 = "आपका फोन $deviceDisplay (Android $androidRelease, API ${Build.VERSION.SDK_INT}) है।"
        return if (ramPair != null || storageTriple != null || chipset.isNotEmpty()) {
            "$sentence1 $specsPart"
        } else {
            "$sentence1"
        }.ifBlank { "$title, डिवाइस की जानकारी उपलब्ध नहीं है।" }
    }

    private fun resolveDeviceIdentity(context: Context): String {
        val settingsDeviceName = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
                Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            } else {
                @Suppress("DEPRECATION")
                Settings.Global.getString(context.contentResolver, "device_name")
            }?.trim().orEmpty()
        }.getOrDefault("")

        val rawBrand = Build.BRAND?.trim().orEmpty()
            .ifBlank { Build.MANUFACTURER?.trim().orEmpty() }
        val brandDisplay = formatBrandDisplay(rawBrand)
        val model = Build.MODEL?.trim().orEmpty()

        val brandAndModel = when {
            brandDisplay.isBlank() && model.isBlank() -> "Android डिवाइस"
            brandDisplay.isBlank() -> model
            model.isBlank() -> brandDisplay
            model.startsWith(brandDisplay, ignoreCase = true) -> model
            else -> "$brandDisplay $model"
        }

        if (settingsDeviceName.isBlank() ||
            settingsDeviceName.equals("Android", ignoreCase = true) ||
            settingsDeviceName.equals("unknown", ignoreCase = true)
        ) {
            return brandAndModel
        }

        if (brandDisplay.isNotBlank() &&
            !settingsDeviceName.contains(brandDisplay, ignoreCase = true) &&
            !settingsDeviceName.contains("'") &&
            model.isNotBlank() &&
            settingsDeviceName.equals(model, ignoreCase = true)
        ) {
            return "$brandDisplay $settingsDeviceName"
        }

        return if (settingsDeviceName.equals(brandAndModel, ignoreCase = true) ||
            settingsDeviceName.contains(brandAndModel, ignoreCase = true) ||
            (model.isNotBlank() && settingsDeviceName.contains(model, ignoreCase = true))
        ) {
            settingsDeviceName
        } else {
            "$settingsDeviceName ($brandAndModel)"
        }
    }

    private fun formatBrandDisplay(rawBrand: String): String {
        val cleaned = rawBrand.trim()
        if (cleaned.isEmpty()) return ""
        val upper = cleaned.uppercase(Locale.ROOT)
        if (upper in setOf("OPPO", "IQOO", "ASUS", "LG", "HTC", "TCL", "ZTE")) {
            return upper
        }
        return cleaned.lowercase(Locale.ROOT).replaceFirstChar {
            it.titlecase(Locale.ROOT)
        }
    }

    private fun resolveChipset(): String {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL?.trim().orEmpty()
        } else {
            ""
        }
        if (soc.isNotBlank() && !soc.equals("unknown", ignoreCase = true)) {
            return soc
        }
        val hw = Build.HARDWARE?.trim().orEmpty()
        return if (hw.isNotBlank() && !hw.equals("unknown", ignoreCase = true)) {
            hw
        } else {
            ""
        }
    }

    private fun setTorchHindi(
        context: Context,
        title: String,
        requestedState: Boolean?,
    ): String {
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return "$title, टॉर्च कंट्रोल इस फ़ोन पर उपलब्ध नहीं है।"
        ensureTorchCallbackRegistered(camManager)
        return try {
            val cameraId = camManager.cameraIdList.firstOrNull { id ->
                val chars = camManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: camManager.cameraIdList.firstOrNull { id ->
                camManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }

            if (cameraId == null) {
                return "$title, इस फ़ोन में फ्लैशलाइट नहीं मिली।"
            }

            val currentOn = torchStateMap[cameraId] ?: lastKnownTorchOn
            val targetOn = requestedState ?: !currentOn
            camManager.setTorchMode(cameraId, targetOn)
            torchStateMap[cameraId] = targetOn
            lastKnownTorchOn = targetOn
            if (targetOn) {
                "फ्लैशलाइट चालू कर दी है।"
            } else {
                "फ्लैशलाइट बंद कर दी है।"
            }
        } catch (_: Throwable) {
            "$title, अभी फ्लैशलाइट बदली नहीं जा सकी।"
        }
    }

    private fun ensureTorchCallbackRegistered(camManager: CameraManager) {
        if (!torchCallbackRegistered.compareAndSet(false, true)) return
        try {
            camManager.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        torchStateMap[cameraId] = enabled
                        lastKnownTorchOn = enabled
                    }

                    override fun onTorchModeUnavailable(cameraId: String) {
                        torchStateMap[cameraId] = false
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (_: Throwable) {
            torchCallbackRegistered.set(false)
        }
    }

    private fun adjustVolumeHindi(
        context: Context,
        title: String,
        action: VolumeAction,
    ): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "$title, वॉल्यूम कंट्रोल उपलब्ध नहीं है।"
        return try {
            val stream = AudioManager.STREAM_MUSIC
            when (action) {
                VolumeAction.UP -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    val cur = am.getStreamVolume(stream)
                    val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
                    val pct = (cur * 100) / max
                    "वॉल्यूम बढ़ाकर $pct% कर दिया।"
                }
                VolumeAction.DOWN -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    val cur = am.getStreamVolume(stream)
                    val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
                    val pct = (cur * 100) / max
                    "वॉल्यूम कम करके $pct% कर दिया।"
                }
                VolumeAction.MAX -> {
                    val maxVol = am.getStreamMaxVolume(stream)
                    am.setStreamVolume(stream, maxVol, AudioManager.FLAG_SHOW_UI)
                    "वॉल्यूम फुल कर दिया।"
                }
                VolumeAction.SILENT -> setSilentModeHindi(context, am, title)
            }
        } catch (_: SecurityException) {
            openVolumePanelHindi(context, title)
        } catch (_: Throwable) {
            "$title, वॉल्यूम बदला नहीं जा सका।"
        }
    }

    private fun setSilentModeHindi(
        context: Context,
        am: AudioManager,
        title: String,
    ): String {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val hasDndPolicy = nm?.isNotificationPolicyAccessGranted == true
        if (hasDndPolicy) {
            am.ringerMode = AudioManager.RINGER_MODE_SILENT
            return "फ़ोन साइलेंट मोड में कर दिया।"
        }
        val switchedToVibrate = runCatching {
            am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
            am.ringerMode == AudioManager.RINGER_MODE_VIBRATE
        }.getOrDefault(false)
        if (switchedToVibrate) {
            return "रिंगर वाइब्रेट पर कर दिया (साइलेंट के लिए DND अनुमति जरूरी होती है)।"
        }
        return openVolumePanelHindi(context, title)
    }

    private fun openVolumePanelHindi(context: Context, title: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val panelIntent = Intent(Settings.Panel.ACTION_VOLUME).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, panelIntent)) {
                return "वॉल्यूम पैनल खोल दिया है।"
            }
        }
        val soundIntent = Intent(Settings.ACTION_SOUND_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, soundIntent)) {
            "साउंड सेटिंग्स खोल दी।"
        } else {
            "$title, वॉल्यूम पैनल नहीं खुल सका।"
        }
    }

    private fun openConnectivityPanelHindi(context: Context, title: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val panelIntent = Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, panelIntent)) {
                return "इंटरनेट और Wi-Fi/डेटा पैनल खोल दिया है।"
            }
        }
        val wirelessFallback = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, wirelessFallback)) {
            return "नेटवर्क कनेक्टिविटी सेटिंग्स खोल दी।"
        }
        val wifiFallback = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, wifiFallback)) {
            "Wi-Fi सेटिंग्स खोल दी।"
        } else {
            "$title, कनेक्टिविटी पैनल नहीं खुल सका।"
        }
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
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

    private fun readCurrentTimeHindi(title: String): String {
        val tz = java.util.TimeZone.getDefault()
        val cal = Calendar.getInstance(tz)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val partOfDay = when (hour) {
            in 4..11 -> "सुबह"
            in 12..15 -> "दोपहर"
            in 16..19 -> "शाम"
            else -> "रात"
        }
        val sdf = java.text.SimpleDateFormat("hh:mm a", Locale.US).apply {
            timeZone = tz
        }
        val formattedTime = sdf.format(cal.time)
        return "$title, अभी $partOfDay के $formattedTime बज रहे हैं।"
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
        val triple = readStorageGbTriple()
            ?: return "$title, स्टोरेज जानकारी उपलब्ध नहीं है।"
        val (totalGb, usedGb, freeGb) = triple
        val marketedTier = snapToMarketingStorageTier(totalGb.toDoubleOrNull() ?: 0.0)
        return "फ़ोन का स्टोरेज $marketedTier GB (लगभग $totalGb GB यूज़ेबल, $freeGb GB खाली, $usedGb GB उपयोग में) है।"
    }

    private fun snapToMarketingStorageTier(usableGiB: Double): String {
        val tiers = listOf(16, 32, 64, 128, 256, 512, 1024)
        for (tier in tiers) {
            if (usableGiB in (tier * 0.68)..(tier * 1.05)) {
                return tier.toString()
            }
        }
        return formatGbClean(usableGiB)
    }

    private fun readRamHindi(context: Context, title: String): String {
        val pair = readRamGbPair(context)
            ?: return "$title, RAM जानकारी उपलब्ध नहीं है।"
        val (totalGb, freeGb) = pair
        val deviceDisplay = resolveDeviceIdentity(context)
        return "आपके $deviceDisplay में कुल $totalGb GB RAM है, जिसमें से अभी $freeGb GB खाली है।"
    }

    private fun readRamGbPair(context: Context): Pair<String, String>? {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalGiB = memInfo.totalMem / BYTES_PER_GIB
        val freeGiB = memInfo.availMem / BYTES_PER_GIB
        val totalRounded = snapToMarketingRamTierIfClose(totalGiB)
        val freeFormatted = formatGbClean(freeGiB)
        return totalRounded to freeFormatted
    }

    private fun snapToMarketingRamTierIfClose(rawGiB: Double): String {
        val standardTiers = listOf(1, 2, 3, 4, 6, 8, 12, 16, 24, 32)
        for (tier in standardTiers) {
            if (rawGiB in (tier * 0.82)..(tier * 1.05)) {
                return tier.toString()
            }
        }
        return formatGbClean(rawGiB)
    }

    private fun readStorageGbTriple(): Triple<String, String, String>? {
        val stat = StatFs(Environment.getDataDirectory().path)
        val blockSize = stat.blockSizeLong
        val totalBytes = stat.blockCountLong * blockSize
        val freeBytes = stat.availableBlocksLong * blockSize
        if (totalBytes <= 0L) return null
        val usedBytes = (totalBytes - freeBytes).coerceAtLeast(0L)
        val totalGiB = totalBytes / BYTES_PER_GIB
        val usedGiB = usedBytes / BYTES_PER_GIB
        val freeGiB = freeBytes / BYTES_PER_GIB
        return Triple(
            formatGbClean(totalGiB),
            formatGbClean(usedGiB),
            formatGbClean(freeGiB),
        )
    }

    private fun formatGbClean(gb: Double): String {
        val rounded = (gb * 10.0).roundToInt() / 10.0
        return if (abs(rounded - rounded.roundToInt()) < 0.05) {
            rounded.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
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

    private const val BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0
}
