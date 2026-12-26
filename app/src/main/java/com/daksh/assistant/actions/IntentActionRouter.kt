package com.daksh.assistant.actions

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.vision.CameraVisionHelper

object IntentActionRouter {

    private val mainHandler = Handler(Looper.getMainLooper())
    private const val WHATSAPP_PACKAGE = "com.whatsapp"
    private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private const val WHATSAPP_SEND_INITIAL_DELAY_MS = 1500L
    private const val WHATSAPP_SEND_RETRY_DELAY_MS = 650L
    private const val WHATSAPP_SEND_MAX_ATTEMPTS = 3

    data class ExecutionResult(
        val reply: String,
        val awaitingAsyncReply: Boolean = false,
    )

    fun isExternalLaunchAction(actionName: String): Boolean {
        return when (actionName.trim().uppercase()) {
            GeminiBrainClient.ACTION_CALL,
            GeminiBrainClient.ACTION_MAPS,
            GeminiBrainClient.ACTION_CHROME,
            GeminiBrainClient.ACTION_CAMERA_VISION,
            GeminiBrainClient.ACTION_APP_TASK,
            LocalCommandParser.ACTION_OPEN_APP,
            LocalCommandParser.ACTION_OPEN_SETTINGS,
            LocalCommandParser.ACTION_SET_ALARM,
            LocalCommandParser.ACTION_SET_TIMER,
            LocalCommandParser.ACTION_YOUTUBE_SEARCH,
            LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
            -> true
            else -> false
        }
    }

    fun execute(
        context: Context,
        action: DakshAction,
        userPrompt: String = "",
    ): String = executeWithCallback(
        context = context,
        action = action,
        userPrompt = userPrompt,
        onAsyncReply = null,
    ).reply

    fun executeWithCallback(
        context: Context,
        action: DakshAction,
        userPrompt: String = "",
        onAsyncReply: ((String) -> Unit)? = null,
    ): ExecutionResult {
        if (action.needsConfirm) {
            return ExecutionResult(action.replyHi)
        }

        val target = action.target.trim()
        val reply = when (action.action.trim().uppercase()) {
            LocalCommandParser.ACTION_WHATSAPP_MESSAGE -> return handleWhatsAppMessage(
                context = context,
                rawTarget = target,
                onAsyncReply = onAsyncReply,
            )
            LocalCommandParser.ACTION_OPEN_APP -> handleDynamicAppLaunch(context, target)
            LocalCommandParser.ACTION_TORCH_ON -> setTorchEnabled(context, enabled = true)
            LocalCommandParser.ACTION_TORCH_OFF -> setTorchEnabled(context, enabled = false)
            LocalCommandParser.ACTION_VOLUME_UP -> adjustVolume(context, VolumeCommand.UP)
            LocalCommandParser.ACTION_VOLUME_DOWN -> adjustVolume(context, VolumeCommand.DOWN)
            LocalCommandParser.ACTION_VOLUME_MAX -> adjustVolume(context, VolumeCommand.MAX)
            LocalCommandParser.ACTION_VOLUME_MUTE -> adjustVolume(context, VolumeCommand.MUTE)
            LocalCommandParser.ACTION_OPEN_SETTINGS -> openSettingsPanel(context, target)
            LocalCommandParser.ACTION_GLOBAL_ACTION -> performAccessibilityGlobal(target)
            LocalCommandParser.ACTION_SET_ALARM -> handleSetAlarm(context, target)
            LocalCommandParser.ACTION_SET_TIMER -> handleSetTimer(context, target)
            LocalCommandParser.ACTION_YOUTUBE_SEARCH -> handleYouTubeSearch(context, target, action.replyHi)

            GeminiBrainClient.ACTION_CALL -> handleCall(context, target, action.replyHi)
            GeminiBrainClient.ACTION_MAPS -> handleMaps(context, target, action.replyHi)
            GeminiBrainClient.ACTION_CHROME -> handleChrome(context, target, action.replyHi)
            GeminiBrainClient.ACTION_APP_TASK -> handleDynamicAppLaunch(context, target)
            GeminiBrainClient.ACTION_CAMERA_VISION -> handleCameraVision(
                context = context,
                target = target,
                userPrompt = userPrompt,
                defaultReply = action.replyHi,
            )
            GeminiBrainClient.ACTION_REPLY_ONLY,
            GeminiBrainClient.ACTION_ASK_CONFIRM,
            -> action.replyHi

            else -> action.replyHi
        }
        return ExecutionResult(reply)
    }

    private fun handleDynamicAppLaunch(context: Context, rawTarget: String): String {
        val normalizedTarget = LocalCommandParser.normalizeHindiSttTypos(rawTarget)
        val cleaned = LocalCommandParser.stripStopWords(normalizedTarget).ifBlank { normalizedTarget.trim() }
        if (cleaned.isBlank()) {
            return "बॉस, कौन सा ऐप खोलना है, साफ़ नहीं मिला।"
        }

        val pm = context.packageManager
        val resolved = findInstalledApp(pm, cleaned)
            ?: return "बॉस, $cleaned आपके फ़ोन में इंस्टॉल नहीं है। Play Store पर देखूँ?"

        val launchIntent = pm.getLaunchIntentForPackage(resolved.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent != null && tryStartActivity(context, launchIntent)) {
            "जी बॉस, ${resolved.label} खोल दिया।"
        } else {
            "बॉस, $cleaned खुल नहीं सका।"
        }
    }

    private fun findInstalledApp(pm: PackageManager, rawQuery: String): ResolvedApp? {
        val normalizedQuery = LocalCommandParser.normalizeHindiSttTypos(rawQuery)
        val targetNorm = LocalCommandParser.normalizeName(normalizedQuery)
        if (targetNorm.isEmpty()) return null

        val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = try {
            pm.queryIntentActivities(queryIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }

        val installedApps = activities.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = try {
                info.loadLabel(pm).toString().trim()
            } catch (_: Exception) {
                ""
            }
            if (label.isEmpty()) return@mapNotNull null
            val labelNorm = LocalCommandParser.normalizeName(label)
            val pkgTailNorm = LocalCommandParser.normalizeName(pkg.substringAfterLast('.'))
            ResolvedApp(
                label = label,
                packageName = pkg,
                labelNorm = labelNorm,
                pkgTailNorm = pkgTailNorm,
            )
        }

        // 1. Exact match on normalized app label or package tail
        installedApps.firstOrNull {
            it.labelNorm == targetNorm || it.pkgTailNorm == targetNorm
        }?.let { return it }

        // 2. Contains match
        installedApps.firstOrNull {
            (it.labelNorm.isNotEmpty() && (it.labelNorm.contains(targetNorm) || targetNorm.contains(it.labelNorm))) ||
                (it.pkgTailNorm.length >= 3 && it.pkgTailNorm.contains(targetNorm))
        }?.let { return it }

        // 3. Fuzzy prefix match (min 3 characters)
        if (targetNorm.length >= 3) {
            val prefix3 = targetNorm.take(3)
            installedApps.firstOrNull {
                it.labelNorm.startsWith(prefix3) || it.pkgTailNorm.startsWith(prefix3)
            }?.let { return it }
        }

        // 4. Offline edit-distance fuzzy match for slight STT typos
        if (targetNorm.length >= 4) {
            val maxDist = if (targetNorm.length >= 7) 2 else 1
            installedApps
                .mapNotNull { app ->
                    val labelDist = if (app.labelNorm.length >= 3) {
                        LocalCommandParser.levenshteinDistance(targetNorm, app.labelNorm)
                    } else {
                        Int.MAX_VALUE
                    }
                    val pkgDist = if (app.pkgTailNorm.length >= 3) {
                        LocalCommandParser.levenshteinDistance(targetNorm, app.pkgTailNorm)
                    } else {
                        Int.MAX_VALUE
                    }
                    val best = minOf(labelDist, pkgDist)
                    if (best <= maxDist) app to best else null
                }
                .minByOrNull { it.second }
                ?.first
                ?.let { return it }
        }

        return null
    }

    private fun setTorchEnabled(context: Context, enabled: Boolean): String {
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return "सर, टॉर्च कंट्रोल उपलब्ध नहीं है।"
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
                "सर, इस फ़ोन में फ्लैशलाइट नहीं मिली।"
            } else {
                camManager.setTorchMode(cameraId, enabled)
                if (enabled) "जी बॉस, टॉर्च चालू कर दी।" else "जी बॉस, टॉर्च बंद कर दी।"
            }
        } catch (_: Exception) {
            "सर, अभी टॉर्च बदली नहीं जा सकी।"
        }
    }

    private fun adjustVolume(context: Context, command: VolumeCommand): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "सर, वॉल्यूम कंट्रोल उपलब्ध नहीं है।"
        return try {
            val stream = AudioManager.STREAM_MUSIC
            when (command) {
                VolumeCommand.UP -> {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "जी बॉस, आवाज़ बढ़ा दी।"
                }
                VolumeCommand.DOWN -> {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "जी बॉस, आवाज़ कम कर दी।"
                }
                VolumeCommand.MAX -> {
                    val maxVol = audio.getStreamMaxVolume(stream)
                    audio.setStreamVolume(stream, maxVol, AudioManager.FLAG_SHOW_UI)
                    "जी बॉस, आवाज़ फुल कर दी।"
                }
                VolumeCommand.MUTE -> {
                    audio.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                    "जी बॉस, आवाज़ म्यूट कर दी।"
                }
            }
        } catch (_: SecurityException) {
            "सर, वॉल्यूम बदलने के लिए Do Not Disturb अनुमति चाहिए।"
        } catch (_: Exception) {
            "सर, वॉल्यूम बदला नहीं जा सका।"
        }
    }

    private fun openSettingsPanel(context: Context, key: String): String {
        val intent: Intent = when (key.uppercase()) {
            "WIFI" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_WIFI)
            } else {
                Intent(Settings.ACTION_WIFI_SETTINGS)
            }
            "BLUETOOTH" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "HOTSPOT" -> Intent().apply {
                component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
            }
            "DATA" -> Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
            "BATTERY" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
            "DISPLAY" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "ACCESSIBILITY" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "APPS" -> Intent(Settings.ACTION_APPLICATION_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        if (tryStartActivity(context, intent)) {
            return "जी बॉस, सेटिंग्स खोल दी।"
        }
        val fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (key.uppercase() == "HOTSPOT" && tryStartActivity(context, fallback)) {
            return "जी बॉस, नेटवर्क सेटिंग्स खोल दी।"
        }
        val mainSettings = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, mainSettings)) {
            "जी बॉस, मुख्य सेटिंग्स खोल दी।"
        } else {
            "सर, सेटिंग्स खुल नहीं सकीं।"
        }
    }

    private fun performAccessibilityGlobal(globalKey: String): String {
        val service = DakshAccessibilityService.instance
            ?: return "बॉस, इसके लिए पहले Settings में Accessibility Service चालू करें।"
        val ok = service.performGlobal(globalKey)
        return if (ok) {
            when (globalKey.uppercase()) {
                "BACK" -> "जी बॉस, पीछे कर दिया।"
                "HOME" -> "जी बॉस, होम स्क्रीन खोल दी।"
                "RECENTS" -> "जी बॉस, रीसेंट ऐप्स दिखा रहा हूँ।"
                "NOTIFICATIONS" -> "जी बॉस, नोटिफिकेशन खोल दिए।"
                "QUICK_SETTINGS" -> "जी बॉस, क्विक सेटिंग्स खोल दी।"
                "TAKE_SCREENSHOT", "SCREENSHOT" -> "जी बॉस, स्क्रीनशॉट ले लिया।"
                else -> "जी बॉस, कर दिया।"
            }
        } else {
            "सर, यह स्क्रीन एक्शन अभी उपलब्ध नहीं है।"
        }
    }

    private fun handleSetAlarm(context: Context, target: String): String {
        val parts = target.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: return "सर, अलार्म का समय साफ़ नहीं मिला।"
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, intent)) {
            val timeStr = String.format("%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
            "जी बॉस, $timeStr का अलार्म खोल दिया।"
        } else {
            "सर, इस फ़ोन पर अलार्म ऐप नहीं मिला।"
        }
    }

    private fun handleSetTimer(context: Context, target: String): String {
        val seconds = target.toIntOrNull() ?: return "सर, टाइमर का समय साफ़ नहीं मिला।"
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceIn(1, 86400))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, intent)) {
            if (seconds >= 60) {
                "जी बॉस, ${seconds / 60} मिनट का टाइमर खोल दिया।"
            } else {
                "जी बॉस, $seconds सेकंड का टाइमर खोल दिया।"
            }
        } else {
            "सर, इस फ़ोन पर टाइमर ऐप नहीं मिला।"
        }
    }

    private fun handleWhatsAppMessage(
        context: Context,
        rawTarget: String,
        onAsyncReply: ((String) -> Unit)?,
    ): ExecutionResult {
        val parts = rawTarget.split(LocalCommandParser.WHATSAPP_TARGET_SEPARATOR, limit = 2)
        val recipientRaw = parts.getOrNull(0)?.trim().orEmpty()
        val message = parts.getOrNull(1)?.trim().orEmpty()

        if (recipientRaw.isEmpty() || message.isEmpty()) {
            return ExecutionResult("बॉस, नाम/नंबर और मैसेज दोनों साफ़ नहीं मिले। कृपया फिर से बोलें।")
        }

        val cleanedInputNumber = recipientRaw.replace(Regex("[\\s\\-()]"), "")
        val isDigits = cleanedInputNumber.matches(Regex("^\\+?\\d{7,15}$"))

        val (rawPhone, displayName) = if (isDigits) {
            cleanedInputNumber to recipientRaw
        } else {
            val hasContactsPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasContactsPerm) {
                return ExecutionResult("बॉस, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें।")
            }
            val match = lookupContactMatch(context, recipientRaw)
                ?: return ExecutionResult("बॉस, इस नाम से कोई कॉन्टैक्ट नहीं मिला। कृपया सही नाम या नंबर बता दीजिए।")
            match.number to match.displayName
        }

        val normalizedDigits = normalizeIndianWhatsAppDigits(rawPhone)
        if (normalizedDigits.length < 7) {
            return ExecutionResult("बॉस, इस नाम से कोई कॉन्टैक्ट नहीं मिला। कृपया सही नाम या नंबर बता दीजिए।")
        }

        val waUri = Uri.parse(
            "https://api.whatsapp.com/send?phone=$normalizedDigits&text=${Uri.encode(message)}",
        )
        val waIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
            setPackage(WHATSAPP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        if (!tryStartActivity(context, waIntent)) {
            return ExecutionResult("बॉस, आपके फ़ोन में WhatsApp इंस्टॉल नहीं है।")
        }

        if (DakshAccessibilityService.instance == null) {
            return ExecutionResult("बॉस, व्हाट्सएप खोल दिया है। ऑटो-सेंड के लिए Settings में Accessibility Service चालू करें।")
        }

        if (onAsyncReply != null) {
            scheduleWhatsAppAutoSend(
                displayName = displayName,
                attempt = 1,
                delayMs = WHATSAPP_SEND_INITIAL_DELAY_MS,
                onAsyncReply = onAsyncReply,
            )
            return ExecutionResult(
                reply = "जी बॉस, $displayName को व्हाट्सएप मैसेज भेज रहा हूँ...",
                awaitingAsyncReply = true,
            )
        }

        scheduleWhatsAppAutoSend(
            displayName = displayName,
            attempt = 1,
            delayMs = WHATSAPP_SEND_INITIAL_DELAY_MS,
            onAsyncReply = {},
        )
        return ExecutionResult("बॉस, $displayName को व्हाट्सएप मैसेज भेज दिया।")
    }

    private fun scheduleWhatsAppAutoSend(
        displayName: String,
        attempt: Int,
        delayMs: Long,
        onAsyncReply: (String) -> Unit,
    ) {
        mainHandler.postDelayed(
            {
                val service = DakshAccessibilityService.instance
                if (service == null) {
                    onAsyncReply("बॉस, व्हाट्सएप खोल दिया है। ऑटो-सेंड के लिए Accessibility Service चालू करें।")
                    return@postDelayed
                }
                val clicked = service.clickWhatsAppSendButton()
                when {
                    clicked -> onAsyncReply("बॉस, $displayName को व्हाट्सएप मैसेज भेज दिया।")
                    attempt < WHATSAPP_SEND_MAX_ATTEMPTS -> scheduleWhatsAppAutoSend(
                        displayName = displayName,
                        attempt = attempt + 1,
                        delayMs = WHATSAPP_SEND_RETRY_DELAY_MS,
                        onAsyncReply = onAsyncReply,
                    )
                    else -> onAsyncReply("बॉस, व्हाट्सएप खुल गया लेकिन Send बटन नहीं मिला। कृपया Send दबा दीजिए।")
                }
            },
            delayMs,
        )
    }

    private fun normalizeIndianWhatsAppDigits(rawPhone: String): String {
        val digitsOnly = rawPhone.filter { it.isDigit() }
        return when {
            digitsOnly.length == 10 -> "91$digitsOnly"
            digitsOnly.length == 11 && digitsOnly.startsWith("0") -> "91${digitsOnly.drop(1)}"
            else -> digitsOnly
        }
    }

    private fun handleYouTubeSearch(context: Context, query: String, defaultReply: String): String {
        val cleanQuery = LocalCommandParser.cleanYouTubeQuery(query).ifBlank { query.trim() }
        val ytUri = if (cleanQuery.isNotEmpty()) {
            Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(cleanQuery)}")
        } else {
            Uri.parse("https://www.youtube.com/")
        }

        val ytAppIntent = Intent(Intent.ACTION_VIEW, ytUri).apply {
            setPackage(YOUTUBE_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, ytAppIntent)) {
            return defaultReply.ifBlank {
                if (cleanQuery.isNotEmpty()) "जी बॉस, YouTube पर $cleanQuery ढूंढ रहा हूँ।" else "जी बॉस, YouTube खोल रहा हूँ।"
            }
        }

        val browserFallback = Intent(Intent.ACTION_VIEW, ytUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, browserFallback)) {
            defaultReply.ifBlank { "जी बॉस, YouTube खोल रहा हूँ।" }
        } else {
            "सर, YouTube नहीं खुल सका।"
        }
    }

    private fun handleCameraVision(
        context: Context,
        target: String,
        userPrompt: String,
        defaultReply: String,
    ): String {
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPerm) {
            return "कैमरा विज़न के लिए पहले CAMERA अनुमति चालू करें बॉस।"
        }
        val lens = CameraVisionHelper.resolveLens(target = target, prompt = userPrompt)
        val promptToSend = userPrompt.trim().ifBlank { target }.ifBlank {
            "सामने क्या दिख रहा है? संक्षेप में हिंदी में बताओ।"
        }
        return try {
            CameraVisionHelper.launchCapture(context, lens = lens, prompt = promptToSend)
            defaultReply.ifBlank { "देख रहा हूँ बॉस..." }
        } catch (_: Exception) {
            "सर, कैमरा विज़न शुरू नहीं हो सका।"
        }
    }

    private fun handleCall(context: Context, rawTarget: String, defaultReply: String): String {
        if (rawTarget.isBlank()) {
            return "सर, कॉल करने के लिए नंबर या नाम नहीं मिला।"
        }

        val normalizedDigits = rawTarget.replace(Regex("[\\s\\-()]"), "")
        val isPhoneNumber = normalizedDigits.matches(Regex("^\\+?\\d{3,}$"))

        val phoneNumber = if (isPhoneNumber) {
            normalizedDigits
        } else {
            val hasContactsPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasContactsPerm) {
                return "बॉस, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें।"
            }
            lookupContactPhoneNumber(context, rawTarget)
                ?: return "बॉस, \"$rawTarget\" नाम का कोई नंबर कॉन्टैक्ट्स में नहीं मिला।"
        }

        val telUri = Uri.parse("tel:${Uri.encode(phoneNumber)}")
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED

        if (hasCallPerm) {
            val callIntent = Intent(Intent.ACTION_CALL, telUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, callIntent)) {
                return defaultReply.ifBlank { "जी बॉस, $rawTarget को कॉल लगा रहा हूँ।" }
            }
        }

        val dialIntent = Intent(Intent.ACTION_DIAL, telUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, dialIntent)) {
            if (hasCallPerm) {
                "सर, $rawTarget के लिए डायलर खोल दिया है।"
            } else {
                "बॉस, कॉल अनुमति नहीं थी इसलिए $rawTarget का नंबर डायलर में खोल दिया है।"
            }
        } else {
            "सर, इस डिवाइस पर कॉल ऐप उपलब्ध नहीं है।"
        }
    }

    private fun lookupContactPhoneNumber(context: Context, contactName: String): String? =
        lookupContactMatch(context, contactName)?.number

    private fun lookupContactMatch(context: Context, contactName: String): ContactMatch? {
        val targetTrim = contactName.trim()
        val targetNorm = LocalCommandParser.normalizeName(targetTrim)
        if (targetTrim.isEmpty()) return null

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"

        // First try fast SQL LIKE lookup
        val sqlResult = try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$targetTrim%"),
                sortOrder,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                var exactMatch: ContactMatch? = null
                var firstMatch: ContactMatch? = null
                while (cursor.moveToNext()) {
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty().trim() else ""
                    val number = if (numCol >= 0) cursor.getString(numCol).orEmpty().trim() else ""
                    if (number.isBlank()) continue
                    val match = ContactMatch(displayName.ifBlank { targetTrim }, number)
                    if (firstMatch == null) firstMatch = match
                    if (displayName.equals(targetTrim, ignoreCase = true)) {
                        exactMatch = match
                        break
                    }
                }
                exactMatch ?: firstMatch
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
        if (sqlResult != null || targetNorm.isEmpty()) return sqlResult

        // Fallback: transliterated match so spoken Hindi ("अमित") matches English contact ("Amit")
        return try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                var exactNorm: ContactMatch? = null
                var containsNorm: ContactMatch? = null
                while (cursor.moveToNext()) {
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty().trim() else ""
                    val number = if (numCol >= 0) cursor.getString(numCol).orEmpty().trim() else ""
                    if (displayName.isBlank() || number.isBlank()) continue
                    val norm = LocalCommandParser.normalizeName(displayName)
                    if (norm == targetNorm) {
                        exactNorm = ContactMatch(displayName, number)
                        break
                    }
                    if (containsNorm == null && norm.isNotEmpty() &&
                        (norm.contains(targetNorm) || targetNorm.contains(norm))
                    ) {
                        containsNorm = ContactMatch(displayName, number)
                    }
                }
                exactNorm ?: containsNorm
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun handleMaps(context: Context, target: String, defaultReply: String): String {
        val query = target.ifBlank { "" }
        val geoUri = Uri.parse("geo:0,0?q=" + Uri.encode(query))

        val mapsIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, mapsIntent)) {
            return defaultReply.ifBlank { "जी बॉस, Maps खोल रहा हूँ।" }
        }

        val genericGeoIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, genericGeoIntent)) {
            return defaultReply.ifBlank { "जी बॉस, Maps खोल रहा हूँ।" }
        }

        val webMapsUri = Uri.parse("https://www.google.com/maps/search/?api=1&query=${Uri.encode(query)}")
        val webIntent = Intent(Intent.ACTION_VIEW, webMapsUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, webIntent)) {
            defaultReply.ifBlank { "जी बॉस, ब्राउज़र में Maps खोल रहा हूँ।" }
        } else {
            "सर, Maps खोलने के लिए कोई ऐप नहीं मिला।"
        }
    }

    private fun handleChrome(context: Context, target: String, defaultReply: String): String {
        if (target.isBlank()) {
            return "सर, खोलने के लिए URL या सर्च शब्द नहीं मिला।"
        }

        val isUrl = target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true)

        // NEVER route song/video/youtube commands to Chrome
        val lower = target.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)
        if (!isUrl && LocalCommandParser.isYouTubeOrMediaCommand(lower, latin)) {
            return handleYouTubeSearch(context, target, defaultReply)
        }
        if (isUrl && (lower.contains("youtube.com") || lower.contains("youtu.be"))) {
            val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                setPackage(YOUTUBE_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, ytIntent)) {
                return defaultReply.ifBlank { "जी बॉस, YouTube खोल रहा हूँ।" }
            }
        }

        val uri = if (isUrl) {
            Uri.parse(target)
        } else {
            Uri.parse("https://www.google.com/search?q=" + Uri.encode(target))
        }

        val chromeIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, chromeIntent)) {
            return defaultReply.ifBlank { "जी बॉस, Chrome में खोल रहा हूँ।" }
        }

        val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, browserIntent)) {
            defaultReply.ifBlank { "जी बॉस, ब्राउज़र में खोल रहा हूँ।" }
        } else {
            "सर, वेब लिंक खोलने के लिए कोई ब्राउज़र नहीं मिला।"
        }
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean =
        try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }

    private enum class VolumeCommand {
        UP,
        DOWN,
        MAX,
        MUTE,
    }

    private data class ResolvedApp(
        val label: String,
        val packageName: String,
        val labelNorm: String,
        val pkgTailNorm: String,
    )

    private data class ContactMatch(
        val displayName: String,
        val number: String,
    )
}
