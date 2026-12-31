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
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.daksh.assistant.agent.ActiveSessionContext
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.automation.ScreenHelper
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.media.DownloadsShareHelper
import com.daksh.assistant.memory.CachedWorkflow
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.memory.WorkflowMemoryStore
import com.daksh.assistant.vision.CameraVisionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
    private const val YOUTUBE_PLAY_INITIAL_DELAY_MS = 1600L
    private const val YOUTUBE_PLAY_RETRY_DELAY_MS = 450L
    private const val YOUTUBE_PLAY_MAX_ATTEMPTS = 8

    private val BARE_DOMAIN_REGEX = Regex("^(?:www\\.)?[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?:/\\S*)?$", RegexOption.IGNORE_CASE)

    data class AppLaunchResult(
        val reply: String,
        val openedInstalledApp: Boolean,
        val openedPlayStoreSearch: Boolean,
        val blockedSensitive: Boolean,
        val targetName: String,
        val packageName: String = "",
    )

    data class LaunchVerifyResult(
        val verified: Boolean,
        val foregroundPackage: String,
        val messageHi: String,
    )

    data class WhatsAppDirectResult(
        val opened: Boolean,
        val directChatOpened: Boolean,
        val displayName: String,
        val packageName: String,
        val replyHi: String,
    )

    fun openWhatsAppChatDirect(
        context: Context,
        contactOrPhone: String,
        message: String = "",
    ): WhatsAppDirectResult {
        val title = UserPrefs.getUserTitle(context)
        val pm = context.packageManager
        val waPkg = when {
            pm.getLaunchIntentForPackage(WHATSAPP_PACKAGE) != null -> WHATSAPP_PACKAGE
            pm.getLaunchIntentForPackage("com.whatsapp.w4b") != null -> "com.whatsapp.w4b"
            else -> null
        } ?: return WhatsAppDirectResult(
            opened = false,
            directChatOpened = false,
            displayName = contactOrPhone,
            packageName = "",
            replyHi = "$title, फ़ोन में WhatsApp इंस्टॉल नहीं है।",
        )

        val cleanedTarget = contactOrPhone.trim()
        val rawDigits = cleanedTarget.replace(Regex("[\\s\\-()]"), "")
        val resolvedName: String
        val resolvedPhone: String?
        if (rawDigits.matches(Regex("^\\+?\\d{7,15}$"))) {
            resolvedName = cleanedTarget
            resolvedPhone = rawDigits
        } else {
            val match = if (ContactMatcher.hasReadContactsPermission(context)) {
                ContactMatcher.findBestMatch(context, cleanedTarget, forceRefreshIfMiss = true)
            } else {
                null
            }
            resolvedName = match?.displayName ?: cleanedTarget
            resolvedPhone = match?.number?.takeIf { it.isNotBlank() }
        }

        val waDigits = resolvedPhone?.filter { it.isDigit() }?.let { digits ->
            when {
                digits.length == 10 -> "91$digits"
                digits.length == 11 && digits.startsWith("0") -> "91${digits.drop(1)}"
                else -> digits
            }
        }.orEmpty()

        if (waDigits.length >= 7) {
            val uriBuilder = Uri.parse("https://api.whatsapp.com/send").buildUpon()
                .appendQueryParameter("phone", waDigits)
            if (message.isNotBlank()) {
                uriBuilder.appendQueryParameter("text", message.trim())
            }
            val directIntent = Intent(Intent.ACTION_VIEW, uriBuilder.build()).apply {
                setPackage(waPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            if (tryStartActivity(context, directIntent)) {
                return WhatsAppDirectResult(
                    opened = true,
                    directChatOpened = true,
                    displayName = resolvedName,
                    packageName = waPkg,
                    replyHi = "$title, WhatsApp पर $resolvedName की चैट खोल रहा हूँ।",
                )
            }
        }

        val fallbackLaunch = pm.getLaunchIntentForPackage(waPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openedFallback = fallbackLaunch != null && tryStartActivity(context, fallbackLaunch)
        return WhatsAppDirectResult(
            opened = openedFallback,
            directChatOpened = false,
            displayName = resolvedName,
            packageName = waPkg,
            replyHi = if (openedFallback) {
                "$title, कॉन्टैक्ट नंबर नहीं मिला इसलिए WhatsApp खोल रहा हूँ।"
            } else {
                "$title, WhatsApp खुल नहीं सका।"
            },
        )
    }

    suspend fun verifyAppLaunchInForeground(
        context: Context,
        expectedPackage: String,
        targetLabel: String,
        waitMs: Long = ScreenHelper.POST_ACTION_VERIFY_WAIT_MS,
    ): LaunchVerifyResult {
        val title = UserPrefs.getUserTitle(context)
        val liveCheck = DakshAccessibilityService.instance
        if (liveCheck == null) {
            return LaunchVerifyResult(
                verified = true,
                foregroundPackage = "",
                messageHi = "$targetLabel खोलने की रिक्वेस्ट भेज दी है $title।",
            )
        }
        val cleanExpected = expectedPackage.trim().lowercase()
        val pollStep = 200L
        val totalWait = (waitMs + 450L).coerceAtLeast(500L)
        var elapsed = 0L
        var fg = ""
        while (elapsed < totalWait) {
            delay(pollStep)
            elapsed += pollStep
            val svc = DakshAccessibilityService.instance ?: break
            fg = svc.getForegroundPackage().trim()
            if (fg.isNotBlank() && !isSelfOrLauncherPackage(context, fg)) {
                val resolvedLabel = targetLabel.ifBlank { ScreenHelper.friendlyScreenNameHi(fg) }
                ActiveSessionContext.setFollowUpApp(resolvedLabel, fg)
                if (cleanExpected.isBlank() || fg.equals(cleanExpected, ignoreCase = true) ||
                    fg.contains(cleanExpected.substringAfterLast('.'), ignoreCase = true)
                ) {
                    return LaunchVerifyResult(
                        verified = true,
                        foregroundPackage = fg,
                        messageHi = "$resolvedLabel खुल गया $title!",
                    )
                }
                // External app switched even if package differs slightly (e.g., Play Store / redirect)
                return LaunchVerifyResult(
                    verified = true,
                    foregroundPackage = fg,
                    messageHi = "${ScreenHelper.friendlyScreenNameHi(fg)} खुल गया $title!",
                )
            }
        }
        val finalFg = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty().ifBlank { fg }
        return LaunchVerifyResult(
            verified = false,
            foregroundPackage = finalFg,
            messageHi = ScreenHelper.buildExactStopMessageHi(
                userTitle = title,
                currentPackage = finalFg,
                expectedApp = targetLabel,
                lastFailedAction = targetLabel,
                lastErrorNote = if (cleanExpected.isNotBlank()) "Expected $cleanExpected not in foreground" else "",
            ),
        )
    }

    fun resolveKnownWebsiteUrl(rawTarget: String): String? {
        val trimmed = rawTarget.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        val cleaned = trimmed
            .replace(Regex("(?i)\\b(chrome|browser|website|site|webpage|web|open|kholo|khol|jao|per|par|mein|me|please|plz)\\b"), " ")
            .replace(Regex("(क्रोम|ब्राउज़र|ब्राउजर|वेबसाइट|साइट|खोलो|खोल|में|पर|जाओ|प्लीज)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return null

        val lowerClean = cleaned.lowercase()
        val knownSiteUrl = when {
            lowerClean.contains("myaadhaar") ||
                lowerClean.contains("uidai") ||
                lowerClean.contains("aadhaar") ||
                lowerClean.contains("aadhar") ||
                rawTarget.contains("आधार") -> "https://myaadhaar.uidai.gov.in"
            lowerClean.contains("aistudio") ||
                lowerClean.contains("ai studio") ||
                rawTarget.contains("एआई स्टूडियो") -> "https://aistudio.google.com"
            lowerClean.contains("digilocker") || rawTarget.contains("डिजिलॉकर") -> "https://www.digilocker.gov.in"
            lowerClean.contains("parivahan") || rawTarget.contains("परिवहन") -> "https://parivahan.gov.in"
            lowerClean.contains("irctc") || rawTarget.contains("आईआरसीटीसी") -> "https://www.irctc.co.in"
            else -> null
        }
        if (knownSiteUrl != null) return knownSiteUrl
        if (!lowerClean.contains(' ') && BARE_DOMAIN_REGEX.matches(lowerClean)) {
            return "https://$lowerClean"
        }
        return null
    }

    /**
     * Lists non-sensitive installed launcher app labels so the autonomous goal-to-tool planner
     * can pick from real apps installed on this device.
     */
    fun listInstalledAppNames(context: Context, maxCount: Int = 45): List<String> {
        val pm = context.packageManager
        val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(queryIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }
        val names = LinkedHashSet<String>()
        for (info in activities) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (DakshAccessibilityService.isBlockedFinancialPackage(pkg)) continue
            val label = try {
                info.loadLabel(pm).toString().trim()
            } catch (_: Exception) {
                ""
            }
            if (label.isNotEmpty() && !DakshAccessibilityService.isBlockedFinancialAppName(label)) {
                names.add(label)
            }
            if (names.size >= maxCount) break
        }
        return names.toList()
    }

    /**
     * Dynamically picks the best installed app for an action when the user did not name one.
     */
    fun pickBestAppForAction(context: Context, actionType: String): String {
        val pm = context.packageManager
        val candidates = when (actionType.uppercase()) {
            "VIDEO_CALL" -> listOf(
                "com.whatsapp",
                "com.whatsapp.w4b",
                "com.google.android.apps.tachyon", // Google Meet/Duo
                "com.google.android.apps.meetings",
                "org.telegram.messenger",
            )
            "VOICE_CALL" -> listOf(
                "com.whatsapp",
                "com.whatsapp.w4b",
                "org.telegram.messenger",
                "com.google.android.dialer",
            )
            "READ_MESSAGE", "SEND_MESSAGE" -> listOf(
                "com.whatsapp",
                "com.whatsapp.w4b",
                "com.google.android.apps.messaging",
                "org.telegram.messenger",
                "com.instagram.android",
            )
            else -> emptyList()
        }
        for (pkg in candidates) {
            if (DakshAccessibilityService.isBlockedFinancialPackage(pkg)) continue
            val launch = try {
                pm.getLaunchIntentForPackage(pkg)
            } catch (_: Exception) {
                null
            }
            if (launch != null) {
                val label = try {
                    val appInfo = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(appInfo).toString().trim()
                } catch (_: Exception) {
                    ""
                }
                if (label.isNotBlank()) return label
            }
        }
        return when (actionType.uppercase()) {
            "VIDEO_CALL", "READ_MESSAGE", "SEND_MESSAGE" -> "WhatsApp"
            else -> ""
        }
    }

    fun isOpenSiteOnlyIntent(userPrompt: String): Boolean {
        val lower = userPrompt.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)
        val hasActionVerb = Regex(
            "\\b(search|find|click|type|write|login|sign in|create|build|copy|paste|download|check|play|order|buy|add to cart|prompt|run|generate|send|scroll|dhundo|khojo|likho|banao|chalao|chalaw|dekho|kharedo|batao)\\b",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(latin) ||
            Regex("(सर्च|ढूंढ|खोज|क्लिक|टाइप|लिख|लॉगिन|बना|कॉपी|पेस्ट|डाउनलोड|चेक|प्ले|चला|ऑर्डर|खरीद|प्रॉम्प्ट|भेज|स्क्रॉल)").containsMatchIn(lower)
        return !hasActionVerb
    }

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
            LocalCommandParser.ACTION_DISMISS_ALARM,
            LocalCommandParser.ACTION_SET_TIMER,
            LocalCommandParser.ACTION_DISMISS_TIMER,
            LocalCommandParser.ACTION_SET_REMINDER,
            LocalCommandParser.ACTION_YOUTUBE_SEARCH,
            LocalCommandParser.ACTION_GMAIL,
            LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
            LocalCommandParser.ACTION_WHATSAPP_SHARE_DOWNLOAD,
            LocalCommandParser.ACTION_TAKE_SELFIE,
            LocalCommandParser.ACTION_TAKE_PHOTO,
            -> true
            else -> false
        }
    }

    fun isFollowUpEligibleAction(actionName: String): Boolean {
        return when (actionName.trim().uppercase()) {
            LocalCommandParser.ACTION_OPEN_APP,
            LocalCommandParser.ACTION_YOUTUBE_SEARCH,
            LocalCommandParser.ACTION_YOUTUBE_COMMENT,
            LocalCommandParser.ACTION_GMAIL,
            LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
            LocalCommandParser.ACTION_WHATSAPP_TYPE_SEND,
            LocalCommandParser.ACTION_IN_APP_SCROLL,
            LocalCommandParser.ACTION_IN_APP_SEARCH,
            LocalCommandParser.ACTION_IN_APP_CLICK_FIRST,
            LocalCommandParser.ACTION_IN_APP_CLICK_TARGET,
            LocalCommandParser.ACTION_MEDIA_PAUSE,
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
            LocalCommandParser.ACTION_WHATSAPP_SHARE_DOWNLOAD -> return handleWhatsAppShareDownload(
                context = context,
                rawPrompt = userPrompt,
                fallbackRecipient = target,
                onAsyncReply = onAsyncReply,
            )
            LocalCommandParser.ACTION_WHATSAPP_TYPE_SEND -> return handleWhatsAppInAppTypeSend(
                message = target,
                onAsyncReply = onAsyncReply,
            )
            LocalCommandParser.ACTION_IN_APP_SCROLL -> handleInAppScroll(context, target)
            LocalCommandParser.ACTION_MEDIA_PAUSE -> handleMediaPauseOnCurrentScreen(context)
            LocalCommandParser.ACTION_IN_APP_CLICK_FIRST -> return handleInAppClickFirst(
                userPrompt = userPrompt,
                ordinalTarget = target,
                onAsyncReply = onAsyncReply,
                onFallbackToTaskLoop = onFallbackToTaskLoop,
            )
            LocalCommandParser.ACTION_IN_APP_CLICK_TARGET -> return handleInAppClickTarget(
                rawTarget = target,
                userPrompt = userPrompt,
                onFallbackToTaskLoop = onFallbackToTaskLoop,
            )
            LocalCommandParser.ACTION_YOUTUBE_COMMENT -> return handleYouTubeComment(
                commentText = target,
                onAsyncReply = onAsyncReply,
            )
            LocalCommandParser.ACTION_GMAIL -> handleGmail(context, target, action.replyHi)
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
            LocalCommandParser.ACTION_BRIGHTNESS_UP -> adjustBrightness(context, BrightnessCommand.UP)
            LocalCommandParser.ACTION_BRIGHTNESS_DOWN -> adjustBrightness(context, BrightnessCommand.DOWN)
            LocalCommandParser.ACTION_BRIGHTNESS_MAX -> adjustBrightness(context, BrightnessCommand.MAX)
            LocalCommandParser.ACTION_BRIGHTNESS_LOW -> adjustBrightness(context, BrightnessCommand.LOW)
            LocalCommandParser.ACTION_OPEN_SETTINGS -> openSettingsPanel(context, target)
            LocalCommandParser.ACTION_GLOBAL_ACTION -> performAccessibilityGlobal(target)
            LocalCommandParser.ACTION_SET_ALARM -> handleSetAlarm(context, target)
            LocalCommandParser.ACTION_DISMISS_ALARM -> handleDismissAlarm(context)
            LocalCommandParser.ACTION_SET_TIMER -> handleSetTimer(context, target)
            LocalCommandParser.ACTION_DISMISS_TIMER -> handleDismissTimer(context)
            LocalCommandParser.ACTION_SET_REMINDER -> handleSetReminder(context, target)
            LocalCommandParser.ACTION_READ_NOTIFICATIONS -> handleReadNotifications(context)
            LocalCommandParser.ACTION_TAKE_SELFIE -> return handleCameraCaptureAsync(
                context = context,
                useFrontCamera = true,
                onAsyncReply = onAsyncReply,
            )
            LocalCommandParser.ACTION_TAKE_PHOTO -> return handleCameraCaptureAsync(
                context = context,
                useFrontCamera = false,
                onAsyncReply = onAsyncReply,
            )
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

    fun handleCameraCaptureAsync(
        context: Context,
        useFrontCamera: Boolean,
        onAsyncReply: ((String) -> Unit)? = null,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle(context)
        val opened = openCameraIntent(context, useFrontCamera = useFrontCamera)
        if (!opened) {
            return ExecutionResult(
                reply = "$title, कैमरा ऐप खुल नहीं सका। कृपया मैन्युअली कैमरा खोल लीजिए।",
                awaitingAsyncReply = false,
            )
        }
        val poseLine = "अच्छा सा पोज़ दे दीजिए, $title—अभी खींच रहा हूँ!"
        if (onAsyncReply == null) {
            return ExecutionResult(
                reply = "$poseLine कैमरा खुल गया है — अगर ज़रूरत हो तो शटर बटन दबा दीजिए।",
                awaitingAsyncReply = false,
            )
        }
        helperScope.launch {
            try {
                kotlinx.coroutines.delay(2000L)
                val svc = DakshAccessibilityService.instance
                var clicked = false
                if (svc != null) {
                    repeat(3) {
                        if (!clicked) {
                            clicked = svc.tryClickCameraShutterButton()
                            if (!clicked) kotlinx.coroutines.delay(350L)
                        }
                    }
                }
                val resultMsg = if (clicked) {
                    if (useFrontCamera) {
                        "बढ़िया सेल्फी खींच दी, $title!"
                    } else {
                        "फ़ोटो खींच दी, $title!"
                    }
                } else {
                    "कैमरा खुल गया है, $title—इस कैमरा ऐप में शटर बटन अपने आप नहीं मिला, कृपया एक बार खुद टैप कर दीजिए।"
                }
                mainHandler.post { onAsyncReply(resultMsg) }
            } catch (_: Exception) {
                mainHandler.post {
                    onAsyncReply("कैमरा खुल गया है, $title—कृपया शटर बटन खुद दबा दीजिए।")
                }
            }
        }
        return ExecutionResult(
            reply = poseLine,
            awaitingAsyncReply = true,
        )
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
                    val contactRes = resolveContactOrDisambiguate(
                        context = context,
                        rawQuery = cleanContact,
                        actionKind = PendingTaskManager.ACTION_KIND_WHATSAPP_SEND,
                        messageText = cleanMessage,
                    )
                    if (contactRes.promptReply != null) {
                        return ExecutionResult(contactRes.promptReply)
                    }
                    val match = contactRes.match ?: return ExecutionResult("$title, \"$cleanContact\" नाम से कोई कॉन्टैक्ट नहीं मिला।")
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

    fun executeWhatsAppVideoCallDirect(
        context: Context,
        contact: String,
        phone: String = "",
        dynamicSay: String = "",
        onAsyncReply: ((String) -> Unit)? = null,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle(context)
        val cleanContact = contact.trim()
        val cleanPhone = phone.filter { it.isDigit() }
        val (resolvedDigits, displayName) = when {
            cleanPhone.length >= 7 -> normalizeIndianWhatsAppDigits(cleanPhone) to (cleanContact.ifBlank { cleanPhone.takeLast(10) })
            cleanContact.isNotBlank() -> {
                val digitsInContact = PendingTaskManager.extractPhoneDigits(cleanContact)
                if (digitsInContact != null) {
                    digitsInContact to cleanContact
                } else {
                    val res = resolveContactOrDisambiguate(
                        context = context,
                        rawQuery = cleanContact,
                        actionKind = PendingTaskManager.ACTION_KIND_WHATSAPP_VIDEO,
                    )
                    if (res.promptReply != null) {
                        return ExecutionResult(res.promptReply)
                    }
                    val match = res.match ?: return ExecutionResult("$title, \"$cleanContact\" नाम से कोई कॉन्टैक्ट नहीं मिला।")
                    normalizeIndianWhatsAppDigits(match.number) to match.displayName
                }
            }
            else -> return ExecutionResult("$title, वीडियो कॉल के लिए नाम या नंबर बता दीजिए।")
        }

        val waDirect = openWhatsAppChatDirect(context, resolvedDigits)
        if (!waDirect.opened) {
            return ExecutionResult(
                executeVideoOrAudioDialerFallback(context, resolvedDigits, preferVideo = true, dynamicSay = dynamicSay),
            )
        }
        val spoken = dynamicSay.ifBlank { "$title, $displayName को WhatsApp वीडियो कॉल लगा रहा हूँ।" }
        if (onAsyncReply != null && waDirect.directChatOpened) {
            helperScope.launch {
                kotlinx.coroutines.delay(750L)
                var clicked = false
                repeat(5) {
                    if (!clicked) {
                        val svc = DakshAccessibilityService.instance
                        if (svc != null && svc.isWhatsAppOpen()) {
                            // Refresh screen node index first so findActionCallButton sees the live toolbar
                            svc.extractStructuredSnapshot()
                            val videoBtnIdx = svc.findActionCallButton(isVideo = true)
                            if (videoBtnIdx != null) {
                                clicked = svc.clickNodeSafe(videoBtnIdx) == DakshAccessibilityService.RESULT_CLICKED
                            }
                            if (!clicked) {
                                clicked = svc.clickTargetByTextOrDescription("Video call") == DakshAccessibilityService.RESULT_CLICKED ||
                                    svc.clickTargetByTextOrDescription("वीडियो कॉल") == DakshAccessibilityService.RESULT_CLICKED
                            }
                        }
                        if (!clicked) kotlinx.coroutines.delay(500L)
                    }
                }
                if (!clicked) {
                    mainHandler.post {
                        onAsyncReply("$title, $displayName की चैट खोल दी है — ऊपर वीडियो कॉल आइकन टैप कर दीजिए।")
                    }
                }
            }
            return ExecutionResult(reply = spoken, awaitingAsyncReply = true)
        }
        return ExecutionResult(reply = spoken)
    }

    fun executeYouTubeFromAi(
        context: Context,
        query: String,
        autoplay: Boolean,
        dynamicSay: String,
        userPrompt: String = "",
        onAsyncReply: ((String) -> Unit)? = null,
    ): ExecutionResult {
        val rawForParse = userPrompt.ifBlank { query }
        val parsed = QueryCleaner.parseYouTubeCommand(rawForParse)
        val cleanFromAi = QueryCleaner.cleanYouTubeQuery(query.trim())
        val cleanQuery = when {
            cleanFromAi.isNotBlank() && cleanFromAi.split(Regex("\\s+")).size <= 7 -> cleanFromAi
            parsed.searchQuery.isNotBlank() -> parsed.searchQuery
            else -> cleanFromAi.ifBlank { query.trim() }
        }
        val preferChannelLatest = parsed.preferChannelLatest
        val resultOrdinal = parsed.targetIndex
        // Respect explicit askAfterSearch ("पूछ लेना" / search-only) even if AI guessed autoplay=true
        val wantsAuto = if (parsed.askAfterSearch) {
            false
        } else {
            autoplay || parsed.autoPlay || preferChannelLatest
        }
        return launchYouTubeUriAndOptionallyPlay(
            context = context,
            cleanQuery = cleanQuery,
            wantsAutoPlay = wantsAuto,
            preferChannelLatest = preferChannelLatest,
            resultOrdinal = resultOrdinal,
            defaultReply = if (!wantsAuto) {
                QueryCleaner.SEARCH_FOLLOW_UP_HI
            } else {
                dynamicSay.ifBlank {
                    when {
                        preferChannelLatest && cleanQuery.isNotEmpty() -> "YouTube पर $cleanQuery का लेटेस्ट वीडियो खोल रहा हूँ।"
                        cleanQuery.isNotEmpty() -> "YouTube पर $cleanQuery खोल रहा हूँ।"
                        else -> "YouTube खोल रहा हूँ।"
                    }
                }
            },
            onAsyncReply = onAsyncReply,
            invokeAsyncCallback = false,
            initialAsyncSay = if (wantsAuto) dynamicSay else "",
        )
    }

    fun executeOpenAppFromAi(context: Context, appName: String, dynamicSay: String): String {
        val base = handleDynamicAppLaunch(context, appName)
        val claimsAlreadyOpened = dynamicSay.contains("खोल दिया") || dynamicSay.contains("खुल गया")
        return if (dynamicSay.isNotBlank() &&
            !claimsAlreadyOpened &&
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

    /**
     * Direct Contacts / Phone Dialer fallback supporting both audio and video calls
     * (when supported by the device's default dialer).
     */
    fun executeVideoOrAudioDialerFallback(
        context: Context,
        target: String,
        preferVideo: Boolean,
        dynamicSay: String = "",
    ): String {
        val title = UserPrefs.getUserTitle(context)
        if (target.isBlank()) {
            return if (preferVideo) {
                "$title, वीडियो कॉल के लिए कॉन्टैक्ट नाम या नंबर साफ़ नहीं मिला।"
            } else {
                "$title, कॉल करने के लिए नंबर या नाम नहीं मिला।"
            }
        }
        val rawExtractedNumber = ContactMatcher.extractRawPhoneNumber(target)
        val displayLabel: String
        val phoneNumber: String
        if (rawExtractedNumber != null) {
            phoneNumber = rawExtractedNumber
            displayLabel = rawExtractedNumber
        } else {
            val hasContactsPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasContactsPerm) {
                return "$title, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें।"
            }
            val res = resolveContactOrDisambiguate(
                context = context,
                rawQuery = target,
                actionKind = if (preferVideo) PendingTaskManager.ACTION_KIND_WHATSAPP_VIDEO else PendingTaskManager.ACTION_KIND_CALL,
            )
            if (res.promptReply != null) return res.promptReply
            val top = res.match ?: return "$title, \"$target\" नाम का कोई नंबर कॉन्टैक्ट्स में नहीं मिला।"
            phoneNumber = top.number
            displayLabel = top.displayName
        }

        val telUri = Uri.parse("tel:${Uri.encode(phoneNumber)}")
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCallPerm) {
            val callIntent = Intent(Intent.ACTION_CALL, telUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (preferVideo) {
                    putExtra(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, VideoProfile.STATE_BIDIRECTIONAL)
                }
            }
            if (tryStartActivity(context, callIntent)) {
                return dynamicSay.ifBlank {
                    if (preferVideo) {
                        "$displayLabel को वीडियो कॉल लगा रहा हूँ।"
                    } else {
                        "$displayLabel को कॉल लगा रहा हूँ।"
                    }
                }
            }
        }
        val dialIntent = Intent(Intent.ACTION_DIAL, telUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, dialIntent)) {
            "$displayLabel का नंबर डायलर में खोल दिया है।"
        } else {
            "$title, $displayLabel को कॉल शुरू नहीं हो सकी। कृपया SIM या CALL_PHONE अनुमति जांचें।"
        }
    }

    /**
     * Launches the device camera app directly, preferring front camera for selfies.
     */
    fun openCameraIntent(context: Context, useFrontCamera: Boolean): Boolean {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (useFrontCamera) {
                putExtra("android.intent.extras.CAMERA_FACING", 1)
                putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                putExtra("camerafacing", "front")
                putExtra("previous_mode", "front")
            }
        }
        if (tryStartActivity(context, intent)) return true
        val fallback = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (useFrontCamera) {
                putExtra("android.intent.extras.CAMERA_FACING", 1)
                putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
            }
        }
        return tryStartActivity(context, fallback)
    }

    fun executeChromeFromAi(context: Context, query: String, dynamicSay: String): String {
        UserPrefs.init(context)
        return handleChrome(context, query, dynamicSay)
    }

    private fun handleDynamicAppLaunch(context: Context, rawTarget: String): String =
        launchAppOrPlayStore(context, rawTarget).reply

    fun launchCachedWorkflow(context: Context, workflow: CachedWorkflow): AppLaunchResult {
        val title = UserPrefs.getUserTitle(context)
        if (workflow.actionType != WorkflowMemoryStore.ACTION_OPEN_PACKAGE) {
            return AppLaunchResult("", false, false, false, "")
        }
        if (DakshAccessibilityService.isBlockedFinancialPackage(workflow.packageOrTarget) ||
            DakshAccessibilityService.isBlockedFinancialAppName(workflow.appLabel)
        ) {
            return AppLaunchResult(
                reply = "$title, सुरक्षा के लिए UPI या बैंकिंग ऐप (${workflow.appLabel}) में मैं ऑटोमेशन नहीं करता। कृपया इसे खुद खोलकर इस्तेमाल करें।",
                openedInstalledApp = false,
                openedPlayStoreSearch = false,
                blockedSensitive = true,
                targetName = workflow.appLabel,
            )
        }
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(workflow.packageOrTarget)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent != null && tryStartActivity(context, launchIntent)) {
            AppLaunchResult(
                reply = "${workflow.appLabel} खोल रहा हूँ $title...",
                openedInstalledApp = true,
                openedPlayStoreSearch = false,
                blockedSensitive = false,
                targetName = workflow.appLabel,
                packageName = workflow.packageOrTarget,
            )
        } else {
            AppLaunchResult("", false, false, false, "")
        }
    }

    fun recordWorkflowAlias(context: Context, userPhrase: String, appName: String) {
        if (!WorkflowMemoryStore.isSimpleLaunchUtterance(userPhrase)) return
        val resolved = findInstalledApp(context.packageManager, appName) ?: return
        WorkflowMemoryStore.recordAppLaunch(
            context = context,
            userPhrase = userPhrase,
            packageName = resolved.packageName,
            appLabel = resolved.label,
        )
    }

    fun launchAppOrPlayStore(context: Context, rawTarget: String): AppLaunchResult {
        val trimmedTarget = rawTarget.trim()
        if (trimmedTarget.startsWith(LocalCommandParser.PLAY_STORE_SEARCH_PREFIX, ignoreCase = true)) {
            val directQuery = trimmedTarget.substring(LocalCommandParser.PLAY_STORE_SEARCH_PREFIX.length).trim()
            return openPlayStoreSearch(context, directQuery)
        }

        val title = UserPrefs.getUserTitle(context)
        val normalizedTarget = LocalCommandParser.normalizeHindiSttTypos(trimmedTarget)
        val cleaned = LocalCommandParser.stripStopWords(normalizedTarget).ifBlank { normalizedTarget.trim() }
        if (cleaned.isBlank()) {
            return AppLaunchResult(
                reply = "$title, कौन सा ऐप खोलना है, साफ़ नहीं मिला।",
                openedInstalledApp = false,
                openedPlayStoreSearch = false,
                blockedSensitive = false,
                targetName = "",
            )
        }

        if (DakshAccessibilityService.isBlockedFinancialAppName(cleaned)) {
            return AppLaunchResult(
                reply = "$title, सुरक्षा के लिए UPI या बैंकिंग ऐप ($cleaned) में मैं ऑटोमेशन नहीं करता। कृपया इसे खुद खोलकर इस्तेमाल करें।",
                openedInstalledApp = false,
                openedPlayStoreSearch = false,
                blockedSensitive = true,
                targetName = cleaned,
            )
        }

        val normCleaned = LocalCommandParser.normalizeName(LocalCommandParser.normalizeHindiSttTypos(cleaned))
        val isAiStudioRequest = normCleaned == "aistudio" ||
            normCleaned == "googleaistudio" ||
            (cleaned.contains("ai studio", ignoreCase = true)) ||
            (cleaned.contains("एआई स्टूडियो"))
        if (isAiStudioRequest) {
            val aiStudioApp = findInstalledApp(context.packageManager, cleaned)
                ?.takeUnless {
                    it.packageName.equals("com.google.android.apps.youtube.creator", ignoreCase = true) ||
                        it.label.contains("yt studio", ignoreCase = true) ||
                        it.label.contains("youtube studio", ignoreCase = true)
                }
            if (aiStudioApp != null) {
                val launch = context.packageManager.getLaunchIntentForPackage(aiStudioApp.packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launch != null && tryStartActivity(context, launch)) {
                    return AppLaunchResult(
                        reply = "${aiStudioApp.label} खोल रहा हूँ $title...",
                        openedInstalledApp = true,
                        openedPlayStoreSearch = false,
                        blockedSensitive = false,
                        targetName = aiStudioApp.label,
                        packageName = aiStudioApp.packageName,
                    )
                }
            }
            val urlIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                setPackage("com.android.chrome")
            }
            val openedChrome = tryStartActivity(context, urlIntent)
            if (!openedChrome) {
                val genericIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                tryStartActivity(context, genericIntent)
            }
            return AppLaunchResult(
                reply = "Google AI Studio (aistudio.google.com) Chrome में खोल रहा हूँ।",
                openedInstalledApp = false,
                openedPlayStoreSearch = false,
                blockedSensitive = false,
                targetName = "Google AI Studio",
                packageName = if (openedChrome) "com.android.chrome" else "",
            )
        }

        val pm = context.packageManager
        val resolved = findInstalledApp(pm, cleaned)
        if (resolved != null) {
            if (DakshAccessibilityService.isBlockedFinancialPackage(resolved.packageName) ||
                DakshAccessibilityService.isBlockedFinancialAppName(resolved.label)
            ) {
                return AppLaunchResult(
                    reply = "$title, सुरक्षा के लिए UPI या बैंकिंग ऐप (${resolved.label}) में मैं ऑटोमेशन नहीं करता। कृपया इसे खुद खोलकर इस्तेमाल करें।",
                    openedInstalledApp = false,
                    openedPlayStoreSearch = false,
                    blockedSensitive = true,
                    targetName = resolved.label,
                )
            }

            val launchIntent = pm.getLaunchIntentForPackage(resolved.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return if (launchIntent != null && tryStartActivity(context, launchIntent)) {
                WorkflowMemoryStore.recordAppLaunch(
                    context = context,
                    userPhrase = rawTarget,
                    packageName = resolved.packageName,
                    appLabel = resolved.label,
                )
                AppLaunchResult(
                    reply = "${resolved.label} खोल रहा हूँ $title...",
                    openedInstalledApp = true,
                    openedPlayStoreSearch = false,
                    blockedSensitive = false,
                    targetName = resolved.label,
                    packageName = resolved.packageName,
                )
            } else {
                AppLaunchResult(
                    reply = "$title, $cleaned खुल नहीं सका।",
                    openedInstalledApp = false,
                    openedPlayStoreSearch = false,
                    blockedSensitive = false,
                    targetName = cleaned,
                )
            }
        }

        return openPlayStoreSearch(context, cleaned)
    }

    fun openPlayStoreSearch(context: Context, rawQuery: String): AppLaunchResult {
        val title = UserPrefs.getUserTitle(context)
        val cleanQuery = LocalCommandParser.stripPlayStoreNoiseWords(rawQuery)
            .ifBlank { rawQuery.trim() }
        if (cleanQuery.isBlank()) {
            val directStore = context.packageManager
                .getLaunchIntentForPackage(PLAY_STORE_PACKAGE)
                ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            val openedDirect = directStore != null && tryStartActivity(context, directStore)
            return AppLaunchResult(
                reply = if (openedDirect) {
                    "$title, Google Play Store खोल रहा हूँ।"
                } else {
                    "$title, Google Play Store नहीं खुल सका।"
                },
                openedInstalledApp = false,
                openedPlayStoreSearch = openedDirect,
                blockedSensitive = false,
                targetName = "Google Play Store",
                packageName = if (openedDirect) PLAY_STORE_PACKAGE else "",
            )
        }

        val encodedQuery = Uri.encode(cleanQuery)
        val playStoreIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/search?q=$encodedQuery&c=apps"),
        ).apply {
            setPackage(PLAY_STORE_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openedStore = tryStartActivity(context, playStoreIntent)
        return if (openedStore) {
            AppLaunchResult(
                reply = "$title, Google Play Store पर $cleanQuery खोज रहा हूँ।",
                openedInstalledApp = false,
                openedPlayStoreSearch = true,
                blockedSensitive = false,
                targetName = cleanQuery,
                packageName = PLAY_STORE_PACKAGE,
            )
        } else {
            AppLaunchResult(
                reply = "$title, Google Play Store पर $cleanQuery नहीं खुल सका।",
                openedInstalledApp = false,
                openedPlayStoreSearch = false,
                blockedSensitive = false,
                targetName = cleanQuery,
            )
        }
    }

    private const val PLAY_STORE_PACKAGE = "com.android.vending"

    private val KNOWN_APP_PACKAGES = mapOf(
        "meesho" to listOf("com.meesho.supply"),
        "youtube" to listOf("com.google.android.youtube"),
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatsappbusiness" to listOf("com.whatsapp.w4b"),
        "chrome" to listOf("com.android.chrome"),
        "flipkart" to listOf("com.flipkart.android"),
        "amazon" to listOf("in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping"),
        "myntra" to listOf("com.myntra.android"),
        "ajio" to listOf("com.ril.ajio"),
        "nykaa" to listOf("com.fsn.nds"),
        "snapdeal" to listOf("com.snapdeal.main"),
        "jiomart" to listOf("com.jpl.jiomart"),
        "instagram" to listOf("com.instagram.android"),
        "facebook" to listOf("com.facebook.katana"),
        "telegram" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        "spotify" to listOf("com.spotify.music"),
        "netflix" to listOf("com.netflix.mediaclient"),
        "hotstar" to listOf("in.startv.hotstar"),
        "zomato" to listOf("com.application.zomato"),
        "swiggy" to listOf("in.swiggy.android"),
        "zepto" to listOf("com.zeptoconsumerapp"),
        "blinkit" to listOf("com.grofers.customerapp"),
        "maps" to listOf("com.google.android.apps.maps"),
        "gmail" to listOf("com.google.android.gm"),
        "drive" to listOf("com.google.android.apps.docs"),
        "ola" to listOf("com.olacabs.customer"),
        "uber" to listOf("com.ubercab"),
        "rapido" to listOf("com.rapido.passenger"),
        "gemini" to listOf("com.google.android.apps.bard"),
        "aistudio" to listOf("com.google.aistudio"),
        "settings" to listOf("com.android.settings"),
    )

    private fun findInstalledApp(pm: PackageManager, rawQuery: String): ResolvedApp? {
        val normalizedQuery = LocalCommandParser.normalizeHindiSttTypos(rawQuery)
        val targetNorm = LocalCommandParser.normalizeName(normalizedQuery)
        if (targetNorm.isEmpty()) return null

        // 0. Direct explicit PackageManager launch-intent resolution for known apps
        KNOWN_APP_PACKAGES[targetNorm]?.forEach { pkg ->
            val launch = try { pm.getLaunchIntentForPackage(pkg) } catch (_: Exception) { null }
            if (launch != null) {
                val appLabel = try {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().trim()
                } catch (_: Exception) {
                    ""
                }.ifBlank {
                    LocalCommandParser.getDisplayNameForApp(targetNorm).ifBlank { targetNorm }
                }
                return ResolvedApp(
                    label = appLabel,
                    packageName = pkg,
                    labelNorm = LocalCommandParser.normalizeName(appLabel),
                    pkgTailNorm = LocalCommandParser.normalizeName(pkg.substringAfterLast('.')),
                )
            }
        }

        val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(queryIntent, 0)
            }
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

        val isAiStudioQuery = targetNorm == "aistudio" || targetNorm == "googleaistudio" || targetNorm.contains("aistudio")
        val candidateApps = if (isAiStudioQuery) {
            installedApps.filterNot {
                it.packageName.equals("com.google.android.apps.youtube.creator", ignoreCase = true) ||
                    it.labelNorm.contains("ytstudio") ||
                    it.labelNorm.contains("youtubestudio")
            }
        } else {
            installedApps
        }

        // 1. Exact match on normalized app label or package tail
        candidateApps.firstOrNull {
            it.labelNorm == targetNorm || it.pkgTailNorm == targetNorm
        }?.let { return it }

        // 2. Contains match
        candidateApps.firstOrNull {
            (it.labelNorm.isNotEmpty() && (it.labelNorm.contains(targetNorm) || targetNorm.contains(it.labelNorm))) ||
                (it.pkgTailNorm.length >= 3 && it.pkgTailNorm.contains(targetNorm))
        }?.let { return it }

        // 3. Fuzzy prefix match (min 3 characters)
        if (targetNorm.length >= 3) {
            val prefix3 = targetNorm.take(3)
            candidateApps.firstOrNull {
                it.labelNorm.startsWith(prefix3) || it.pkgTailNorm.startsWith(prefix3)
            }?.let { return it }
        }

        // 4. Offline edit-distance fuzzy match for slight STT typos
        if (targetNorm.length >= 4) {
            val maxDist = if (targetNorm.length >= 7) 2 else 1
            candidateApps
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

    private fun adjustBrightness(context: Context, command: BrightnessCommand): String {
        val title = UserPrefs.getUserTitle(context)
        val canWrite = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(context)
        if (!canWrite) {
            val displayIntent = Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return if (tryStartActivity(context, displayIntent)) {
                "जी $title, ब्राइटनेस सेटिंग्स खोल दी है। सीधे बदलने के लिए Write Settings अनुमति चालू करें।"
            } else {
                "$title, डिस्प्ले सेटिंग्स खुल नहीं सकीं।"
            }
        }
        return try {
            val resolver = context.contentResolver
            Settings.System.putInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            val current = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            val updated = when (command) {
                BrightnessCommand.UP -> (current + 51).coerceIn(10, 255)
                BrightnessCommand.DOWN -> (current - 51).coerceIn(10, 255)
                BrightnessCommand.MAX -> 255
                BrightnessCommand.LOW -> 20
            }
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, updated)
            val pct = (updated * 100 / 255).coerceIn(1, 100)
            "जी $title, ब्राइटनेस $pct% कर दी है।"
        } catch (_: Exception) {
            openSettingsPanel(context, "DISPLAY")
        }
    }

    private fun handleDismissAlarm(context: Context): String {
        val title = UserPrefs.getUserTitle(context)
        val dismissIntent = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, dismissIntent)) {
            return "जी $title, अलार्म बंद करने के लिए क्लॉक खोल दिया।"
        }
        val showIntent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, showIntent)) {
            "जी $title, अलार्म लिस्ट खोल दी है।"
        } else {
            "$title, इस फ़ोन पर अलार्म ऐप नहीं मिला।"
        }
    }

    private fun handleDismissTimer(context: Context): String {
        val title = UserPrefs.getUserTitle(context)
        val dismissIntent = Intent(AlarmClock.ACTION_DISMISS_TIMER).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, dismissIntent)) {
            return "जी $title, टाइमर बंद करने के लिए क्लॉक खोल दिया।"
        }
        val showIntent = Intent(AlarmClock.ACTION_SHOW_TIMERS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, showIntent)) {
            "जी $title, टाइमर लिस्ट खोल दी है।"
        } else {
            "$title, इस फ़ोन पर टाइमर ऐप नहीं मिला।"
        }
    }

    private fun handleSetReminder(context: Context, target: String): String {
        val title = UserPrefs.getUserTitle(context)
        val parts = target.split(LocalCommandParser.REMINDER_SEPARATOR, limit = 2)
        val reminderTitle = parts.getOrNull(0)?.trim().orEmpty().ifBlank { "रिमाइंडर" }
        val startMs = parts.getOrNull(1)?.toLongOrNull() ?: (System.currentTimeMillis() + 3_600_000L)
        val endMs = startMs + 1_800_000L

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, reminderTitle)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, intent)) {
            "जी $title, \"$reminderTitle\" के लिए रिमाइंडर कैलेंडर में खोल दिया है।"
        } else {
            "$title, इस फ़ोन पर कैलेंडर ऐप नहीं मिला।"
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
        val trimmed = rawTranscript.trim()
        if (trimmed.isEmpty()) return null
        val title = UserPrefs.getUserTitle(context)

        if (PendingTaskManager.looksLikeCancel(trimmed)) {
            PendingTaskManager.clear()
            return ExecutionResult("ठीक है $title, यह काम कैंसल कर दिया।")
        }

        if (pending.type == PendingTaskManager.TYPE_CONTACT_DISAMBIGUATION && pending.candidates.isNotEmpty()) {
            val chosen = PendingTaskManager.resolveCandidateFromReply(trimmed, pending.candidates) ?: return null
            PendingTaskManager.clear()
            return when (pending.actionKind) {
                PendingTaskManager.ACTION_KIND_CALL ->
                    ExecutionResult(handleCall(context, chosen.number, "${chosen.displayName} को कॉल लगा रहा हूँ।"))
                PendingTaskManager.ACTION_KIND_WHATSAPP_VIDEO ->
                    executeWhatsAppVideoCallDirect(
                        context = context,
                        contact = chosen.displayName,
                        phone = chosen.number,
                        onAsyncReply = onAsyncReply,
                    )
                else -> launchWhatsAppAndAutoSend(
                    context = context,
                    normalizedDigits = normalizeIndianWhatsAppDigits(chosen.number),
                    displayName = chosen.displayName,
                    message = pending.messageText,
                    onAsyncReply = onAsyncReply,
                )
            }
        }

        if (pending.type != PendingTaskManager.TYPE_WHATSAPP_SEND) return null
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
            val contactRes = resolveContactOrDisambiguate(
                context = context,
                rawQuery = recipientRaw,
                actionKind = PendingTaskManager.ACTION_KIND_WHATSAPP_SEND,
                messageText = localComposedMsg,
            )
            if (contactRes.promptReply != null) {
                return ExecutionResult(contactRes.promptReply)
            }
            val match = contactRes.match ?: return ExecutionResult("$title, इस नाम से कोई कॉन्टैक्ट नहीं मिला। कृपया सही नाम या नंबर बता दीजिए।")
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
            return ExecutionResult("$title, व्हाट्सएप खोलने की रिक्वेस्ट भेजी है। ऑटो-सेंड के लिए Settings में Accessibility Service चालू करें।")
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
        return ExecutionResult(dynamicSay.ifBlank { "$displayName को व्हाट्सएप मैसेज भेज रहा हूँ।" })
    }

    private fun handleWhatsAppShareDownload(
        context: Context,
        rawPrompt: String,
        fallbackRecipient: String,
        onAsyncReply: ((String) -> Unit)?,
    ): ExecutionResult {
        val appCtx = context.applicationContext
        val title = UserPrefs.getUserTitle(appCtx)
        val parsed = DownloadsShareHelper.parseShareRequest(rawPrompt)
            ?: DownloadsShareHelper.ParsedDownloadShareRequest(
                recipientHint = fallbackRecipient.trim(),
                fileKind = DownloadsShareHelper.ShareFileKind.ANY,
                filenameKeywords = emptyList(),
            )
        helperScope.launch {
            val outcome = DownloadsShareHelper.prepareAndShareOnWhatsApp(appCtx, parsed)
            mainHandler.post {
                if (outcome.launched) {
                    com.daksh.assistant.ui.FloatingDakshService.showTaskCompletedPill()
                } else {
                    com.daksh.assistant.ui.FloatingDakshService.hideStatusPill()
                }
                onAsyncReply?.invoke(outcome.replyHi)
            }
        }
        return ExecutionResult(
            reply = if (parsed.recipientHint.isNotBlank()) {
                "डाउनलोड फ़ाइल निकालकर ${parsed.recipientHint} के लिए WhatsApp पर तैयार कर रहा हूँ।"
            } else {
                "डाउनलोड फ़ाइल निकालकर WhatsApp पर तैयार कर रहा हूँ।"
            },
            awaitingAsyncReply = true,
        )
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
        return ExecutionResult(dynamicSay.ifBlank { "$title, व्हाट्सएप में मैसेज टाइप किया है और भेजने की कोशिश कर रहा हूँ।" })
    }

    private fun handleInAppScroll(context: Context, direction: String): String {
        val title = UserPrefs.getUserTitle(context)
        val service = DakshAccessibilityService.instance
            ?: return "$title, स्क्रॉल करने के लिए Settings में Accessibility Service चालू करें।"
        val fgPkg = service.getForegroundPackage()
        if (fgPkg.isNotBlank() && !isSelfOrLauncherPackage(context, fgPkg)) {
            ActiveSessionContext.setFollowUpApp(ScreenHelper.friendlyScreenNameHi(fgPkg), fgPkg)
        }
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

    private fun handleMediaPauseOnCurrentScreen(context: Context): String {
        val title = UserPrefs.getUserTitle(context)
        val service = DakshAccessibilityService.instance
        if (service != null) {
            val fgPkg = service.getForegroundPackage()
            if (fgPkg.isNotBlank() && !isSelfOrLauncherPackage(context, fgPkg)) {
                ActiveSessionContext.setFollowUpApp(ScreenHelper.friendlyScreenNameHi(fgPkg), fgPkg)
            }
            if (service.clickPlayPauseOnCurrentScreen()) {
                return "Paused, $title."
            }
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            runCatching {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            }
            return "Paused, $title."
        }
        return "$title, playback pause nahi ho saka."
    }

    private fun handleInAppClickFirst(
        userPrompt: String,
        ordinalTarget: String = "",
        onAsyncReply: ((String) -> Unit)? = null,
        onFallbackToTaskLoop: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle()
        val service = DakshAccessibilityService.instance
            ?: return ExecutionResult("$title, स्क्रीन पर क्लिक करने के लिए Settings में Accessibility Service चालू करें।")
        val ordinal = ordinalTarget.toIntOrNull()?.coerceIn(1, 4)
            ?: LocalCommandParser.extractRequestedResultOrdinal(userPrompt)
        val fgPkg = service.getForegroundPackage().lowercase()
        val ordLabel = ordinalHindiLabel(ordinal)
        val clickRes = service.clickContentItemAtIndex(ordinal)
        if (clickRes == DakshAccessibilityService.RESULT_CLICKED && fgPkg.contains("youtube")) {
            if (onAsyncReply != null) {
                mainHandler.postDelayed(
                    {
                        val live = DakshAccessibilityService.instance
                        if (live != null && live.isYouTubePlayerOpen()) {
                            onAsyncReply("$title, YouTube प्लेयर खुल गया है और $ordLabel वीडियो स्क्रीन पर चालू है।")
                        } else {
                            onAsyncReply("$title, YouTube पर सर्च रिजल्ट खुले हैं, पर प्लेयर अभी अपने आप नहीं खुला — आप वीडियो पर टैप कर सकते हैं।")
                        }
                    },
                    650L,
                )
                return ExecutionResult(
                    reply = "$title, $ordLabel वीडियो खोल रहा हूँ।",
                    awaitingAsyncReply = true,
                )
            }
            return ExecutionResult("$title, $ordLabel रिजल्ट पर क्लिक किया है।")
        }
        return when (clickRes) {
            DakshAccessibilityService.RESULT_CLICKED ->
                ExecutionResult("$ordLabel आइटम पर क्लिक किया है $title।")
            DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE ->
                ExecutionResult("$title, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।")
            else -> {
                if (onFallbackToTaskLoop != null && userPrompt.isNotBlank()) {
                    onFallbackToTaskLoop(userPrompt)
                    ExecutionResult(
                        reply = "$title, आगे बढ़ रहा हूँ...",
                        awaitingAsyncReply = true,
                    )
                } else {
                    ExecutionResult("$title, स्क्रीन पर $ordLabel आइटम नहीं मिला।")
                }
            }
        }
    }

    private fun handleInAppClickTarget(
        rawTarget: String,
        userPrompt: String,
        onFallbackToTaskLoop: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle()
        val service = DakshAccessibilityService.instance
            ?: return ExecutionResult("$title, स्क्रीन पर क्लिक करने के लिए Settings में Accessibility Service चालू करें।")
        val target = rawTarget.trim()
        if (target.isEmpty()) {
            return ExecutionResult("$title, किस बटन या आइकन पर क्लिक करना है?")
        }
        return when (service.clickTargetByTextOrDescription(target)) {
            DakshAccessibilityService.RESULT_CLICKED ->
                ExecutionResult("$target पर क्लिक कर दिया, $title।")
            DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE ->
                ExecutionResult("$title, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।")
            else -> {
                if (onFallbackToTaskLoop != null && userPrompt.isNotBlank()) {
                    onFallbackToTaskLoop(userPrompt)
                    ExecutionResult(reply = "$title, स्क्रीन पर $target खोज रहा हूँ...", awaitingAsyncReply = true)
                } else {
                    ExecutionResult("$title, इस स्क्रीन पर \"$target\" नहीं मिला।")
                }
            }
        }
    }

    private fun handleYouTubeComment(
        commentText: String,
        onAsyncReply: ((String) -> Unit)?,
    ): ExecutionResult {
        val title = UserPrefs.getUserTitle()
        val service = DakshAccessibilityService.instance
            ?: return ExecutionResult("$title, YouTube पर कमेंट करने के लिए Settings में Accessibility Service चालू करें।")
        val cleaned = commentText.trim()
        if (cleaned.isEmpty()) {
            return ExecutionResult("$title, वीडियो पर क्या कमेंट लिखूँ?")
        }
        if (onAsyncReply != null) {
            service.commentOnYouTubeVideo(cleaned) { msg ->
                mainHandler.post { onAsyncReply(msg) }
            }
            return ExecutionResult(reply = "$title, वीडियो पर \"$cleaned\" कमेंट कर रहा हूँ...", awaitingAsyncReply = true)
        }
        return ExecutionResult("$title, कमेंट भेजने की प्रक्रिया शुरू कर रहा हूँ।")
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
        val service = DakshAccessibilityService.instance
        val fgPkg = service?.getForegroundPackage().orEmpty()
        val isYouTubeFg = fgPkg.contains("youtube", ignoreCase = true)
        val parsedYt = if (isYouTubeFg) QueryCleaner.parseYouTubeCommand(userPrompt.ifBlank { query }) else null
        val cleanedQuery = if (isYouTubeFg) {
            QueryCleaner.cleanYouTubeQuery(query).ifBlank { parsedYt?.searchQuery.orEmpty() }
        } else {
            QueryCleaner.clean(query)
        }.trim()
        if (cleanedQuery.isEmpty()) {
            return ExecutionResult("$title, क्या सर्च करना है? कृपया फिर से बोलें।")
        }
        val inExternalApp = service != null &&
            fgPkg.isNotBlank() &&
            !isSelfOrLauncherPackage(context, fgPkg)

        if (!inExternalApp) {
            return ExecutionResult(handleChrome(context, cleanedQuery, defaultReply))
        }

        val beforeSnapHash = ScreenHelper.extractScreenSnapshot(service!!.rootInActiveWindow).stateHash
        service.searchInCurrentApp(cleanedQuery) { ok ->
            if (ok) {
                if (isYouTubeFg && parsedYt != null && parsedYt.autoPlay && !parsedYt.askAfterSearch && onAsyncReply != null) {
                    scheduleYouTubeAutoPlay(
                        channelQuery = cleanedQuery,
                        preferChannelLatest = parsedYt.preferChannelLatest,
                        resultOrdinal = parsedYt.targetIndex,
                        attempt = 1,
                        maxAttempts = YOUTUBE_PLAY_MAX_ATTEMPTS,
                        delayMs = 1350L,
                        onAsyncReply = onAsyncReply,
                    )
                } else if (isYouTubeFg) {
                    mainHandler.postDelayed(
                        {
                            val live = DakshAccessibilityService.instance
                            val afterHash = live?.let { ScreenHelper.extractScreenSnapshot(it.rootInActiveWindow).stateHash }.orEmpty()
                            val afterPkg = live?.getForegroundPackage().orEmpty()
                            if (afterHash != beforeSnapHash || afterPkg != fgPkg) {
                                onAsyncReply?.invoke(QueryCleaner.SEARCH_FOLLOW_UP_HI)
                            } else {
                                onAsyncReply?.invoke("$title, YouTube में '$cleanedQuery' टाइप किया है, कृपया स्क्रीन देख लीजिए।")
                            }
                        },
                        ScreenHelper.POST_ACTION_VERIFY_WAIT_MS,
                    )
                } else {
                    mainHandler.postDelayed(
                        {
                            val live = DakshAccessibilityService.instance
                            val afterHash = live?.let { ScreenHelper.extractScreenSnapshot(it.rootInActiveWindow).stateHash }.orEmpty()
                            val afterPkg = live?.getForegroundPackage().orEmpty()
                            if (afterHash != beforeSnapHash || afterPkg != fgPkg) {
                                onAsyncReply?.invoke("$cleanedQuery सर्च कर दिया $title।")
                            } else if (onFallbackToTaskLoop != null) {
                                onFallbackToTaskLoop(userPrompt.ifBlank { cleanedQuery })
                            } else {
                                val screenName = ScreenHelper.friendlyScreenNameHi(afterPkg.ifBlank { fgPkg })
                                onAsyncReply?.invoke("$title, $screenName में '$cleanedQuery' टाइप किया है लेकिन स्क्रीन बदली नहीं।")
                            }
                        },
                        ScreenHelper.POST_ACTION_VERIFY_WAIT_MS,
                    )
                }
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

    internal fun isSelfOrLauncherPackage(context: Context, pkg: String): Boolean {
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
                    onAsyncReply("${UserPrefs.getUserTitle()}, व्हाट्सएप खोलने की रिक्वेस्ट भेजी है। ऑटो-सेंड के लिए Settings में Accessibility Service चालू करें।")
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
        val strippedTarget = rawTarget
            .replace(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_ASK_MARKER, "")
            .replace(Regex("""__YT_IDX_\d+__"""), "")
            .trim()
        val rawSpeechForCleaner = userPrompt.trim().ifBlank { strippedTarget }
        val parsedPrompt = QueryCleaner.parseYouTubeCommand(rawSpeechForCleaner)

        val explicitAskMarker = rawTarget.contains(LocalCommandParser.YOUTUBE_ASK_MARKER)
        val askAfterSearch = explicitAskMarker || parsedPrompt.askAfterSearch

        val localWantsChannelLatest = rawTarget.contains(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER) ||
            parsedPrompt.preferChannelLatest
        val localWantsAutoPlay = !askAfterSearch && (
            localWantsChannelLatest ||
                rawTarget.contains(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER) ||
                parsedPrompt.autoPlay
            )
        val localCleanQuery = QueryCleaner.cleanYouTubeQuery(strippedTarget)
            .ifBlank { parsedPrompt.searchQuery }
            .ifBlank { strippedTarget }
        val appContext = context.applicationContext
        val resultOrdinal = LocalCommandParser.extractYouTubeIndexFromTarget(rawTarget)
            ?: parsedPrompt.targetIndex

        val localWordCount = localCleanQuery.split(Regex("\\s+")).count { it.isNotBlank() }
        val prefs = try {
            SecurePrefsManager(appContext)
        } catch (_: Exception) {
            null
        }
        val canUseGemmaCleaner = !askAfterSearch &&
            localWantsAutoPlay &&
            localWordCount > 5 &&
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
                    ?.let { QueryCleaner.cleanYouTubeQuery(it).ifBlank { it } }
                val finalQuery = gemmaCleaned ?: localCleanQuery
                val finalAutoPlay = !askAfterSearch &&
                    ((gemmaResult?.second ?: localWantsAutoPlay) || localWantsChannelLatest)
                mainHandler.post {
                    launchYouTubeUriAndOptionallyPlay(
                        context = appContext,
                        cleanQuery = finalQuery,
                        wantsAutoPlay = finalAutoPlay,
                        preferChannelLatest = localWantsChannelLatest,
                        resultOrdinal = resultOrdinal,
                        defaultReply = if (!finalAutoPlay) QueryCleaner.SEARCH_FOLLOW_UP_HI else defaultReply,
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
            resultOrdinal = resultOrdinal,
            defaultReply = if (!localWantsAutoPlay) QueryCleaner.SEARCH_FOLLOW_UP_HI else defaultReply,
            onAsyncReply = onAsyncReply,
            invokeAsyncCallback = false,
        )
    }

    private fun launchYouTubeUriAndOptionallyPlay(
        context: Context,
        cleanQuery: String,
        wantsAutoPlay: Boolean,
        preferChannelLatest: Boolean = false,
        resultOrdinal: Int = 1,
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
                val msg = "$title, YouTube पर \"$cleanQuery\" सर्च भेजा है। वीडियो ऑटो-प्ले करने के लिए Settings में Accessibility Service चालू करें।"
                if (invokeAsyncCallback) onAsyncReply?.invoke(msg)
                return ExecutionResult(msg)
            }
            if (onAsyncReply != null) {
                scheduleYouTubeAutoPlay(
                    channelQuery = cleanQuery,
                    preferChannelLatest = preferChannelLatest,
                    resultOrdinal = resultOrdinal,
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
                resultOrdinal = resultOrdinal,
                attempt = 1,
                maxAttempts = if (preferChannelLatest) YOUTUBE_PLAY_MAX_ATTEMPTS + 4 else YOUTUBE_PLAY_MAX_ATTEMPTS,
                delayMs = YOUTUBE_PLAY_INITIAL_DELAY_MS,
                onAsyncReply = {},
            )
            // Never claim playback already succeeded before verification
            return ExecutionResult("YouTube पर $cleanQuery खोज दिया है $title, वीडियो खोलने की कोशिश कर रहा हूँ।")
        }

        val msg = defaultReply.ifBlank {
            if (cleanQuery.isNotEmpty()) QueryCleaner.SEARCH_FOLLOW_UP_HI else "YouTube खोल रहा हूँ।"
        }
        if (invokeAsyncCallback) onAsyncReply?.invoke(msg)
        return ExecutionResult(msg)
    }

    private fun ordinalHindiLabel(ordinal: Int): String = when (ordinal) {
        2 -> "दूसरा"
        3 -> "तीसरा"
        4 -> "चौथा"
        else -> "पहला"
    }

    private fun verifyYouTubePlaybackAfterClick(
        channelQuery: String,
        preferChannelLatest: Boolean,
        resultOrdinal: Int,
        attempt: Int,
        maxAttempts: Int,
        onAsyncReply: (String) -> Unit,
    ) {
        mainHandler.postDelayed(
            {
                val service = DakshAccessibilityService.instance
                val title = if (service != null) UserPrefs.getUserTitle(service) else UserPrefs.getUserTitle()
                if (service != null && service.isYouTubePlayerOpen()) {
                    val msg = if (preferChannelLatest) {
                        "$title, YouTube प्लेयर खुल गया है और लेटेस्ट वीडियो स्क्रीन पर चालू है।"
                    } else {
                        "$title, YouTube प्लेयर खुल गया है और ${ordinalHindiLabel(resultOrdinal)} वीडियो स्क्रीन पर चालू है।"
                    }
                    onAsyncReply(msg)
                } else if (service != null && attempt < maxAttempts) {
                    scheduleYouTubeAutoPlay(
                        channelQuery = channelQuery,
                        preferChannelLatest = preferChannelLatest,
                        resultOrdinal = resultOrdinal,
                        channelNavigated = true,
                        attempt = attempt + 1,
                        maxAttempts = maxAttempts,
                        delayMs = YOUTUBE_PLAY_RETRY_DELAY_MS,
                        onAsyncReply = onAsyncReply,
                    )
                } else {
                    onAsyncReply("$title, YouTube पर \"$channelQuery\" के सर्च रिजल्ट खुले हैं, लेकिन वीडियो प्लेयर अपने आप नहीं खुला — ${QueryCleaner.SEARCH_FOLLOW_UP_HI}")
                }
            },
            700L,
        )
    }

    private fun scheduleYouTubeAutoPlay(
        channelQuery: String = "",
        preferChannelLatest: Boolean = false,
        resultOrdinal: Int = 1,
        channelNavigated: Boolean = false,
        attempt: Int,
        maxAttempts: Int = YOUTUBE_PLAY_MAX_ATTEMPTS,
        delayMs: Long,
        onAsyncReply: (String) -> Unit,
    ) {
        mainHandler.postDelayed(
            {
                val service = DakshAccessibilityService.instance
                if (service == null) {
                    val title = UserPrefs.getUserTitle()
                    onAsyncReply("$title, YouTube पर ऑटो-प्ले के लिए Accessibility Service चालू करें।")
                    return@postDelayed
                }
                val title = UserPrefs.getUserTitle(service)
                val clickRes = service.clickYouTubeChannelOrFirstVideo(
                    channelQuery = channelQuery,
                    preferChannelLatest = preferChannelLatest && !channelNavigated,
                    resultOrdinal = resultOrdinal,
                )
                when (clickRes) {
                    DakshAccessibilityService.RESULT_CHANNEL_OPENED -> {
                        scheduleYouTubeAutoPlay(
                            channelQuery = channelQuery,
                            preferChannelLatest = true,
                            resultOrdinal = resultOrdinal,
                            channelNavigated = true,
                            attempt = attempt + 1,
                            maxAttempts = maxAttempts,
                            delayMs = 950L,
                            onAsyncReply = onAsyncReply,
                        )
                    }
                    DakshAccessibilityService.RESULT_TAB_CLICKED -> {
                        scheduleYouTubeAutoPlay(
                            channelQuery = channelQuery,
                            preferChannelLatest = false,
                            resultOrdinal = resultOrdinal,
                            channelNavigated = true,
                            attempt = attempt + 1,
                            maxAttempts = maxAttempts,
                            delayMs = 700L,
                            onAsyncReply = onAsyncReply,
                        )
                    }
                    DakshAccessibilityService.RESULT_CLICKED ->
                        verifyYouTubePlaybackAfterClick(
                            channelQuery = channelQuery,
                            preferChannelLatest = preferChannelLatest,
                            resultOrdinal = resultOrdinal,
                            attempt = attempt,
                            maxAttempts = maxAttempts,
                            onAsyncReply = onAsyncReply,
                        )
                    DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE ->
                        onAsyncReply("$title, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।")
                    else -> {
                        // Scroll slightly down on early attempts so 2nd/3rd regular video below Shorts/header comes into view
                        if (attempt == 2 || attempt == 4) {
                            service.scroll("DOWN")
                            scheduleYouTubeAutoPlay(
                                channelQuery = channelQuery,
                                preferChannelLatest = preferChannelLatest,
                                resultOrdinal = resultOrdinal,
                                channelNavigated = channelNavigated,
                                attempt = attempt + 1,
                                maxAttempts = maxAttempts,
                                delayMs = 700L,
                                onAsyncReply = onAsyncReply,
                            )
                            return@postDelayed
                        }
                        if (attempt == 3 || attempt == 5) {
                            val (compactNodes, nodeList) = service.dumpClickableNodesCompact(maxNodes = 32)
                            if (compactNodes.isNotBlank() && nodeList.isNotEmpty()) {
                                val appCtx = service.applicationContext
                                val brain = GeminiBrainClient(SecurePrefsManager(appCtx))
                                if (brain.hasApiKey()) {
                                    helperScope.launch {
                                        val ordHint = if (resultOrdinal > 1) "regular (non-Shorts, non-Ad) video result #$resultOrdinal" else "the first regular (non-Shorts, non-Ad) video"
                                        val pickedIdx = withTimeoutOrNull(4500L) {
                                            brain.pickClickableNodeIndex(
                                                goal = "Play $ordHint matching YouTube video result for '$channelQuery' (skip nav/home/shorts/filter/ad buttons).",
                                                compactNodes = compactNodes,
                                                escalationLevel = 0,
                                                strictHighQuota = false,
                                            )
                                        }
                                        mainHandler.post {
                                            val liveService = DakshAccessibilityService.instance
                                            if (liveService != null && pickedIdx != null && pickedIdx in nodeList.indices) {
                                                val aiClickRes = liveService.clickNodeDirect(nodeList[pickedIdx])
                                                if (aiClickRes == DakshAccessibilityService.RESULT_CLICKED) {
                                                    verifyYouTubePlaybackAfterClick(
                                                        channelQuery = channelQuery,
                                                        preferChannelLatest = preferChannelLatest,
                                                        resultOrdinal = resultOrdinal,
                                                        attempt = attempt,
                                                        maxAttempts = maxAttempts,
                                                        onAsyncReply = onAsyncReply,
                                                    )
                                                    return@post
                                                }
                                                if (aiClickRes == DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE) {
                                                    onAsyncReply("$title, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।")
                                                    return@post
                                                }
                                            }
                                            if (attempt < maxAttempts) {
                                                scheduleYouTubeAutoPlay(
                                                    channelQuery = channelQuery,
                                                    preferChannelLatest = preferChannelLatest,
                                                    resultOrdinal = resultOrdinal,
                                                    channelNavigated = channelNavigated,
                                                    attempt = attempt + 1,
                                                    maxAttempts = maxAttempts,
                                                    delayMs = YOUTUBE_PLAY_RETRY_DELAY_MS,
                                                    onAsyncReply = onAsyncReply,
                                                )
                                            } else {
                                                onAsyncReply("$title, YouTube पर \"$channelQuery\" के सर्च रिजल्ट खुले हैं, लेकिन ${ordinalHindiLabel(resultOrdinal)} वीडियो प्लेयर अपने आप नहीं खुला — ${QueryCleaner.SEARCH_FOLLOW_UP_HI}")
                                            }
                                        }
                                    }
                                    return@postDelayed
                                }
                            }
                        }
                        if (attempt < maxAttempts) {
                            scheduleYouTubeAutoPlay(
                                channelQuery = channelQuery,
                                preferChannelLatest = preferChannelLatest,
                                resultOrdinal = resultOrdinal,
                                channelNavigated = channelNavigated,
                                attempt = attempt + 1,
                                maxAttempts = maxAttempts,
                                delayMs = YOUTUBE_PLAY_RETRY_DELAY_MS,
                                onAsyncReply = onAsyncReply,
                            )
                        } else {
                            onAsyncReply("$title, YouTube पर \"$channelQuery\" के सर्च रिजल्ट खुले हैं, लेकिन ${ordinalHindiLabel(resultOrdinal)} वीडियो प्लेयर अपने आप नहीं खुला — ${QueryCleaner.SEARCH_FOLLOW_UP_HI}")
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

        val rawExtractedNumber = ContactMatcher.extractRawPhoneNumber(rawTarget)
        val displayLabel: String
        val phoneNumber: String
        if (rawExtractedNumber != null) {
            phoneNumber = rawExtractedNumber
            displayLabel = rawExtractedNumber
        } else {
            val hasContactsPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasContactsPerm) {
                return "$title, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें।"
            }
            val res = resolveContactOrDisambiguate(
                context = context,
                rawQuery = rawTarget,
                actionKind = PendingTaskManager.ACTION_KIND_CALL,
            )
            if (res.promptReply != null) return res.promptReply
            val top = res.match ?: return "$title, \"$rawTarget\" नाम का कोई नंबर कॉन्टैक्ट्स में नहीं मिला।"
            phoneNumber = top.number
            displayLabel = top.displayName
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
                return defaultReply.ifBlank { "$displayLabel को कॉल लगा रहा हूँ।" }
            }
        }
        val dialIntent = Intent(Intent.ACTION_DIAL, telUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, dialIntent)) {
            "$displayLabel का नंबर डायलर में खोल दिया है।"
        } else {
            "$title, $displayLabel को कॉल शुरू नहीं हो सकी। कृपया SIM या CALL_PHONE अनुमति जांचें।"
        }
    }

    private data class ContactLookupOutcome(
        val match: ContactMatch? = null,
        val promptReply: String? = null,
    )

    private fun resolveContactOrDisambiguate(
        context: Context,
        rawQuery: String,
        actionKind: String,
        messageText: String = "",
    ): ContactLookupOutcome {
        val title = UserPrefs.getUserTitle(context)
        if (!ContactMatcher.hasReadContactsPermission(context)) {
            if (actionKind == PendingTaskManager.ACTION_KIND_WHATSAPP_SEND) {
                PendingTaskManager.setPendingWhatsApp(messageText = messageText, contactHint = rawQuery)
            }
            return ContactLookupOutcome(
                promptReply = "$title, कॉन्टैक्ट खोजने के लिए READ_CONTACTS अनुमति चालू करें।",
            )
        }
        val matches = ContactMatcher.findAllMatches(context, rawQuery, maxResults = 4)
        if (matches.isEmpty()) {
            if (actionKind == PendingTaskManager.ACTION_KIND_WHATSAPP_SEND) {
                PendingTaskManager.setPendingWhatsApp(messageText = messageText, contactHint = rawQuery)
            }
            return ContactLookupOutcome(
                promptReply = "$title, \"$rawQuery\" नाम का कोई नंबर कॉन्टैक्ट्स में नहीं मिला। कृपया सही नाम या 10 अंकों का नंबर बता दीजिए।",
            )
        }
        val top = matches.first()
        val dedupedMatches = matches.distinctBy { it.number.filter(Char::isDigit).takeLast(10).ifBlank { it.number.trim() } }
        val closeAlternatives = dedupedMatches.filter { it.score >= top.score - 0.12f && it.score >= 0.72f }
        // Always disambiguate when multiple distinct numbers share the same or closely matching name (e.g. two "Papa Ji" entries)
        if (closeAlternatives.size > 1) {
            val candidates = closeAlternatives.take(4).map { ContactCandidate(it.displayName, it.number) }
            PendingTaskManager.setPendingContactChoice(
                actionKind = actionKind,
                contactHint = rawQuery,
                candidates = candidates,
                messageText = messageText,
            )
            val ordinalWords = listOf("पहला", "दूसरा", "तीसरा", "चौथा")
            val numbered = candidates.mapIndexed { idx, c ->
                val last4 = c.number.filter(Char::isDigit).takeLast(4).ifBlank { c.number.takeLast(4) }
                "${ordinalWords.getOrElse(idx) { "${idx + 1}" }}: ${c.displayName} (अंतिम अंक $last4)"
            }.joinToString(", ")
            return ContactLookupOutcome(
                promptReply = "$title, एक से ज़्यादा कॉन्टैक्ट मिले: $numbered — बताएं पहला या दूसरा चुनूँ, या अंतिम 4 अंक बोलिए।",
            )
        }
        return ContactLookupOutcome(match = ContactMatch(top.displayName, top.number))
    }

    private fun lookupContactPhoneNumber(context: Context, contactName: String): String? =
        lookupContactMatch(context, contactName)?.number

    private fun lookupContactMatch(context: Context, contactName: String): ContactMatch? {
        val match = ContactMatcher.findBestMatch(context, contactName, forceRefreshIfMiss = true)
            ?: return null
        return ContactMatch(displayName = match.displayName, number = match.number)
    }

    fun handleGmail(context: Context, target: String = "", defaultReply: String = ""): String {
        val title = UserPrefs.getUserTitle(context)
        val trimmed = target.trim()
        val isEmail = trimmed.contains("@") && trimmed.contains(".")
        val wantsCompose = isEmail || trimmed.equals("COMPOSE", ignoreCase = true)
        if (wantsCompose) {
            val mailUri = if (isEmail) Uri.parse("mailto:${Uri.encode(trimmed)}") else Uri.parse("mailto:")
            val composeIntent = Intent(Intent.ACTION_SENDTO, mailUri).apply {
                setPackage("com.google.android.gm")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, composeIntent)) {
                return defaultReply.ifBlank { "जी $title, Gmail कंपोज़ खोल रहा हूँ।" }
            }
            composeIntent.setPackage(null)
            if (tryStartActivity(context, composeIntent)) {
                return defaultReply.ifBlank { "जी $title, ईमेल ऐप खोल रहा हूँ।" }
            }
        }
        val launchGmail = context.packageManager.getLaunchIntentForPackage("com.google.android.gm")?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchGmail != null && tryStartActivity(context, launchGmail)) {
            return defaultReply.ifBlank { "जी $title, Gmail खोल रहा हूँ।" }
        }
        val fallbackMail = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(context, fallbackMail)) {
            defaultReply.ifBlank { "जी $title, ईमेल ऐप खोल रहा हूँ।" }
        } else {
            "$title, फ़ोन में Gmail ऐप नहीं मिला।"
        }
    }

    private fun handleMaps(context: Context, target: String, defaultReply: String): String {
        val title = UserPrefs.getUserTitle(context)
        val query = target.trim()
        if (query.isNotEmpty()) {
            val navUri = Uri.parse("google.navigation:q=" + Uri.encode(query))
            val navIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, navIntent)) {
                return defaultReply.ifBlank { "जी $title, Google Maps में $query का नेविगेशन शुरू कर रहा हूँ।" }
            }
        }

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
        UserPrefs.init(context)
        val title = UserPrefs.getUserTitle(context)
        if (target.isBlank()) {
            return "$title, खोलने के लिए URL या सर्च शब्द नहीं मिला।"
        }

        val resolvedKnownUrl = resolveKnownWebsiteUrl(target)
        val isExplicitUrl = target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true)

        // Route song/video playback queries to YouTube app, but keep explicit website URLs in Chrome
        val lower = target.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)
        if (resolvedKnownUrl == null && !isExplicitUrl && LocalCommandParser.isYouTubeOrMediaCommand(lower, latin)) {
            return handleYouTubeSearch(context, target, defaultReply, target, null).reply
        }

        val uri = when {
            resolvedKnownUrl != null -> Uri.parse(resolvedKnownUrl)
            isExplicitUrl -> Uri.parse(target)
            else -> Uri.parse("https://www.google.com/search?q=" + Uri.encode(target))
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

    private enum class BrightnessCommand {
        UP,
        DOWN,
        MAX,
        LOW,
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
