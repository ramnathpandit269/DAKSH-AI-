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
import com.daksh.assistant.voice.FillerVoiceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    @Volatile
    var isActive: Boolean = false
        private set

    private var activeJob: Job? = null

    fun onNewPersonalMessage(record: PersonalMessageRecord) {
        mainHandler.post {
            if (!NotificationPrefs.isAutoReadEnabled(appContext)) return@post
            if (NotificationReplyHelper.isInPhoneCall(appContext)) return@post
            if (isActive || isHostBusy()) return@post
            if (voiceEngine.isListening.value || voiceEngine.isSpeaking.value) return@post

            isActive = true
            activeJob?.cancel()
            activeJob = scope.launch(Dispatchers.Main) {
                try {
                    delay(ANNOUNCE_DELAY_MS)
                    if (!isActive ||
                        !NotificationPrefs.isAutoReadEnabled(appContext) ||
                        NotificationReplyHelper.isInPhoneCall(appContext) ||
                        isHostBusy() ||
                        voiceEngine.isListening.value ||
                        voiceEngine.isSpeaking.value
                    ) {
                        finishFlow(keepGlow = false)
                        return@launch
                    }

                    val announcement = NotificationReplyHelper.buildAnnouncement(record)
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, announcement)
                    onStatusReplyText?.invoke(announcement)
                    onGlowChanged(true, 0.2f)

                    voiceEngine.speakFinal(announcement) {
                        if (!isActive) return@speakFinal
                        val hasMicPerm = ContextCompat.checkSelfPermission(
                            appContext,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!hasMicPerm ||
                            !NotificationPrefs.isAutoReadEnabled(appContext) ||
                            NotificationReplyHelper.isInPhoneCall(appContext)
                        ) {
                            finishFlow(keepGlow = false)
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

    private fun listenForSingleReply(record: PersonalMessageRecord) {
        if (!isActive) return
        onGlowChanged(true, 0.16f)
        voiceEngine.startListening(
            onTranscript = { transcript ->
                voiceEngine.stopListening()
                if (!isActive) return@startListening
                val cleaned = transcript.trim()
                if (cleaned.isNotEmpty()) {
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, cleaned)
                }
                when (val decision = NotificationReplyHelper.classifyFollowUpReply(cleaned)) {
                    FollowUpReplyDecision.Stop -> {
                        // Stop words close mic silently (0 API).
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
                voiceEngine.stopListening()
                finishFlow(keepGlow = false)
            },
            onAmplitude = { amp ->
                if (isActive) {
                    onGlowChanged(true, amp)
                }
            },
        )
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
                val sent = DakshNotificationListener.replyDirect(record.notifKey, safeReply)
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
        val sent = DakshNotificationListener.replyDirect(record.notifKey, manualReply)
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

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
        if (isActive) {
            isActive = false
            voiceEngine.stopListening()
        }
    }

    private fun finishFlow(keepGlow: Boolean) {
        activeJob = null
        isActive = false
        if (!keepGlow) {
            onGlowChanged(false, 0f)
        }
    }

    companion object {
        private const val ANNOUNCE_DELAY_MS = 600L
    }
}
