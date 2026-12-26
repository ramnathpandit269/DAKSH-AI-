package com.daksh.assistant.actions

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.vision.CameraVisionHelper

object IntentActionRouter {

    private val APP_PACKAGE_MAP: Map<String, AppEntry> = mapOf(
        "meesho" to AppEntry(displayName = "Meesho", packageName = "com.meesho.supply"),
        "zomato" to AppEntry(displayName = "Zomato", packageName = "com.application.zomato"),
        "swiggy" to AppEntry(displayName = "Swiggy", packageName = "in.swiggy.android"),
        "whatsapp" to AppEntry(displayName = "WhatsApp", packageName = "com.whatsapp"),
        "youtube" to AppEntry(displayName = "YouTube", packageName = "com.google.android.youtube"),
        "chrome" to AppEntry(displayName = "Chrome", packageName = "com.android.chrome"),
    )

    private val CAMERA_PACKAGES = listOf(
        "com.google.android.GoogleCamera",
        "com.android.camera",
        "com.android.camera2",
        "com.sec.android.app.camera",
        "com.oneplus.camera",
        "com.oplus.camera",
    )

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
            GeminiBrainClient.ACTION_CALL -> handleCall(context, target, action.replyHi)
            GeminiBrainClient.ACTION_MAPS -> handleMaps(context, target, action.replyHi)
            GeminiBrainClient.ACTION_CHROME -> handleChrome(context, target, action.replyHi)
            GeminiBrainClient.ACTION_APP_TASK -> handleAppLaunch(context, target, action.replyHi)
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

        // Fallback to ACTION_DIAL if CALL_PHONE denied or unavailable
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

    private fun handleAppLaunch(context: Context, rawTarget: String, defaultReply: String): String {
        if (rawTarget.isBlank()) {
            return "बॉस, कौन सा ऐप खोलना है, साफ़ नहीं मिला।"
        }

        val lower = rawTarget.lowercase()
        val pm = context.packageManager

        if (lower.contains("camera") || lower.contains("कैमरा")) {
            return launchCamera(context, pm, defaultReply)
        }

        val matched = APP_PACKAGE_MAP.entries.firstOrNull { (key, _) ->
            lower.contains(key)
        }?.value

        if (matched == null) {
            return "बॉस, \"$rawTarget\" ऐप अभी लॉन्च लिस्ट में नहीं है।"
        }

        val launchIntent = pm.getLaunchIntentForPackage(matched.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIntent != null && tryStartActivity(context, launchIntent)) {
            return defaultReply.ifBlank { "जी बॉस, ${matched.displayName} खोल रहा हूँ।" }
        }

        // Fall back to Play Store if app is not installed
        return openPlayStoreFallback(context, matched.displayName, matched.packageName)
    }

    private fun launchCamera(
        context: Context,
        pm: PackageManager,
        defaultReply: String,
    ): String {
        for (pkg in CAMERA_PACKAGES) {
            val intent = pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent != null && tryStartActivity(context, intent)) {
                return defaultReply.ifBlank { "जी बॉस, कैमरा खोल रहा हूँ।" }
            }
        }
        val cameraIntent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, cameraIntent)) {
            defaultReply.ifBlank { "जी बॉस, कैमरा खोल रहा हूँ।" }
        } else {
            "सर, इस डिवाइस पर कैमरा ऐप नहीं मिला।"
        }
    }

    private fun openPlayStoreFallback(
        context: Context,
        displayName: String,
        packageName: String,
    ): String {
        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://details?id=$packageName"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, marketIntent)) {
            return "बॉस, $displayName इंस्टॉल नहीं है; Play Store खोल रहा हूँ।"
        }

        val webStoreIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$packageName"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, webStoreIntent)) {
            "बॉस, $displayName इंस्टॉल नहीं है; Play Store पेज खोल रहा हूँ।"
        } else {
            "बॉस, $displayName इस फोन में इंस्टॉल नहीं है।"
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

    private data class AppEntry(
        val displayName: String,
        val packageName: String,
    )
}
