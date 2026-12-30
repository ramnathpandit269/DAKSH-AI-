package com.daksh.assistant.notifications

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.brain.GeminiBrainClient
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

                    // Case 0: Explicit per-contact Auto-Chat Mode ON (strictly OFF by default)
                    val isAutoChatContact = (
                        record.packageName == NotificationRadarStore.PKG_WHATSAPP ||
                            record.packageName == NotificationRadarStore.PKG_WHATSAPP_BUSINESS
                        ) &&
                        NotificationPrefs.isAutoChatEnabledForContact(appContext, record.senderName) &&
                        !NotificationReplyHelper.isAutomatedOrBusinessPromo(record.senderName, record.messageText)
                    if (isAutoChatContact) {
                        handleAutoAiReply(record)
                        return@launch
                    }

                    // Case 1: Only Auto-Reply is ON (Read Aloud & Ask by Voice both OFF)
                    if (!policy.readAloud && !policy.askByVoice && policy.autoReply) {
                        scheduleNoMicAutoReplyFallback(record)
                        return@launch
                    }

                    val announcement = NotificationReplyHelper.buildAnnouncement(
                        record = record,
                        askForReply = policy.askByVoice,
                    )
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, announcement)
                    onStatusReplyText?.invoke(announcement)
                    onGlowChanged(true, 0.2f)

                    voiceEngine.speakFinal(announcement) {
                        if (!isActive) return@speakFinal
                        val livePolicy = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)
                        if (livePolicy == null || NotificationReplyHelper.isInPhoneCall(appContext)) {
                            finishFlow(keepGlow = false)
                            return@speakFinal
                        }

                        if (!livePolicy.askByVoice) {
                            if (livePolicy.autoReply) {
                                scheduleNoMicAutoReplyFallback(record)
                            } else {
                                finishFlow(keepGlow = false)
                            }
                            return@speakFinal
                        }

                        val hasMicPerm = ContextCompat.checkSelfPermission(
                            appContext,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!hasMicPerm) {
                            if (livePolicy.autoReply) {
                                scheduleNoMicAutoReplyFallback(record)
                            } else {
                                finishFlow(keepGlow = false)
                            }
                            return@speakFinal
                        }
                        listenForSingleReply(record)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    finishFlow(keepGlow = false)
                }
            }
        }
    }

    private fun scheduleNoMicAutoReplyFallback(record: PersonalMessageRecord) {
        listenTimeoutJob?.cancel()
        listenTimeoutJob = scope.launch(Dispatchers.Main) {
            delay(AUTO_REPLY_LISTEN_TIMEOUT_MS)
            if (!isActive) return@launch
            attemptSilentAutoReplyOnTimeout(record)
        }
    }

    private fun listenForSingleReply(record: PersonalMessageRecord) {
        if (!isActive) return
        val autoReplyOn = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)?.autoReply == true
        val handledOrCancelled = AtomicBoolean(false)
        val speechStarted = AtomicBoolean(false)

        onGlowChanged(true, 0.16f)

        listenTimeoutJob?.cancel()
        listenTimeoutJob = scope.launch(Dispatchers.Main) {
            delay(AUTO_REPLY_LISTEN_TIMEOUT_MS)
            if (!isActive || speechStarted.get()) return@launch
            if (!handledOrCancelled.compareAndSet(false, true)) return@launch
            voiceEngine.stopListening()
            if (autoReplyOn) {
                attemptSilentAutoReplyOnTimeout(record)
            } else {
                finishFlow(keepGlow = false)
            }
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
                    val liveAutoReply = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)?.autoReply == true
                    if (liveAutoReply) {
                        attemptSilentAutoReplyOnTimeout(record)
                    } else {
                        finishFlow(keepGlow = false)
                    }
                    return@startListening
                }

                taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, cleaned)
                when (val decision = NotificationReplyHelper.classifyFollowUpReply(cleaned)) {
                    FollowUpReplyDecision.Stop -> {
                        // Explicit stop words ("रहने दो", "मत भेजो", "बंद करो") cancel without auto-reply.
                        finishFlow(keepGlow = false)
                    }

                    FollowUpReplyDecision.AutoAi -> {
                        handleAutoAiReply(record)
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
                if (!isActive) return@startListening
                val liveAutoReply = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)?.autoReply == true
                if (liveAutoReply && !speechStarted.get()) {
                    attemptSilentAutoReplyOnTimeout(record)
                } else {
                    finishFlow(keepGlow = false)
                }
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
     * Silent RemoteInput auto-reply when user gave no response within ~4 seconds.
     * Enforces: per-app toggle ON, never groups/promos/OTP, 20-min cooldown per contact,
     * and NEVER opens any app screen.
     */
    private fun attemptSilentAutoReplyOnTimeout(record: PersonalMessageRecord) {
        if (!isActive) return
        val policy = NotificationPrefs.getAppPolicyForPackage(appContext, record.packageName)
        if (policy == null || !policy.autoReply) {
            finishFlow(keepGlow = false)
            return
        }
        if (NotificationReplyHelper.isAutomatedOrBusinessPromo(record.senderName, record.messageText)) {
            finishFlow(keepGlow = false)
            return
        }
        if (!NotificationPrefs.canAutoReplyToSender(appContext, record.packageName, record.senderName)) {
            finishFlow(keepGlow = false)
            return
        }

        val autoReplyText = NotificationPrefs.getWhatsAppAutoReplyText(appContext)
        val sent = NotificationRadarService.sendAutoReply(
            notifKey = record.notifKey,
            packageName = record.packageName,
            senderName = record.senderName,
            replyText = autoReplyText,
        )

        if (sent) {
            NotificationPrefs.recordAutoReplySent(appContext, record.packageName, record.senderName)
            speakAndFinish("${record.senderName} को ऑटो-रिप्लाई भेज दिया।")
        } else {
            // Do NOT open screen if notification is already gone / RemoteInput unavailable.
            finishFlow(keepGlow = false)
        }
    }

    private fun handleAutoAiReply(record: PersonalMessageRecord) {
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.Main) {
            try {
                onGlowChanged(true, 0.14f)
                val drafted = brainClient.draftPersonalMessageReply(
                    appLabel = record.appLabel,
                    senderName = record.senderName,
                    incomingMessage = record.messageText,
                )
                if (!isActive) return@launch
                if (drafted.isNullOrBlank()) {
                    val offlineReply = GeminiBrainClient.OFFLINE_FRIENDLY_REPLY_HI
                    speakAndFinish(offlineReply)
                    return@launch
                }

                val safeReply = NotificationReplyHelper.sanitizeAiDraftForSensitiveContent(
                    incomingMessage = record.messageText,
                    aiDraft = drafted,
                )
                val spokenConfirm = "भेज दिया ${UserPrefs.getUserTitle(appContext)} — $safeReply"
                val sent = NotificationRadarService.sendAutoReply(
                    notifKey = record.notifKey,
                    packageName = record.packageName,
                    senderName = record.senderName,
                    replyText = safeReply,
                )
                if (sent) {
                    speakAndFinish(spokenConfirm)
                } else {
                    handleDismissedNotificationFallback(
                        record = record,
                        replyText = safeReply,
                        sentSpeechReply = spokenConfirm,
                    )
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
        val spokenConfirm = "भेज दिया ${UserPrefs.getUserTitle(appContext)}।"
        val sent = NotificationRadarService.sendAutoReply(
            notifKey = record.notifKey,
            packageName = record.packageName,
            senderName = record.senderName,
            replyText = manualReply,
        )
        if (sent) {
            speakAndFinish(spokenConfirm)
        } else {
            handleDismissedNotificationFallback(
                record = record,
                replyText = manualReply,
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
        val sig = "${record.packageName.lowercase()}|${record.senderName.trim().lowercase()}|${record.messageText.trim().lowercase()}"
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
        private const val ANNOUNCE_DELAY_MS = 600L
        private const val AUTO_REPLY_LISTEN_TIMEOUT_MS = 4_000L
        private const val DEDUPE_ANNOUNCEMENT_WINDOW_MS = 12_000L
    }
}
