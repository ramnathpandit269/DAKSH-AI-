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
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.vision.CameraVisionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

object IntentActionRouter {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val helperScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val WHATSAPP_PACKAGE = "com.whatsapp"
    private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private const val WHATSAPP_SEND_INITIAL_DELAY_MS = 200L
    private const val WHATSAPP_SEND_RETRY_DELAY_MS = 200L
    private const val WHATSAPP_SEND_MAX_ATTEMPTS = 13 // ~2.6s max polling at 200ms
    private const val WHATSAPP_GESTURE_FALLBACK_AFTER_MS = 350L
    private const val YOUTUBE_PLAY_INITIAL_DELAY_MS = 650L
    private const val YOUTUBE_PLAY_RETRY_DELAY_MS = 300L
    private const val YOUTUBE_PLAY_MAX_ATTEMPTS = 6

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

    fun isFollowUpEligibleAction(actionName: String): Boolean {
        return when (actionName.trim().uppercase()) {
            LocalCommandParser.ACTION_OPEN_APP,
            LocalCommandParser.ACTION_YOUTUBE_SEARCH,
            LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
            LocalCommandParser.ACTION_WHATSAPP_TYPE_SEND,
            LocalCommandParser.ACTION_IN_APP_SCROLL,
            LocalCommandParser.ACTION_IN_APP_SEARCH,
            LocalCommandParser.ACTION_IN_APP_CLICK_FIRST,
            GeminiBrainClient.ACTION_MAPS,
            GeminiBrainClient.ACTION_CHROME,
            GeminiBrainClient.ACTION_APP_TASK,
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
        onFallbackToTaskLoop = null,
    ).reply

    fun executeWithCallback(
        context: Context,
        action: DakshAction,
        userPrompt: String = "",
        onAsyncReply: ((String) -> Unit)? = null,
        onFallbackToTaskLoop: ((String) -> Unit)? = null,
    ): ExecutionResult {
        if (action.needsConfirm) {
            return ExecutionResult(action.replyHi)
        }

        val target = action.target.trim()
        val reply = when (action.action.trim().uppercase()) {
            LocalCommandParser.ACTION_DISMISS_FOLLOW_UP -> action.replyHi
            LocalCommandParser.ACTION_WHATSAPP_MESSAGE -> return handleWhatsAppMessage(
                context = context,
                rawTarget = target,
                onAsyncReply = onAsyncReply,
            )
            LocalCommandParser.ACTION_WHATSAPP_TYPE_SEND -> return handleWhatsAppInAppTypeSend(
                message = target,
                onAsyncReply = onAsyncReply,
            )
            LocalCommandParser.ACTION_IN_APP_SCROLL -> handleInAppScroll(target)
            LocalCommandParser.ACTION_IN_APP_CLICK_FIRST -> return handleInAppClickFirst(
                userPrompt = userPrompt,
                onFallbackToTaskLoop = onFallbackToTaskLoop,
            )
            LocalCommandParser.ACTION_IN_APP_SEARCH -> return handleInAppSearch(
                context = context,
                query = target,
                defaultReply = action.replyHi,
                userPrompt = userPrompt,
                onAsyncReply = onAsyncReply,
                onFallbackToTaskLoop = onFallbackToTaskLoop,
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
            LocalCommandParser.ACTION_READ_NOTIFICATIONS -> handleReadNotifications(context)
            LocalCommandParser.ACTION_YOUTUBE_SEARCH -> return handleYouTubeSearch(
                context = context,
                rawTarget = target,
                defaultReply = action.replyHi,
                userPrompt = userPrompt,
                onAsyncReply = onAsyncReply,
            )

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

    /**
     * AI-First WhatsApp executor: resolves phone/contact, keeps PendingTaskManager updated on
     * miss (45s TTL), launches WhatsApp immediately IN PARALLEL with speaking dynamicSay,
     * and triggers 200ms gesture-backed auto-send.
     */
    fun executeWhatsAppFromAi(
        context: Context,
        contact: String,
        phone: String,
        message: String,
        dynamicSay: String,
        onAsyncReply: ((String) -> Unit)? = null,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle(context)
        val cleanContact = contact.trim()
        val cleanPhone = phone.filter { it.isDigit() }
        val cleanMessage = message.trim()

        if (cleanMessage.isEmpty()) {
            return ExecutionResult(
                dynamicSay.ifBlank { "$title, क्या मैसेज भेजना है? कृपया बता दीजिए।" },
            )
        }

        val (resolvedDigits, displayName) = when {
            cleanPhone.length >= 10 -> normalizeIndianWhatsAppDigits(cleanPhone) to (cleanContact.ifBlank { cleanPhone.takeLast(10) })
            cleanContact.isNotBlank() -> {
                val digitsInContact = PendingTaskManager.extractPhoneDigits(cleanContact)
                if (digitsInContact != null) {
                    digitsInContact to cleanContact
                } else {
                    if (!ContactMatcher.hasReadContactsPermission(context)) {
                        PendingTaskManager.setPendingWhatsApp(
                            messageText = cleanMessage,
                            contactHint = cleanContact,
                        )
                        return ExecutionResult("$title, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें, या 10 अंकों का नंबर बता दीजिए।")
                    }
                    val match = lookupContactMatch(context, cleanContact)
                    if (match == null) {
                        PendingTaskManager.setPendingWhatsApp(
                            messageText = cleanMessage,
                            contactHint = cleanContact,
                        )
                        return ExecutionResult("$title, \"$cleanContact\" नाम से कोई कॉन्टैक्ट नहीं मिला। कृपया सही नाम या 10 अंकों का नंबर बता दीजिए।")
                    }
                    val waDigits = normalizeIndianWhatsAppDigits(match.number)
                    if (waDigits.length < 7) {
                        PendingTaskManager.setPendingWhatsApp(
                            messageText = cleanMessage,
                            contactHint = cleanContact,
                        )
                        return ExecutionResult("$title, \"$cleanContact\" का सही नंबर नहीं मिला। कृपया 10 अंकों का नंबर बता दीजिए।")
                    }
                    waDigits to match.displayName
                }
            }
            else -> {
                val activeSvc = DakshAccessibilityService.instance
                if (activeSvc != null && activeSvc.isWhatsAppOpen()) {
                    return handleWhatsAppInAppTypeSend(
                        message = cleanMessage,
                        dynamicSay = dynamicSay,
                        onAsyncReply = onAsyncReply,
                    )
                }
                PendingTaskManager.setPendingWhatsApp(
                    messageText = cleanMessage,
                    contactHint = "",
                )
                return ExecutionResult(
                    dynamicSay.ifBlank { "$title, यह मैसेज किसको भेजना है? नाम या नंबर बता दीजिए।" },
                )
            }
        }

        PendingTaskManager.clear()
        return launchWhatsAppAndAutoSend(
            context = context,
            normalizedDigits = resolvedDigits,
            displayName = displayName,
            message = cleanMessage,
            dynamicSay = dynamicSay,
            onAsyncReply = onAsyncReply,
        )
    }

    fun executeYouTubeFromAi(
        context: Context,
        query: String,
        autoplay: Boolean,
        dynamicSay: String,
        userPrompt: String = "",
        onAsyncReply: ((String) -> Unit)? = null,
    ): ExecutionResult {
        val preferChannelLatest = LocalCommandParser.wantsYouTubeChannelLatest(userPrompt.ifBlank { query })
        val cleanQuery = LocalCommandParser.cleanYouTubeQuery(query.trim())
            .ifBlank { LocalCommandParser.cleanYouTubeQuery(userPrompt.trim()) }
            .ifBlank { query.trim() }
        val wantsAuto = autoplay || preferChannelLatest
        return launchYouTubeUriAndOptionallyPlay(
            context = context,
            cleanQuery = cleanQuery,
            wantsAutoPlay = wantsAuto,
            preferChannelLatest = preferChannelLatest,
            defaultReply = dynamicSay.ifBlank {
                when {
                    preferChannelLatest && cleanQuery.isNotEmpty() -> "YouTube पर $cleanQuery का लेटेस्ट वीडियो खोल रहा हूँ।"
                    cleanQuery.isNotEmpty() -> "YouTube पर $cleanQuery खोल रहा हूँ।"
                    else -> "YouTube खोल रहा हूँ।"
                }
            },
            onAsyncReply = onAsyncReply,
            invokeAsyncCallback = false,
            initialAsyncSay = dynamicSay,
        )
    }

    fun executeOpenAppFromAi(context: Context, appName: String, dynamicSay: String): String {
        val base = handleDynamicAppLaunch(context, appName)
        return if (dynamicSay.isNotBlank() &&
            !base.contains("इंस्टॉल नहीं") &&
            !base.contains("खुल नहीं सका") &&
            !base.contains("साफ़ नहीं मिला")
        ) {
            dynamicSay
        } else {
            base
        }
    }

    fun executeCallFromAi(context: Context, target: String, dynamicSay: String): String =
        handleCall(context, target, dynamicSay)

    fun executeChromeFromAi(context: Context, query: String, dynamicSay: String): String =
        handleChrome(context, query, dynamicSay)

    private fun handleDynamicAppLaunch(context: Context, rawTarget: String): String {
        val title = UserPrefs.getUserTitle(context)
        val normalizedTarget = LocalCommandParser.normalizeHindiSttTypos(rawTarget)
        val cleaned = LocalCommandParser.stripStopWords(normalizedTarget).ifBlank { normalizedTarget.trim() }
        if (cleaned.isBlank()) {
            return "$title, कौन सा ऐप खोलना है, साफ़ नहीं मिला।"
        }

        // Direct Google AI Studio web/Chrome launch when switching apps
        val normTarget = LocalCommandParser.normalizeName(cleaned)
        if (normTarget == "aistudio" || normTarget == "googleaistudio") {
            val aiStudioUri = Uri.parse("https://aistudio.google.com/")
            val chromeIntent = Intent(Intent.ACTION_VIEW, aiStudioUri).apply {
                setPackage("com.android.chrome")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, chromeIntent)) {
                return "Google AI Studio Chrome में खोल दिया $title!"
            }
            val browserIntent = Intent(Intent.ACTION_VIEW, aiStudioUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, browserIntent)) {
                return "Google AI Studio ब्राउज़र में खोल दिया $title!"
            }
        }

        val pm = context.packageManager
        if (normTarget == "gemini" || normTarget == "googlejemini") {
            val bardIntent = pm.getLaunchIntentForPackage("com.google.android.apps.bard")?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (bardIntent != null && tryStartActivity(context, bardIntent)) {
                return "Gemini खोल दिया $title! अब आगे का काम देख रहा हूँ।"
            }
        }

        val resolved = findInstalledApp(pm, cleaned)
            ?: return "$title, $cleaned आपके फ़ोन में इंस्टॉल नहीं है। Play Store पर देखूँ?"

        val launchIntent = pm.getLaunchIntentForPackage(resolved.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent != null && tryStartActivity(context, launchIntent)) {
            "${resolved.label} खोल दिया $title!"
        } else {
            "$title, $cleaned खुल नहीं सका।"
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
        val title = UserPrefs.getUserTitle(context)
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return "$title, टॉर्च कंट्रोल उपलब्ध नहीं है।"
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
                "$title, इस फ़ोन में फ्लैशलाइट नहीं मिली।"
            } else {
                camManager.setTorchMode(cameraId, enabled)
                if (enabled) "जी $title, टॉर्च चालू कर दी।" else "जी $title, टॉर्च बंद कर दी।"
            }
        } catch (_: Exception) {
            "$title, अभी टॉर्च बदली नहीं जा सकी।"
        }
    }

    private fun adjustVolume(context: Context, command: VolumeCommand): String {
        val title = UserPrefs.getUserTitle(context)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "$title, वॉल्यूम कंट्रोल उपलब्ध नहीं है।"
        return try {
            val stream = AudioManager.STREAM_MUSIC
            when (command) {
                VolumeCommand.UP -> {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "जी $title, आवाज़ बढ़ा दी।"
                }
                VolumeCommand.DOWN -> {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "जी $title, आवाज़ कम कर दी।"
                }
                VolumeCommand.MAX -> {
                    val maxVol = audio.getStreamMaxVolume(stream)
                    audio.setStreamVolume(stream, maxVol, AudioManager.FLAG_SHOW_UI)
                    "जी $title, आवाज़ फुल कर दी।"
                }
                VolumeCommand.MUTE -> {
                    audio.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                    "जी $title, आवाज़ म्यूट कर दी।"
                }
            }
        } catch (_: SecurityException) {
            "$title, वॉल्यूम बदलने के लिए Do Not Disturb अनुमति चाहिए।"
        } catch (_: Exception) {
            "$title, वॉल्यूम बदला नहीं जा सका।"
        }
    }

    private fun openSettingsPanel(context: Context, key: String): String {
        val title = UserPrefs.getUserTitle(context)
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
            return "जी $title, सेटिंग्स खोल दी।"
        }
        val fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (key.uppercase() == "HOTSPOT" && tryStartActivity(context, fallback)) {
            return "जी $title, नेटवर्क सेटिंग्स खोल दी।"
        }
        val mainSettings = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, mainSettings)) {
            "जी $title, मुख्य सेटिंग्स खोल दी।"
        } else {
            "$title, सेटिंग्स खुल नहीं सकीं।"
        }
    }

    private fun performAccessibilityGlobal(globalKey: String): String {
        val title = UserPrefs.getUserTitle()
        val service = DakshAccessibilityService.instance
            ?: return "$title, इसके लिए पहले Settings में Accessibility Service चालू करें।"
        val ok = service.performGlobal(globalKey)
        return if (ok) {
            when (globalKey.uppercase()) {
                "BACK" -> "जी $title, पीछे कर दिया।"
                "HOME" -> "जी $title, होम स्क्रीन खोल दी।"
                "RECENTS" -> "जी $title, रीसेंट ऐप्स दिखा रहा हूँ।"
                "NOTIFICATIONS" -> "जी $title, नोटिफिकेशन खोल दिए।"
                "QUICK_SETTINGS" -> "जी $title, क्विक सेटिंग्स खोल दी।"
                "TAKE_SCREENSHOT", "SCREENSHOT" -> "जी $title, स्क्रीनशॉट ले लिया।"
                else -> "जी $title, कर दिया।"
            }
        } else {
            "$title, यह स्क्रीन एक्शन अभी उपलब्ध नहीं है।"
        }
    }

    private fun handleSetAlarm(context: Context, target: String): String {
        val title = UserPrefs.getUserTitle(context)
        val parts = target.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: return "$title, अलार्म का समय साफ़ नहीं मिला।"
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, intent)) {
            val timeStr = String.format("%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
            "जी $title, $timeStr का अलार्म खोल दिया।"
        } else {
            "$title, इस फ़ोन पर अलार्म ऐप नहीं मिला।"
        }
    }

    private fun handleSetTimer(context: Context, target: String): String {
        val title = UserPrefs.getUserTitle(context)
        val seconds = target.toIntOrNull() ?: return "$title, टाइमर का समय साफ़ नहीं मिला।"
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceIn(1, 86400))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, intent)) {
            if (seconds >= 60) {
                "जी $title, ${seconds / 60} मिनट का टाइमर खोल दिया।"
            } else {
                "जी $title, $seconds सेकंड का टाइमर खोल दिया।"
            }
        } else {
            "$title, इस फ़ोन पर टाइमर ऐप नहीं मिला।"
        }
    }

    /**
     * Offline-safe follow-up handler: ONLY intercepts explicit phone digits (>= 10) or
     * explicit cancel words. Never hijacks greetings or general questions!
     */
    fun tryHandlePendingFollowUp(
        context: Context,
        rawTranscript: String,
        onAsyncReply: ((String) -> Unit)?,
    ): ExecutionResult? {
        val pending = PendingTaskManager.getActive() ?: return null
        if (pending.type != PendingTaskManager.TYPE_WHATSAPP_SEND) return null
        val trimmed = rawTranscript.trim()
        if (trimmed.isEmpty()) return null
        val title = UserPrefs.getUserTitle(context)

        if (PendingTaskManager.looksLikeCancel(trimmed)) {
            PendingTaskManager.clear()
            return ExecutionResult("ठीक है $title, मैसेज भेजना कैंसल कर दिया।")
        }

        val extractedDigits = PendingTaskManager.extractPhoneDigits(trimmed)
        if (extractedDigits != null) {
            PendingTaskManager.clear()
            return launchWhatsAppAndAutoSend(
                context = context,
                normalizedDigits = extractedDigits,
                displayName = extractedDigits.takeLast(10),
                message = pending.messageText,
                onAsyncReply = onAsyncReply,
            )
        }

        // Do not trap non-digit speech offline; let normal routing handle it and drop stale state.
        return null
    }

    private fun handleWhatsAppMessage(
        context: Context,
        rawTarget: String,
        onAsyncReply: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle(context)
        val parts = rawTarget.split(LocalCommandParser.WHATSAPP_TARGET_SEPARATOR, limit = 2)
        val recipientRaw = parts.getOrNull(0)?.trim().orEmpty()
        val rawMessage = parts.getOrNull(1)?.trim().orEmpty()

        if (recipientRaw.isEmpty() || rawMessage.isEmpty()) {
            return ExecutionResult("$title, नाम/नंबर और मैसेज दोनों साफ़ नहीं मिले। कृपया फिर से बोलें।")
        }

        // Compose natural fallback immediately at 0ms so PendingTaskState never stores raw command text
        val localComposedMsg = if (LocalCommandParser.looksLikeCommandStyleMessage(rawMessage)) {
            LocalCommandParser.composeNaturalMessageLocal(recipientRaw, rawMessage)
        } else {
            rawMessage
        }

        val extractedDigits = PendingTaskManager.extractPhoneDigits(recipientRaw)
        val cleanedInputNumber = recipientRaw.replace(Regex("[\\s\\-()]"), "")
        val isDigits = extractedDigits != null || cleanedInputNumber.matches(Regex("^\\+?\\d{7,15}$"))

        val (rawPhone, displayName) = if (isDigits) {
            (extractedDigits ?: cleanedInputNumber) to recipientRaw
        } else {
            val hasContactsPerm = ContactMatcher.hasReadContactsPermission(context)
            if (!hasContactsPerm) {
                PendingTaskManager.setPendingWhatsApp(
                    messageText = localComposedMsg,
                    contactHint = recipientRaw,
                )
                return ExecutionResult("$title, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें, या सीधे 10 अंकों का नंबर बता दीजिए।")
            }
            val match = lookupContactMatch(context, recipientRaw)
            if (match == null) {
                PendingTaskManager.setPendingWhatsApp(
                    messageText = localComposedMsg,
                    contactHint = recipientRaw,
                )
                return ExecutionResult("$title, इस नाम से कोई कॉन्टैक्ट नहीं मिला। कृपया सही नाम या नंबर बता दीजिए।")
            }
            match.number to match.displayName
        }

        val normalizedDigits = normalizeIndianWhatsAppDigits(rawPhone)
        if (normalizedDigits.length < 7) {
            PendingTaskManager.setPendingWhatsApp(
                messageText = localComposedMsg,
                contactHint = recipientRaw,
            )
            return ExecutionResult("$title, इस नाम से कोई कॉन्टैक्ट नहीं मिला। कृपया सही नाम या नंबर बता दीजिए।")
        }

        PendingTaskManager.clear()

        val appContext = context.applicationContext
        val prefs = try {
            SecurePrefsManager(appContext)
        } catch (_: Exception) {
            null
        }
        val shouldUseGemmaComposer = LocalCommandParser.looksLikeCommandStyleMessage(rawMessage) &&
            onAsyncReply != null &&
            prefs != null &&
            prefs.getApiKey().isNotBlank()

        val confirmBeforeSend = UserPrefs.isWhatsAppConfirmBeforeSend(appContext)
        if (shouldUseGemmaComposer) {
            helperScope.launch {
                val composed = withTimeoutOrNull(1600L) {
                    GeminiBrainClient(prefs!!).composeWhatsAppMessage(
                        recipient = displayName,
                        rawInstruction = rawMessage,
                    )
                }?.takeIf { it.isNotBlank() } ?: localComposedMsg
                mainHandler.post {
                    val res = launchWhatsAppAndAutoSend(
                        context = appContext,
                        normalizedDigits = normalizedDigits,
                        displayName = displayName,
                        message = composed,
                        onAsyncReply = onAsyncReply,
                    )
                    if (!res.awaitingAsyncReply) {
                        onAsyncReply.invoke(res.reply)
                    }
                }
            }
            return ExecutionResult(
                reply = if (confirmBeforeSend) {
                    "जी $title, $displayName के लिए मैसेज तैयार कर रहा हूँ..."
                } else {
                    "जी $title, $displayName के लिए मैसेज तैयार करके भेज रहा हूँ..."
                },
                awaitingAsyncReply = true,
            )
        }

        return launchWhatsAppAndAutoSend(
            context = context,
            normalizedDigits = normalizedDigits,
            displayName = displayName,
            message = localComposedMsg,
            onAsyncReply = onAsyncReply,
        )
    }

    private fun launchWhatsAppAndAutoSend(
        context: Context,
        normalizedDigits: String,
        displayName: String,
        message: String,
        dynamicSay: String = "",
        onAsyncReply: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle(context)
        val confirmBeforeSend = UserPrefs.isWhatsAppConfirmBeforeSend(context)
        val waUri = Uri.parse(
            "https://api.whatsapp.com/send?phone=$normalizedDigits&text=${Uri.encode(message)}",
        )
        val waIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
            setPackage(WHATSAPP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // Hide floating orb/bubble briefly so it never steals touch focus from WhatsApp's Send button
        com.daksh.assistant.ui.FloatingDakshService.temporarilyHideOverlay(2000L)

        var launched = tryStartActivity(context, waIntent)
        if (!launched) {
            val waBizIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
                setPackage(WHATSAPP_BUSINESS_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launched = tryStartActivity(context, waBizIntent)
        }
        if (!launched) {
            return ExecutionResult("$title, आपके फ़ोन में WhatsApp इंस्टॉल नहीं है।")
        }

        // When "Confirm Before Send" is ON, open the chat with draft text only — NEVER auto-click Send.
        if (confirmBeforeSend) {
            return ExecutionResult(
                "$title, $displayName के लिए व्हाट्सएप मैसेज लिखकर तैयार कर दिया है। कृपया जांचकर Send बटन दबा दें।",
            )
        }

        if (DakshAccessibilityService.instance == null) {
            return ExecutionResult("$title, व्हाट्सएप खोल दिया है। ऑटो-सेंड के लिए Settings में Accessibility Service चालू करें।")
        }

        if (onAsyncReply != null) {
            scheduleWhatsAppAutoSend(
                displayName = displayName,
                attempt = 1,
                delayMs = WHATSAPP_SEND_INITIAL_DELAY_MS,
                onAsyncReply = onAsyncReply,
                previousInputText = message,
            )
            return ExecutionResult(
                reply = dynamicSay.ifBlank { "जी $title, $displayName को व्हाट्सएप मैसेज भेज रहा हूँ।" },
                awaitingAsyncReply = true,
            )
        }

        scheduleWhatsAppAutoSend(
            displayName = displayName,
            attempt = 1,
            delayMs = WHATSAPP_SEND_INITIAL_DELAY_MS,
            onAsyncReply = {},
            previousInputText = message,
        )
        return ExecutionResult(dynamicSay.ifBlank { "जी $title, $displayName को व्हाट्सएप मैसेज भेज रहा हूँ।" })
    }

    private fun handleWhatsAppInAppTypeSend(
        message: String,
        dynamicSay: String = "",
        onAsyncReply: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle()
        val confirmBeforeSend = UserPrefs.isWhatsAppConfirmBeforeSend()
        val cleanedMessage = message.trim()
        if (cleanedMessage.isEmpty()) {
            return ExecutionResult("$title, क्या मैसेज भेजना है? कृपया फिर से बोलें।")
        }
        val service = DakshAccessibilityService.instance
            ?: return ExecutionResult("$title, लाइव टाइपिंग के लिए Settings में Accessibility Service चालू करें।")
        if (!service.isWhatsAppOpen()) {
            return ExecutionResult("$title, किसको मैसेज करना है? नाम या नंबर बता दीजिए।")
        }
        com.daksh.assistant.ui.FloatingDakshService.temporarilyHideOverlay(2000L)
        val typed = service.typeInWhatsAppChatBox(cleanedMessage)
        if (!typed) {
            return ExecutionResult("$title, पहले चैट बॉक्स खोलिए या कॉन्टैक्ट का नाम बताइए।")
        }
        if (confirmBeforeSend) {
            return ExecutionResult(
                "$title, मैसेज टाइप करके तैयार कर दिया है। कृपया जांचकर Send बटन दबा दें।",
            )
        }
        if (onAsyncReply != null) {
            scheduleWhatsAppAutoSend(
                displayName = "",
                attempt = 1,
                delayMs = WHATSAPP_SEND_INITIAL_DELAY_MS,
                onAsyncReply = onAsyncReply,
                previousInputText = cleanedMessage,
            )
            return ExecutionResult(
                reply = dynamicSay.ifBlank { "$title, मैसेज टाइप करके भेज रहा हूँ।" },
                awaitingAsyncReply = true,
            )
        }
        scheduleWhatsAppAutoSend(
            displayName = "",
            attempt = 1,
            delayMs = WHATSAPP_SEND_INITIAL_DELAY_MS,
            onAsyncReply = {},
            previousInputText = cleanedMessage,
        )
        return ExecutionResult(dynamicSay.ifBlank { "भेज दिया $title।" })
    }

    private fun handleInAppScroll(direction: String): String {
        val title = UserPrefs.getUserTitle()
        val service = DakshAccessibilityService.instance
            ?: return "$title, स्क्रॉल करने के लिए Settings में Accessibility Service चालू करें।"
        val ok = service.scroll(direction)
        return if (ok) {
            if (direction.equals("DOWN", ignoreCase = true)) {
                "नीचे स्क्रॉल कर दिया $title।"
            } else {
                "ऊपर स्क्रॉल कर दिया $title।"
            }
        } else {
            "$title, यह स्क्रीन स्क्रॉल नहीं हो सकी।"
        }
    }

    private fun handleInAppClickFirst(
        userPrompt: String,
        onFallbackToTaskLoop: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle()
        val service = DakshAccessibilityService.instance
            ?: return ExecutionResult("$title, स्क्रीन पर क्लिक करने के लिए Settings में Accessibility Service चालू करें।")
        return when (service.clickFirstContentItem()) {
            DakshAccessibilityService.RESULT_CLICKED ->
                ExecutionResult("पहला आइटम खोल दिया $title।")
            DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE ->
                ExecutionResult("$title, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।")
            else -> {
                if (onFallbackToTaskLoop != null && userPrompt.isNotBlank()) {
                    onFallbackToTaskLoop(userPrompt)
                    ExecutionResult(
                        reply = "स्क्रीन देख रहा हूँ $title...",
                        awaitingAsyncReply = true,
                    )
                } else {
                    ExecutionResult("$title, स्क्रीन पर कोई आइटम नहीं मिला।")
                }
            }
        }
    }

    private fun handleInAppSearch(
        context: Context,
        query: String,
        defaultReply: String,
        userPrompt: String,
        onAsyncReply: ((String) -> Unit)?,
        onFallbackToTaskLoop: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle(context)
        val cleanedQuery = query.trim()
        if (cleanedQuery.isEmpty()) {
            return ExecutionResult("$title, क्या सर्च करना है? कृपया फिर से बोलें।")
        }
        val service = DakshAccessibilityService.instance
        val fgPkg = service?.getForegroundPackage().orEmpty()
        val inExternalApp = service != null &&
            fgPkg.isNotBlank() &&
            !isSelfOrLauncherPackage(context, fgPkg)

        if (!inExternalApp) {
            return ExecutionResult(handleChrome(context, cleanedQuery, defaultReply))
        }

        service!!.searchInCurrentApp(cleanedQuery) { ok ->
            if (ok) {
                onAsyncReply?.invoke("$cleanedQuery सर्च कर दिया $title।")
            } else if (onFallbackToTaskLoop != null) {
                onFallbackToTaskLoop(userPrompt.ifBlank { cleanedQuery })
            } else {
                onAsyncReply?.invoke("$title, इस स्क्रीन पर सर्च बॉक्स नहीं मिला।")
            }
        }
        return ExecutionResult(
            reply = "$cleanedQuery सर्च कर रहा हूँ $title...",
            awaitingAsyncReply = true,
        )
    }

    private fun isSelfOrLauncherPackage(context: Context, pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower == context.packageName.lowercase() ||
            lower.contains("daksh") ||
            lower.contains("com.example") ||
            lower.contains("launcher") ||
            lower.contains("trebuchet") ||
            lower.contains("quickstep") ||
            lower == "com.android.systemui"
    }

    private fun scheduleWhatsAppAutoSend(
        displayName: String,
        attempt: Int,
        delayMs: Long,
        onAsyncReply: (String) -> Unit,
        sendFired: Boolean = false,
        previousInputText: String = "",
        firstClickAttemptAtMs: Long = 0L,
        observedNonEmptyInput: Boolean = false,
        gestureTriggered: Boolean = false,
    ) {
        mainHandler.postDelayed(
            {
                val service = DakshAccessibilityService.instance
                if (service == null) {
                    onAsyncReply("${UserPrefs.getUserTitle()}, व्हाट्सएप खोल दिया है। ऑटो-सेंड के लिए Accessibility Service चालू करें।")
                    return@postDelayed
                }

                val currentInput = service.getWhatsAppChatInputText()
                val sawNonEmptyNow = !currentInput.isNullOrBlank() &&
                    !currentInput.trim().equals("message", ignoreCase = true) &&
                    !currentInput.trim().equals("type a message", ignoreCase = true) &&
                    !currentInput.trim().equals("मैसेज", ignoreCase = true)
                val nowObservedDraft = observedNonEmptyInput || sawNonEmptyNow
                val trackedText = if (sawNonEmptyNow) {
                    currentInput!!.trim()
                } else {
                    previousInputText
                }

                val title = UserPrefs.getUserTitle()
                // Only claim "भेज दिया ..." when send was fired AND EditText actually cleared!
                if (sendFired && nowObservedDraft && service.isWhatsAppInputCleared(trackedText)) {
                    onAsyncReply("भेज दिया $title।")
                    return@postDelayed
                }

                val nowMs = System.currentTimeMillis()
                var nextFirstClickMs = firstClickAttemptAtMs
                var nextSendFired = sendFired
                var nextGestureTriggered = gestureTriggered

                // Only trigger Send once the chat EditText has appeared with the message
                if (currentInput != null) {
                    com.daksh.assistant.ui.FloatingDakshService.temporarilyHideOverlay(2000L)

                    val actionClickOk = if (firstClickAttemptAtMs == 0L) {
                        nextFirstClickMs = nowMs
                        service.clickWhatsAppSendButton()
                    } else {
                        false
                    }
                    if (actionClickOk) {
                        nextSendFired = true
                    }

                    val elapsedSinceFirstClick = if (nextFirstClickMs > 0L) nowMs - nextFirstClickMs else 0L
                    val needsGestureTap = (!actionClickOk && firstClickAttemptAtMs == 0L) ||
                        (elapsedSinceFirstClick >= WHATSAPP_GESTURE_FALLBACK_AFTER_MS && sawNonEmptyNow)

                    if (needsGestureTap && (!gestureTriggered || attempt % 2 == 1)) {
                        val gestureOk = service.tapWhatsAppSendViaGesture()
                        if (gestureOk) {
                            nextGestureTriggered = true
                            nextSendFired = true
                        }
                    }

                    if (nextSendFired && nowObservedDraft && service.isWhatsAppInputCleared(trackedText)) {
                        onAsyncReply("भेज दिया $title।")
                        return@postDelayed
                    }
                }

                if (attempt < WHATSAPP_SEND_MAX_ATTEMPTS) {
                    scheduleWhatsAppAutoSend(
                        displayName = displayName,
                        attempt = attempt + 1,
                        delayMs = WHATSAPP_SEND_RETRY_DELAY_MS,
                        onAsyncReply = onAsyncReply,
                        sendFired = nextSendFired,
                        previousInputText = trackedText,
                        firstClickAttemptAtMs = nextFirstClickMs,
                        observedNonEmptyInput = nowObservedDraft,
                        gestureTriggered = nextGestureTriggered,
                    )
                } else {
                    onAsyncReply("$title, व्हाट्सएप पर मैसेज तैयार है, कृपया Send बटन देख लीजिए।")
                }
            },
            delayMs,
        )
    }

    private fun handleReadNotifications(context: Context): String {
        val title = UserPrefs.getUserTitle(context)
        val logs = try {
            TaskMemoryStore(context).use { store ->
                store.getRecentNotificationLogs(limit = 5)
            }
        } catch (_: Exception) {
            emptyList()
        }
        if (logs.isEmpty()) {
            return "अभी कोई नया पर्सनल मैसेज नहीं है $title।"
        }
        if (logs.size == 1) {
            val item = logs[0]
            val cleanText = item.messageText.replace(Regex("\\s+"), " ").trim()
            val shortText = if (cleanText.length > 140) cleanText.take(140).trimEnd() + "…" else cleanText
            return "$title, ${item.senderName} का ${item.appLabel} मैसेज आया है — $shortText।"
        }
        val itemsSummary = logs.mapIndexed { idx, item ->
            val cleanText = item.messageText.replace(Regex("\\s+"), " ").trim()
            val shortText = if (cleanText.length > 90) cleanText.take(90).trimEnd() + "…" else cleanText
            "${idx + 1}. ${item.senderName} (${item.appLabel}): $shortText"
        }.joinToString("। ")
        return "$title, आपके ${logs.size} हाल के पर्सनल मैसेज हैं — $itemsSummary।"
    }

    fun fallbackWhatsAppDirectReply(
        context: Context,
        packageName: String,
        senderName: String,
        message: String,
        sentSpeechReply: String,
        onComplete: (handled: Boolean, speechReply: String?) -> Unit,
    ) {
        val title = UserPrefs.getUserTitle(context)
        val isWhatsApp = packageName == WHATSAPP_PACKAGE || packageName == WHATSAPP_BUSINESS_PACKAGE
        val cleanedMsg = message.trim()
        if (!isWhatsApp || senderName.isBlank() || cleanedMsg.isEmpty()) {
            onComplete(false, null)
            return
        }

        val cleanedInputNumber = senderName.replace(Regex("[\\s\\-()]"), "")
        val isDigits = cleanedInputNumber.matches(Regex("^\\+?\\d{7,15}$"))
        val rawPhone = if (isDigits) {
            cleanedInputNumber
        } else {
            val hasContactsPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasContactsPerm) {
                onComplete(false, null)
                return
            }
            lookupContactMatch(context, senderName)?.number
        }

        if (rawPhone.isNullOrBlank()) {
            onComplete(false, null)
            return
        }

        val normalizedDigits = normalizeIndianWhatsAppDigits(rawPhone)
        if (normalizedDigits.length < 7) {
            onComplete(false, null)
            return
        }

        val waUri = Uri.parse(
            "https://api.whatsapp.com/send?phone=$normalizedDigits&text=${Uri.encode(cleanedMsg)}",
        )
        val waIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        var launched = tryStartActivity(context, waIntent)
        if (!launched && packageName != WHATSAPP_PACKAGE) {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
                setPackage(WHATSAPP_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launched = tryStartActivity(context, fallbackIntent)
        }
        if (!launched) {
            onComplete(false, null)
            return
        }

        if (UserPrefs.isWhatsAppConfirmBeforeSend(context)) {
            onComplete(
                true,
                "$title, व्हाट्सएप पर मैसेज लिखकर तैयार कर दिया है। कृपया जांचकर Send दबा दीजिए।",
            )
            return
        }

        if (DakshAccessibilityService.instance == null) {
            onComplete(
                true,
                "नोटिफिकेशन हट गया था $title, व्हाट्सएप पर मैसेज लिखकर खोल दिया है। कृपया Send दबा दीजिए।",
            )
            return
        }

        scheduleWhatsAppAutoSend(
            displayName = senderName,
            attempt = 1,
            delayMs = WHATSAPP_SEND_INITIAL_DELAY_MS,
            onAsyncReply = { asyncReply ->
                val finalSpeech = if (asyncReply.startsWith("भेज दिया")) {
                    sentSpeechReply
                } else {
                    asyncReply
                }
                onComplete(true, finalSpeech)
            },
        )
    }

    private const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"

    private fun normalizeIndianWhatsAppDigits(rawPhone: String): String {
        val digitsOnly = rawPhone.filter { it.isDigit() }
        return when {
            digitsOnly.length == 10 -> "91$digitsOnly"
            digitsOnly.length == 11 && digitsOnly.startsWith("0") -> "91${digitsOnly.drop(1)}"
            else -> digitsOnly
        }
    }

    private fun handleYouTubeSearch(
        context: Context,
        rawTarget: String,
        defaultReply: String,
        userPrompt: String = "",
        onAsyncReply: ((String) -> Unit)? = null,
    ): ExecutionResult {
        val localWantsChannelLatest = rawTarget.contains(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER) ||
            LocalCommandParser.wantsYouTubeChannelLatest(userPrompt)
        val localWantsAutoPlay = localWantsChannelLatest ||
            rawTarget.contains(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER) ||
            run {
                val lowerPrompt = userPrompt.lowercase()
                val latinPrompt = LocalCommandParser.transliterateDevanagariToLatin(lowerPrompt)
                LocalCommandParser.wantsYouTubeAutoPlay(lowerPrompt, latinPrompt)
            }
        val strippedTarget = rawTarget
            .replace(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER, "")
            .trim()
        val localCleanQuery = LocalCommandParser.cleanYouTubeQuery(strippedTarget).ifBlank { strippedTarget }
        val appContext = context.applicationContext
        val rawSpeechForCleaner = userPrompt.trim().ifBlank { strippedTarget }

        val localWordCount = localCleanQuery.split(Regex("\\s+")).count { it.isNotBlank() }
        val prefs = try {
            SecurePrefsManager(appContext)
        } catch (_: Exception) {
            null
        }
        val canUseGemmaCleaner = localWordCount > 5 &&
            onAsyncReply != null &&
            prefs != null &&
            prefs.getApiKey().isNotBlank() &&
            rawSpeechForCleaner.isNotBlank()

        if (canUseGemmaCleaner) {
            helperScope.launch {
                val gemmaResult = withTimeoutOrNull(1500L) {
                    GeminiBrainClient(prefs!!).cleanYouTubeQuery(rawSpeechForCleaner)
                }
                val gemmaCleaned = gemmaResult?.first?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { LocalCommandParser.cleanYouTubeQuery(it).ifBlank { it } }
                val finalQuery = gemmaCleaned ?: localCleanQuery
                val finalAutoPlay = (gemmaResult?.second ?: localWantsAutoPlay) || localWantsChannelLatest
                mainHandler.post {
                    launchYouTubeUriAndOptionallyPlay(
                        context = appContext,
                        cleanQuery = finalQuery,
                        wantsAutoPlay = finalAutoPlay,
                        preferChannelLatest = localWantsChannelLatest,
                        defaultReply = defaultReply,
                        onAsyncReply = onAsyncReply,
                        invokeAsyncCallback = true,
                    )
                }
            }
            return ExecutionResult(
                reply = "YouTube पर $localCleanQuery खोज रहा हूँ...",
                awaitingAsyncReply = true,
            )
        }

        return launchYouTubeUriAndOptionallyPlay(
            context = context,
            cleanQuery = localCleanQuery,
            wantsAutoPlay = localWantsAutoPlay,
            preferChannelLatest = localWantsChannelLatest,
            defaultReply = defaultReply,
            onAsyncReply = onAsyncReply,
            invokeAsyncCallback = false,
        )
    }

    private fun launchYouTubeUriAndOptionallyPlay(
        context: Context,
        cleanQuery: String,
        wantsAutoPlay: Boolean,
        preferChannelLatest: Boolean = false,
        defaultReply: String,
        onAsyncReply: ((String) -> Unit)?,
        invokeAsyncCallback: Boolean,
        initialAsyncSay: String = "",
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle(context)
        val ytUri = if (cleanQuery.isNotEmpty()) {
            Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(cleanQuery)}")
        } else {
            Uri.parse("https://www.youtube.com/")
        }

        val ytAppIntent = Intent(Intent.ACTION_VIEW, ytUri).apply {
            setPackage(YOUTUBE_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        var launched = tryStartActivity(context, ytAppIntent)
        if (!launched) {
            val browserFallback = Intent(Intent.ACTION_VIEW, ytUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launched = tryStartActivity(context, browserFallback)
            if (!launched) {
                val msg = "$title, YouTube नहीं खुल सका।"
                if (invokeAsyncCallback) onAsyncReply?.invoke(msg)
                return ExecutionResult(msg)
            }
            val msg = defaultReply.ifBlank { "YouTube खोल रहा हूँ।" }
            if (invokeAsyncCallback) onAsyncReply?.invoke(msg)
            return ExecutionResult(msg)
        }

        if ((wantsAutoPlay || preferChannelLatest) && cleanQuery.isNotEmpty()) {
            if (DakshAccessibilityService.instance == null) {
                val msg = "$title, YouTube खोल दिया है। पहला वीडियो ऑटो-प्ले करने के लिए Settings में Accessibility Service चालू करें।"
                if (invokeAsyncCallback) onAsyncReply?.invoke(msg)
                return ExecutionResult(msg)
            }
            if (onAsyncReply != null) {
                scheduleYouTubeAutoPlay(
                    channelQuery = cleanQuery,
                    preferChannelLatest = preferChannelLatest,
                    attempt = 1,
                    maxAttempts = if (preferChannelLatest) YOUTUBE_PLAY_MAX_ATTEMPTS + 4 else YOUTUBE_PLAY_MAX_ATTEMPTS,
                    delayMs = YOUTUBE_PLAY_INITIAL_DELAY_MS,
                    onAsyncReply = onAsyncReply,
                )
                return ExecutionResult(
                    reply = initialAsyncSay.ifBlank { defaultReply.ifBlank { "YouTube पर $cleanQuery खोल रहा हूँ।" } },
                    awaitingAsyncReply = true,
                )
            }
            scheduleYouTubeAutoPlay(
                channelQuery = cleanQuery,
                preferChannelLatest = preferChannelLatest,
                attempt = 1,
                maxAttempts = if (preferChannelLatest) YOUTUBE_PLAY_MAX_ATTEMPTS + 4 else YOUTUBE_PLAY_MAX_ATTEMPTS,
                delayMs = YOUTUBE_PLAY_INITIAL_DELAY_MS,
                onAsyncReply = {},
            )
            return ExecutionResult(
                defaultReply.ifBlank {
                    if (preferChannelLatest) "$title, लेटेस्ट वीडियो चला रहा हूँ।" else "$title, पहला वीडियो प्ले कर दिया।"
                },
            )
        }

        val msg = defaultReply.ifBlank {
            if (cleanQuery.isNotEmpty()) "YouTube पर $cleanQuery सर्च कर रहा हूँ।" else "YouTube खोल रहा हूँ।"
        }
        if (invokeAsyncCallback) onAsyncReply?.invoke(msg)
        return ExecutionResult(msg)
    }

    private fun scheduleYouTubeAutoPlay(
        channelQuery: String = "",
        preferChannelLatest: Boolean = false,
        channelNavigated: Boolean = false,
        attempt: Int,
        maxAttempts: Int = YOUTUBE_PLAY_MAX_ATTEMPTS,
        delayMs: Long,
        onAsyncReply: (String) -> Unit,
    ) {
        mainHandler.postDelayed(
            {
                val title = UserPrefs.getUserTitle()
                val service = DakshAccessibilityService.instance
                if (service == null) {
                    onAsyncReply("$title, YouTube खोल दिया है। ऑटो-प्ले के लिए Accessibility Service चालू करें।")
                    return@postDelayed
                }
                val clickRes = service.clickYouTubeChannelOrFirstVideo(
                    channelQuery = channelQuery,
                    preferChannelLatest = preferChannelLatest && !channelNavigated,
                )
                when (clickRes) {
                    DakshAccessibilityService.RESULT_CHANNEL_OPENED -> {
                        // Channel page is opening; poll next to pick Videos tab & latest video
                        scheduleYouTubeAutoPlay(
                            channelQuery = channelQuery,
                            preferChannelLatest = true,
                            channelNavigated = true,
                            attempt = attempt + 1,
                            maxAttempts = maxAttempts,
                            delayMs = 850L,
                            onAsyncReply = onAsyncReply,
                        )
                    }
                    DakshAccessibilityService.RESULT_TAB_CLICKED -> {
                        // Videos tab clicked; wait briefly then play the top (latest) video
                        scheduleYouTubeAutoPlay(
                            channelQuery = channelQuery,
                            preferChannelLatest = false,
                            channelNavigated = true,
                            attempt = attempt + 1,
                            maxAttempts = maxAttempts,
                            delayMs = 650L,
                            onAsyncReply = onAsyncReply,
                        )
                    }
                    DakshAccessibilityService.RESULT_CLICKED ->
                        onAsyncReply(
                            if (preferChannelLatest) {
                                "$title, लेटेस्ट वीडियो प्ले कर दिया।"
                            } else {
                                "$title, पहला वीडियो प्ले कर दिया।"
                            },
                        )
                    DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE ->
                        onAsyncReply("$title, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।")
                    else -> {
                        if (attempt < maxAttempts) {
                            scheduleYouTubeAutoPlay(
                                channelQuery = channelQuery,
                                preferChannelLatest = preferChannelLatest,
                                channelNavigated = channelNavigated,
                                attempt = attempt + 1,
                                maxAttempts = maxAttempts,
                                delayMs = YOUTUBE_PLAY_RETRY_DELAY_MS,
                                onAsyncReply = onAsyncReply,
                            )
                        } else {
                            onAsyncReply("$title, YouTube सर्च खुल गया है।")
                        }
                    }
                }
            },
            delayMs,
        )
    }

    private fun handleCameraVision(
        context: Context,
        target: String,
        userPrompt: String,
        defaultReply: String,
    ): String {
        val title = UserPrefs.getUserTitle(context)
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPerm) {
            return "कैमरा विज़न के लिए पहले CAMERA अनुमति चालू करें $title।"
        }
        val lens = CameraVisionHelper.resolveLens(target = target, prompt = userPrompt)
        val promptToSend = userPrompt.trim().ifBlank { target }.ifBlank {
            "सामने क्या दिख रहा है? संक्षेप में हिंदी में बताओ।"
        }
        return try {
            CameraVisionHelper.launchCapture(context, lens = lens, prompt = promptToSend)
            defaultReply.ifBlank { "देख रहा हूँ $title..." }
        } catch (_: Exception) {
            "$title, कैमरा विज़न शुरू नहीं हो सका।"
        }
    }

    private fun handleCall(context: Context, rawTarget: String, defaultReply: String): String {
        val title = UserPrefs.getUserTitle(context)
        if (rawTarget.isBlank()) {
            return "$title, कॉल करने के लिए नंबर या नाम नहीं मिला।"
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
                return "$title, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें।"
            }
            lookupContactPhoneNumber(context, rawTarget)
                ?: return "$title, \"$rawTarget\" नाम का कोई नंबर कॉन्टैक्ट्स में नहीं मिला।"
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
                return defaultReply.ifBlank { "जी $title, $rawTarget को कॉल लगा रहा हूँ।" }
            }
        }

        val dialIntent = Intent(Intent.ACTION_DIAL, telUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, dialIntent)) {
            if (hasCallPerm) {
                "$title, $rawTarget के लिए डायलर खोल दिया है।"
            } else {
                "$title, कॉल अनुमति नहीं थी इसलिए $rawTarget का नंबर डायलर में खोल दिया है।"
            }
        } else {
            "$title, इस डिवाइस पर कॉल ऐप उपलब्ध नहीं है।"
        }
    }

    private fun lookupContactPhoneNumber(context: Context, contactName: String): String? =
        lookupContactMatch(context, contactName)?.number

    private fun lookupContactMatch(context: Context, contactName: String): ContactMatch? {
        val match = ContactMatcher.findBestMatch(context, contactName, forceRefreshIfMiss = true)
            ?: return null
        return ContactMatch(displayName = match.displayName, number = match.number)
    }

    private fun handleMaps(context: Context, target: String, defaultReply: String): String {
        val title = UserPrefs.getUserTitle(context)
        val query = target.ifBlank { "" }
        val geoUri = Uri.parse("geo:0,0?q=" + Uri.encode(query))

        val mapsIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, mapsIntent)) {
            return defaultReply.ifBlank { "जी $title, Maps खोल रहा हूँ।" }
        }

        val genericGeoIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, genericGeoIntent)) {
            return defaultReply.ifBlank { "जी $title, Maps खोल रहा हूँ।" }
        }

        val webMapsUri = Uri.parse("https://www.google.com/maps/search/?api=1&query=${Uri.encode(query)}")
        val webIntent = Intent(Intent.ACTION_VIEW, webMapsUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, webIntent)) {
            defaultReply.ifBlank { "जी $title, ब्राउज़र में Maps खोल रहा हूँ।" }
        } else {
            "$title, Maps खोलने के लिए कोई ऐप नहीं मिला।"
        }
    }

    private fun handleChrome(context: Context, target: String, defaultReply: String): String {
        val title = UserPrefs.getUserTitle(context)
        if (target.isBlank()) {
            return "$title, खोलने के लिए URL या सर्च शब्द नहीं मिला।"
        }

        val isUrl = target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true)

        // NEVER route song/video/youtube commands to Chrome
        val lower = target.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)
        if (!isUrl && LocalCommandParser.isYouTubeOrMediaCommand(lower, latin)) {
            return handleYouTubeSearch(context, target, defaultReply, target, null).reply
        }
        if (isUrl && (lower.contains("youtube.com") || lower.contains("youtu.be"))) {
            val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                setPackage(YOUTUBE_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, ytIntent)) {
                return defaultReply.ifBlank { "जी $title, YouTube खोल रहा हूँ।" }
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
            return defaultReply.ifBlank { "जी $title, Chrome में खोल रहा हूँ।" }
        }

        val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, browserIntent)) {
            defaultReply.ifBlank { "जी $title, ब्राउज़र में खोल रहा हूँ।" }
        } else {
            "$title, वेब लिंक खोलने के लिए कोई ब्राउज़र नहीं मिला।"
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
