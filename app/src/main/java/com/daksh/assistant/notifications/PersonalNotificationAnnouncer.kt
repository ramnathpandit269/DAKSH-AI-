package com.daksh.assistant.notifications

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.calltimer.CallBackTimerManager
import com.daksh.assistant.calltimer.CallTimerPrefs
import com.daksh.assistant.calltimer.DetectedCallBackIntent
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.system.KeepAwakeController
import com.daksh.assistant.voice.FillerVoiceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class PersonalNotificationAnnouncer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val voiceEngine: FillerVoiceEngine,
    private val brainClient: GeminiBrainClient,
    private val taskMemoryStore: TaskMemoryStore,
    private val isHostBusy: () -> Boolean,
    private val onGlowChanged: (active: Boolean, amplitude: Float) -> Unit,
    private val onStatusReplyText: ((String) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val wakeToken = "notif_announcer:${System.identityHashCode(this)}"

    @Volatile
    var isActive: Boolean = false
        private set

    private var activeJob: Job? = null
    private var listenTimeoutJob: Job? = null
    private val recentAnnouncementSignatures = ConcurrentHashMap<String, Long>()

    fun onNewPersonalMessage(record: PersonalMessageRecord) {
        mainHandler.post {
            // Read live SharedPreferences strictly so any toggle change applies immediately
            val initialPolicy = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)
                ?: return@post
            if (!initialPolicy.anyEnabled) return@post
            if (NotificationReplyHelper.isInPhoneCall(appContext)) return@post
            if (isDuplicateAnnouncement(record)) return@post
            if (isActive || isHostBusy()) return@post
            if (voiceEngine.isListening.value || voiceEngine.isSpeaking.value) return@post

            isActive = true
            KeepAwakeController.setActive(appContext, wakeToken, true, holdWakeLock = true)
            activeJob?.cancel()
            listenTimeoutJob?.cancel()
            activeJob = scope.launch(Dispatchers.Main) {
                try {
                    delay(ANNOUNCE_DELAY_MS)
                    val policy = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)
                    if (!isActive ||
                        policy == null ||
                        !policy.anyEnabled ||
                        NotificationReplyHelper.isInPhoneCall(appContext) ||
                        isHostBusy() ||
                        voiceEngine.isListening.value ||
                        voiceEngine.isSpeaking.value
                    ) {
                        finishFlow(keepGlow = false)
                        return@launch
                    }

                    val targetLookupName = record.groupName.ifBlank { record.senderName }
                    val appHindi = MessagingApp.resolveForPackage(appContext, record.packageName)?.hindiLabel
                        ?: record.appLabel
                    val activeMode = policy.replyMode
                    val silentMode = NotificationPrefs.isAutoReplySilentModeEnabled(appContext)
                    val isAutoChatContact = (
                        record.packageName == NotificationRadarStore.PKG_WHATSAPP ||
                            record.packageName == NotificationRadarStore.PKG_WHATSAPP_BUSINESS
                        ) &&
                        NotificationPrefs.isAutoChatEnabledForContact(appContext, record.senderName) &&
                        !NotificationReplyHelper.isAutomatedOrBusinessPromo(record.senderName, record.messageText)

                    // Handle hidden preview notifications ("sent you a message" / "new message")
                    var effectiveRecord = record
                    var openedHiddenChat = false
                    if (NotificationReplyHelper.isHiddenMessagePreview(record.messageText)) {
                        val openHiddenOn = NotificationPrefs.isOpenHiddenNotifEnabled(appContext)
                        if (!openHiddenOn) {
                            if (activeMode == NotificationReplyMode.SMART_AUTO_REPLY && silentMode) {
                                finishFlow(keepGlow = false)
                            } else {
                                val hiddenNotice = "${record.senderName} का $appHindi पर नया मैसेज आया है (मैसेज छुपा हुआ है)।"
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, hiddenNotice)
                                onStatusReplyText?.invoke(hiddenNotice)
                                voiceEngine.speakFinal(hiddenNotice) { finishFlow(keepGlow = false) }
                            }
                            return@launch
                        }

                        val liveAcc = DakshAccessibilityService.instance
                        val opened = liveAcc != null && NotificationRadarService.openNotificationContentIntent(
                            notifKey = record.notifKey,
                            packageName = record.packageName,
                            senderName = targetLookupName,
                        )
                        if (!opened) {
                            finishFlow(keepGlow = false)
                            return@launch
                        }
                        openedHiddenChat = true
                        // Wait 1050ms so Instagram/WhatsApp/Telegram chat thread renders fully
                        delay(1050L)
                        var extractedChatMsg = DakshAccessibilityService.instance
                            ?.readLatestIncomingMessageFromOpenChat(record.packageName)
                            ?.trim()
                            .orEmpty()
                        if (extractedChatMsg.isBlank()) {
                            delay(500L)
                            extractedChatMsg = DakshAccessibilityService.instance
                                ?.readLatestIncomingMessageFromOpenChat(record.packageName)
                                ?.trim()
                                .orEmpty()
                        }
                        if (extractedChatMsg.isBlank() ||
                            NotificationRadarStore.isSensitiveMessage(extractedChatMsg) ||
                            NotificationReplyHelper.isAutomatedOrBusinessPromo(record.senderName, extractedChatMsg)
                        ) {
                            taskMemoryStore.logChat(
                                TaskMemoryStore.ROLE_ASSISTANT,
                                "$appHindi पर $targetLookupName की चैट खोली, लेकिन नया मैसेज टेक्स्ट नहीं मिला।",
                            )
                            finishFlow(keepGlow = false)
                            return@launch
                        }
                        effectiveRecord = record.copy(messageText = extractedChatMsg)
                    }

                    NotificationReplyHelper.recordSenderContext(
                        packageName = effectiveRecord.packageName,
                        senderOrGroup = targetLookupName,
                        isIncoming = true,
                        messageText = effectiveRecord.messageText,
                    )

                    // Anti-Spam burst notifier (keeps replying politely using 10-msg context while alerting user)
                    if (NotificationPrefs.isContinuousReplySpamAlertEnabled(appContext) &&
                        NotificationReplyHelper.recordAndCheckSpamBurst(
                            packageName = effectiveRecord.packageName,
                            senderOrGroup = targetLookupName,
                        )
                    ) {
                        CallBackTimerManager.triggerSpamBurstAlert(
                            context = appContext,
                            senderName = targetLookupName,
                            appLabel = appHindi,
                            latestMessage = effectiveRecord.messageText,
                        )
                    }

                    // Smart Call-Back Detection & Immediate Call Request Alert (AlarmManager)
                    if (CallTimerPrefs.isSmartDetectionEnabled(appContext)) {
                        val defaultDelayMin = CallTimerPrefs.getDefaultDelayMinutes(appContext)
                        when (val detected = CallBackTimerManager.detectCallBackIntent(effectiveRecord.messageText, defaultDelayMin)) {
                            is DetectedCallBackIntent.ScheduleTimer -> {
                                val scheduled = CallBackTimerManager.scheduleTimer(
                                    context = appContext,
                                    contactName = effectiveRecord.senderName.ifBlank { targetLookupName },
                                    delayMs = detected.delayMs,
                                    sourceText = effectiveRecord.messageText,
                                )
                                taskMemoryStore.logChat(
                                    TaskMemoryStore.ROLE_ASSISTANT,
                                    "${scheduled.contactName} के लिए कॉल-बैक टाइमर सेट हुआ (${detected.labelHi})।",
                                )
                            }

                            DetectedCallBackIntent.ImmediateCallRequest -> {
                                if (CallTimerPrefs.isImmediateCallAlertEnabled(appContext)) {
                                    CallBackTimerManager.triggerImmediateCallRequestAlert(
                                        context = appContext,
                                        senderName = effectiveRecord.senderName.ifBlank { targetLookupName },
                                        appLabel = appHindi,
                                        messageText = effectiveRecord.messageText,
                                    )
                                }
                            }

                            null -> Unit
                        }
                    }

                    // Case 0: Explicit per-contact Auto-Chat Mode ON (strictly OFF by default)
                    if (isAutoChatContact) {
                        handleSmartAutoReplySilently(
                            record = effectiveRecord,
                            silentMode = silentMode,
                            chatAlreadyOpen = openedHiddenChat,
                        )
                        return@launch
                    }

                    if (activeMode == NotificationReplyMode.SMART_AUTO_REPLY && (silentMode || openedHiddenChat)) {
                        // Silent Mode OR already opened chat for hidden preview: generate natural reply and send cleanly.
                        handleSmartAutoReplySilently(
                            record = effectiveRecord,
                            silentMode = silentMode,
                            chatAlreadyOpen = openedHiddenChat,
                        )
                        return@launch
                    }

                    val askForReply = activeMode == NotificationReplyMode.ASK_BEFORE_REPLY
                    val announcement = NotificationReplyHelper.buildAnnouncement(
                        record = effectiveRecord,
                        askForReply = askForReply,
                    )
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, announcement)
                    onStatusReplyText?.invoke(announcement)
                    onGlowChanged(true, 0.2f)

                    voiceEngine.speakFinal(announcement) {
                        if (!isActive) return@speakFinal
                        val livePolicy = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)
                        if (livePolicy == null ||
                            !livePolicy.anyEnabled ||
                            NotificationReplyHelper.isInPhoneCall(appContext)
                        ) {
                            finishFlow(keepGlow = false)
                            return@speakFinal
                        }

                        when (livePolicy.replyMode) {
                            NotificationReplyMode.READ_ALOUD_ONLY -> {
                                // Strictly read aloud only — do NOT ask and do NOT reply.
                                finishFlow(keepGlow = false)
                            }

                            NotificationReplyMode.ASK_BEFORE_REPLY -> {
                                val hasMicPerm = ContextCompat.checkSelfPermission(
                                    appContext,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasMicPerm) {
                                    finishFlow(keepGlow = false)
                                    return@speakFinal
                                }
                                listenForSingleReply(effectiveRecord)
                            }

                            NotificationReplyMode.SMART_AUTO_REPLY -> {
                                // Immediately generate human-like Gemini reply and send silently via RemoteInput.
                                handleSmartAutoReplySilently(
                                    record = effectiveRecord,
                                    silentMode = NotificationPrefs.isAutoReplySilentModeEnabled(appContext),
                                    chatAlreadyOpen = openedHiddenChat,
                                )
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    finishFlow(keepGlow = false)
                }
            }
        }
    }

    private fun listenForSingleReply(record: PersonalMessageRecord) {
        if (!isActive) return
        val handledOrCancelled = AtomicBoolean(false)
        val speechStarted = AtomicBoolean(false)

        onGlowChanged(true, 0.16f)

        listenTimeoutJob?.cancel()
        listenTimeoutJob = scope.launch(Dispatchers.Main) {
            delay(ASK_LISTEN_TIMEOUT_MS)
            if (!isActive || speechStarted.get()) return@launch
            if (!handledOrCancelled.compareAndSet(false, true)) return@launch
            voiceEngine.stopListening()
            finishFlow(keepGlow = false)
        }

        voiceEngine.startListening(
            onTranscript = { transcript ->
                listenTimeoutJob?.cancel()
                listenTimeoutJob = null
                if (!handledOrCancelled.compareAndSet(false, true)) return@startListening
                voiceEngine.stopListening()
                if (!isActive) return@startListening

                val cleaned = transcript.trim()
                if (cleaned.isEmpty()) {
                    finishFlow(keepGlow = false)
                    return@startListening
                }

                taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, cleaned)
                when (val decision = NotificationReplyHelper.classifyFollowUpReply(cleaned)) {
                    FollowUpReplyDecision.Stop -> {
                        finishFlow(keepGlow = false)
                    }

                    FollowUpReplyDecision.AutoAi -> {
                        handleSmartAutoReplySilently(record, silentMode = false)
                    }

                    is FollowUpReplyDecision.Manual -> {
                        handleManualReply(record, decision.messageText)
                    }
                }
            },
            onError = {
                listenTimeoutJob?.cancel()
                listenTimeoutJob = null
                if (!handledOrCancelled.compareAndSet(false, true)) return@startListening
                voiceEngine.stopListening()
                finishFlow(keepGlow = false)
            },
            onAmplitude = { amp ->
                if (isActive) {
                    onGlowChanged(true, amp)
                }
            },
            onPartialResult = { partial ->
                if (partial.isNotBlank() && speechStarted.compareAndSet(false, true)) {
                    listenTimeoutJob?.cancel()
                    listenTimeoutJob = null
                }
            },
        )
    }

    /**
     * Generates a natural 1st-person Hindi/Hinglish reply via Gemini (never disclosing AI/Daksh/assistant)
     * and sends it silently via RemoteInput WITHOUT opening any screen or showing any popup.
     */
    private fun handleSmartAutoReplySilently(
        record: PersonalMessageRecord,
        silentMode: Boolean,
        chatAlreadyOpen: Boolean = false,
    ) {
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.Main) {
            try {
                if (NotificationReplyHelper.isAutomatedOrBusinessPromo(record.senderName, record.messageText)) {
                    finishFlow(keepGlow = false)
                    return@launch
                }

                val targetLookupName = record.groupName.ifBlank { record.senderName }
                val appHindi = MessagingApp.resolveForPackage(appContext, record.packageName)?.hindiLabel
                    ?: record.appLabel
                val recentCtx = NotificationReplyHelper.formatRecentSenderContext(
                    packageName = record.packageName,
                    senderOrGroup = targetLookupName,
                    excludeLatestIncoming = record.messageText,
                )

                if (!silentMode) {
                    onGlowChanged(true, 0.14f)
                }
                val drafted = if (NotificationReplyHelper.isIdentityQuestion(record.messageText)) {
                    NotificationReplyHelper.buildHumanIdentityReply(UserPrefs.getUserTitle(appContext))
                } else {
                    brainClient.draftPersonalMessageReply(
                        appLabel = record.appLabel,
                        senderName = record.senderName,
                        incomingMessage = record.messageText,
                        conversationContext = recentCtx,
                        allowCallBackPromise = CallTimerPrefs.isAllowAiPromiseEnabled(appContext),
                    )
                }
                if (!isActive) return@launch

                val rawReply = if (!drafted.isNullOrBlank()) {
                    drafted
                } else {
                    NotificationPrefs.getWhatsAppAutoReplyText(appContext)
                }
                val safeReply = NotificationReplyHelper.cleanOutgoingReply(
                    NotificationReplyHelper.sanitizeAiDraftForSensitiveContent(
                        incomingMessage = record.messageText,
                        aiDraft = rawReply,
                        allowCallBackPromise = CallTimerPrefs.isAllowAiPromiseEnabled(appContext),
                    ),
                )
                if (safeReply.isBlank()) {
                    finishFlow(keepGlow = false)
                    return@launch
                }

                val sent = if (!chatAlreadyOpen) {
                    NotificationRadarService.sendAutoReply(
                        notifKey = record.notifKey,
                        packageName = record.packageName,
                        senderName = targetLookupName,
                        replyText = safeReply,
                    )
                } else {
                    false
                }

                if (sent) {
                    NotificationReplyHelper.recordSenderContext(
                        packageName = record.packageName,
                        senderOrGroup = targetLookupName,
                        isIncoming = false,
                        messageText = safeReply,
                    )
                    NotificationPrefs.recordAutoReplySent(appContext, record.packageName, targetLookupName)
                    val confirmText = "$appHindi पर $targetLookupName को रिप्लाई भेज दिया।"
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, "$confirmText (\"$safeReply\")")
                    onStatusReplyText?.invoke(confirmText)
                    if (!silentMode && NotificationPrefs.isConfirmAfterAutoReplyEnabled(appContext)) {
                        voiceEngine.speakFinal(confirmText) {
                            finishFlow(keepGlow = false)
                        }
                    } else {
                        finishFlow(keepGlow = false)
                    }
                } else {
                    // Fallback when RemoteInput is unavailable OR chat was already opened to read a hidden message:
                    // type directly into EditText, pace 950ms, retry Send once, and verify input cleared before confirming.
                    val acc = DakshAccessibilityService.instance
                    val openedChat = chatAlreadyOpen || (
                        acc != null && NotificationRadarService.openNotificationContentIntent(
                            notifKey = record.notifKey,
                            packageName = record.packageName,
                            senderName = targetLookupName,
                        )
                    )
                    if (openedChat) {
                        var verifiedSentInApp = false
                        if (!chatAlreadyOpen) {
                            delay(1050L)
                        }
                        for (attempt in 0 until 4) {
                            val liveAcc = DakshAccessibilityService.instance ?: break
                            val typedAndSubmitted = liveAcc.typeAndSendInFocusedChatBox(safeReply)
                            if (typedAndSubmitted) {
                                delay(950L)
                                var cleared = DakshAccessibilityService.instance?.isChatInputCleared(safeReply) == true
                                if (!cleared) {
                                    // Retry clicking Send once with clickable parent/icon-only fallback
                                    DakshAccessibilityService.instance?.tryClickEnabledSendButton()
                                    delay(950L)
                                    cleared = DakshAccessibilityService.instance?.isChatInputCleared(safeReply) == true
                                }
                                verifiedSentInApp = cleared
                                break
                            }
                            delay(650L)
                        }
                        if (verifiedSentInApp) {
                            NotificationReplyHelper.recordSenderContext(
                                packageName = record.packageName,
                                senderOrGroup = targetLookupName,
                                isIncoming = false,
                                messageText = safeReply,
                            )
                            NotificationPrefs.recordAutoReplySent(appContext, record.packageName, targetLookupName)
                            val confirmText = "$appHindi पर $targetLookupName को ऐप के अंदर से रिप्लाई भेज दिया।"
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, "$confirmText (\"$safeReply\")")
                            onStatusReplyText?.invoke(confirmText)
                            if (!silentMode && NotificationPrefs.isConfirmAfterAutoReplyEnabled(appContext)) {
                                voiceEngine.speakFinal(confirmText) {
                                    finishFlow(keepGlow = false)
                                }
                                return@launch
                            }
                        } else {
                            val failText = "$appHindi पर $targetLookupName की चैट में रिप्लाई कन्फर्म नहीं हो पाया।"
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, failText)
                            onStatusReplyText?.invoke(failText)
                        }
                    } else {
                        taskMemoryStore.logChat(
                            TaskMemoryStore.ROLE_ASSISTANT,
                            "$appHindi पर $targetLookupName के लिए RemoteInput उपलब्ध नहीं था — ऑटो-रिप्लाई छोड़ा गया।",
                        )
                    }
                    finishFlow(keepGlow = false)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                finishFlow(keepGlow = false)
            }
        }
    }

    private fun handleManualReply(record: PersonalMessageRecord, manualReply: String) {
        if (!isActive) return
        val targetLookupName = record.groupName.ifBlank { record.senderName }
        val appHindi = MessagingApp.resolveForPackage(appContext, record.packageName)?.hindiLabel
            ?: record.appLabel
        val spokenConfirm = "$appHindi पर $targetLookupName को रिप्लाई भेज दिया।"
        val cleanedManual = NotificationReplyHelper.cleanOutgoingReply(manualReply)
        if (cleanedManual.isBlank()) {
            finishFlow(keepGlow = false)
            return
        }
        val sent = NotificationRadarService.sendAutoReply(
            notifKey = record.notifKey,
            packageName = record.packageName,
            senderName = targetLookupName,
            replyText = cleanedManual,
        )
        if (sent) {
            NotificationReplyHelper.recordSenderContext(
                packageName = record.packageName,
                senderOrGroup = targetLookupName,
                isIncoming = false,
                messageText = cleanedManual,
            )
            speakAndFinish(spokenConfirm)
        } else {
            handleDismissedNotificationFallback(
                record = record,
                replyText = cleanedManual,
                sentSpeechReply = spokenConfirm,
            )
        }
    }

    private fun handleDismissedNotificationFallback(
        record: PersonalMessageRecord,
        replyText: String,
        sentSpeechReply: String,
    ) {
        IntentActionRouter.fallbackWhatsAppDirectReply(
            context = appContext,
            packageName = record.packageName,
            senderName = record.senderName,
            message = replyText,
            sentSpeechReply = sentSpeechReply,
        ) { handled, speechReply ->
            if (!isActive) return@fallbackWhatsAppDirectReply
            val messageToSpeak = if (handled && !speechReply.isNullOrBlank()) {
                speechReply
            } else {
                "नोटिफिकेशन हट गया था ${UserPrefs.getUserTitle(appContext)}, मैसेज मैंने सेव रखा है — कहो तो ऐप खोलकर भेज दूँ।"
            }
            speakAndFinish(messageToSpeak)
        }
    }

    private fun speakAndFinish(text: String) {
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, text)
        onStatusReplyText?.invoke(text)
        voiceEngine.speakFinal(text) {
            finishFlow(keepGlow = false)
        }
    }

    private fun isDuplicateAnnouncement(record: PersonalMessageRecord): Boolean {
        val now = System.currentTimeMillis()
        val sig = "${record.packageName.lowercase()}|${record.groupName.trim().lowercase()}|${record.senderName.trim().lowercase()}|${record.messageText.trim().lowercase()}"
        val prev = recentAnnouncementSignatures[sig]
        recentAnnouncementSignatures[sig] = now
        if (recentAnnouncementSignatures.size > 60) {
            recentAnnouncementSignatures.entries.removeIf { (now - it.value) >= DEDUPE_ANNOUNCEMENT_WINDOW_MS }
        }
        return prev != null && (now - prev) < DEDUPE_ANNOUNCEMENT_WINDOW_MS
    }

    fun cancel() {
        listenTimeoutJob?.cancel()
        listenTimeoutJob = null
        activeJob?.cancel()
        activeJob = null
        KeepAwakeController.setActive(appContext, wakeToken, false)
        if (isActive) {
            isActive = false
            voiceEngine.stopListening()
        }
    }

    private fun finishFlow(keepGlow: Boolean) {
        listenTimeoutJob?.cancel()
        listenTimeoutJob = null
        activeJob = null
        isActive = false
        KeepAwakeController.setActive(appContext, wakeToken, false)
        if (!keepGlow) {
            onGlowChanged(false, 0f)
        }
    }

    companion object {
        private const val ANNOUNCE_DELAY_MS = 550L
        private const val ASK_LISTEN_TIMEOUT_MS = 6_000L
        private const val DEDUPE_ANNOUNCEMENT_WINDOW_MS = 10_000L
    }
}
