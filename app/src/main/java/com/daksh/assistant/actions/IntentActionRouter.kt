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
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.vision.CameraVisionHelper

object IntentActionRouter {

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
            -> true
            else -> false
        }
    }

    fun execute(
        context: Context,
        action: DakshAction,
        userPrompt: String = "",
    ): String {
        if (action.needsConfirm) {
            return action.replyHi
        }

        val target = action.target.trim()
        return when (action.action.trim().uppercase()) {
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
    }

    private fun handleDynamicAppLaunch(context: Context, rawTarget: String): String {
        val cleaned = LocalCommandParser.stripStopWords(rawTarget).ifBlank { rawTarget.trim() }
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
            "खोल दिया बॉस: ${resolved.label}"
        } else {
            "बॉस, $cleaned खुल नहीं सका।"
        }
    }

    private fun findInstalledApp(pm: PackageManager, rawQuery: String): ResolvedApp? {
        val targetNorm = LocalCommandParser.normalizeName(rawQuery)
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

    private fun handleYouTubeSearch(context: Context, query: String, defaultReply: String): String {
        val cleaned = query.trim()
        val ytSearchIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", cleaned)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (cleaned.isNotEmpty() && tryStartActivity(context, ytSearchIntent)) {
            return defaultReply.ifBlank { "जी बॉस, YouTube पर $cleaned ढूंढ रहा हूँ।" }
        }
        val webUri = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(cleaned)}")
        val webIntent = Intent(Intent.ACTION_VIEW, webUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, webIntent)) {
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

    private fun lookupContactPhoneNumber(context: Context, contactName: String): String? {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%$contactName%")
        val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"

        return try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                var exactMatch: String? = null
                var firstMatch: String? = null

                while (cursor.moveToNext()) {
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                    val number = if (numCol >= 0) cursor.getString(numCol).orEmpty().trim() else ""
                    if (number.isBlank()) continue
                    if (firstMatch == null) firstMatch = number
                    if (displayName.equals(contactName, ignoreCase = true)) {
                        exactMatch = number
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
}
