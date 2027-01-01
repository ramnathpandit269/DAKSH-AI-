package com.daksh.assistant.scheduler

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.ui.theme.DakshTheme
import com.daksh.assistant.voice.FillerVoiceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen wake-up voice confirmation prompt for scheduled calls, WhatsApp video calls,
 * messages, and reminders.
 * Speaks via FillerVoiceEngine (Gemini Native Audio TTS with offline hi-IN fallback),
 * listens for up to 10 seconds for Yes/No, and executes or cancels cleanly without looping.
 */
class ScheduledConfirmActivity : ComponentActivity() {

    private var voiceEngine: FillerVoiceEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var flowJob: Job? = null
    private var countdownJob: Job? = null

    private val decisionMade = AtomicBoolean(false)
    private var activeAction: ScheduledAction? = null
    private var activeLockKey: String = ""
    private var listenAttempts = 0

    private var uiActionState by mutableStateOf<ScheduledAction?>(null)
    private var uiStage by mutableStateOf(ConfirmStage.SPEAKING)
    private var uiStatusText by mutableStateOf("समय हो गया है, पूछ रहा हूँ...")
    private var uiTranscriptText by mutableStateOf("")
    private var uiSecondsLeft by mutableIntStateOf(LISTEN_TIMEOUT_SECONDS)

    private val callPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = activeAction
        if (granted && action != null) {
            executeActionNow(action)
        } else {
            finishCancelled("Phone Call (CALL_PHONE) अनुमति नहीं मिली, इसलिए कॉल रद्द कर दी गई।")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        wakeScreenAndDismissKeyguard()

        val actionId = intent.getLongExtra(ScheduledActionManager.EXTRA_ACTION_ID, -1L)
        val lockExtra = intent.getStringExtra(ScheduledActionManager.EXTRA_TASK_LOCK_ID).orEmpty()
        activeLockKey = lockExtra.ifBlank { "confirm_$actionId" }

        if (actionId <= 0L || DakshTaskLoop.isTaskCancelled) {
            cancelNotification(actionId)
            finish()
            return
        }

        if (!ScheduledActionManager.tryAcquireTaskLock(activeLockKey)) {
            finish()
            return
        }

        voiceEngine = FillerVoiceEngine(applicationContext)

        setContent {
            DakshTheme {
                ScheduledConfirmScreen(
                    action = uiActionState,
                    stage = uiStage,
                    statusText = uiStatusText,
                    transcriptText = uiTranscriptText,
                    secondsLeft = uiSecondsLeft,
                    onConfirm = {
                        activeAction?.let { onUserApproved(it) }
                    },
                    onCancel = {
                        finishCancelled("ठीक है, काम रद्द कर दिया।")
                    },
                )
            }
        }

        val autoConfirm = intent.getBooleanExtra(ScheduledActionManager.EXTRA_AUTO_CONFIRM, false)
        loadAndStartPrompt(actionId, autoConfirm)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(ScheduledActionManager.EXTRA_AUTO_CONFIRM, false)) {
            activeAction?.let { onUserApproved(it) }
        }
    }

    private fun wakeScreenAndDismissKeyguard() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
                )
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { km?.requestDismissKeyguard(this, null) }
            }

            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            @Suppress("DEPRECATION")
            val wl = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "daksh:scheduled_confirm_wake",
            )
            wl?.setReferenceCounted(false)
            wl?.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLock = wl
        } catch (_: Throwable) {
            // Keep confirmation flow alive even on restrictive OEM ROMs.
        }
    }

    private fun loadAndStartPrompt(actionId: Long, autoConfirm: Boolean = false) {
        flowJob?.cancel()
        flowJob = lifecycleScope.launch {
            val action = withContext(Dispatchers.IO) {
                ScheduledActionStore.getById(applicationContext, actionId)
            }
            if (action == null ||
                action.status == ScheduledActionStore.STATUS_CANCELLED ||
                action.status == ScheduledActionStore.STATUS_COMPLETED ||
                DakshTaskLoop.isTaskCancelled
            ) {
                cancelNotification(actionId)
                releaseResources()
                finish()
                return@launch
            }

            activeAction = action
            uiActionState = action

            if (autoConfirm) {
                onUserApproved(action)
                return@launch
            }

            uiStage = ConfirmStage.SPEAKING

            val promptHi = ScheduledActionManager.buildConfirmationPromptHi(action)
            uiStatusText = promptHi

            // Speak prompt via Gemini Native Audio TTS (with offline hi-IN fallback)
            voiceEngine?.speakAndAwait(promptHi)

            if (decisionMade.get() || DakshTaskLoop.isTaskCancelled) {
                if (DakshTaskLoop.isTaskCancelled) {
                    finishCancelled("टास्क रद्द कर दिया गया।")
                }
                return@launch
            }

            startListenWindowWithTimeout(action)
        }
    }

    private fun startListenWindowWithTimeout(action: ScheduledAction) {
        uiStage = ConfirmStage.LISTENING
        uiSecondsLeft = LISTEN_TIMEOUT_SECONDS
        uiStatusText = "सुन रहा हूँ... हाँ या ना में बताएं।"

        countdownJob?.cancel()
        countdownJob = lifecycleScope.launch {
            var remaining = LISTEN_TIMEOUT_SECONDS
            while (isActive && remaining > 0 && !decisionMade.get()) {
                uiSecondsLeft = remaining
                if (DakshTaskLoop.isTaskCancelled) {
                    finishCancelled("टास्क रद्द कर दिया गया।")
                    return@launch
                }
                delay(1_000L)
                remaining -= 1
            }
            if (!decisionMade.get()) {
                uiSecondsLeft = 0
                finishCancelled("कोई जवाब नहीं मिला, इसलिए यह काम रद्द कर दिया गया।")
            }
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPerm) {
            uiStatusText = "माइक अनुमति नहीं है — कृपया नीचे हाँ या ना चुनें।"
            return
        }

        listenOnce(action)
    }

    private fun listenOnce(action: ScheduledAction) {
        if (decisionMade.get() || uiSecondsLeft <= 0 || DakshTaskLoop.isTaskCancelled) return
        if (listenAttempts >= ScheduledActionManager.MAX_RETRIES) return
        listenAttempts += 1

        voiceEngine?.startListening(
            onTranscript = { text ->
                if (decisionMade.get()) return@startListening
                uiTranscriptText = text
                handleVoiceReply(action, text)
            },
            onError = {
                if (decisionMade.get()) return@startListening
                if (uiSecondsLeft > 1 && listenAttempts < ScheduledActionManager.MAX_RETRIES) {
                    lifecycleScope.launch {
                        delay(350L)
                        if (!decisionMade.get() && uiSecondsLeft > 1) {
                            listenOnce(action)
                        }
                    }
                }
            },
            onPartialResult = { partial ->
                if (decisionMade.get()) return@startListening
                uiTranscriptText = partial
                if (ScheduledActionManager.isAffirmativeReply(partial) ||
                    ScheduledActionManager.isNegativeReply(partial)
                ) {
                    handleVoiceReply(action, partial)
                }
            },
        )
    }

    private fun handleVoiceReply(action: ScheduledAction, text: String) {
        when {
            ScheduledActionManager.isAffirmativeReply(text) -> {
                onUserApproved(action)
            }
            ScheduledActionManager.isNegativeReply(text) -> {
                finishCancelled("ठीक है, यह काम रद्द कर दिया।")
            }
            uiSecondsLeft > 2 && listenAttempts < ScheduledActionManager.MAX_RETRIES -> {
                uiStatusText = "साफ़ समझ नहीं आया — कृपया 'हाँ' या 'ना' बोलें।"
                lifecycleScope.launch {
                    delay(250L)
                    if (!decisionMade.get() && uiSecondsLeft > 1) {
                        listenOnce(action)
                    }
                }
            }
        }
    }

    private fun onUserApproved(action: ScheduledAction) {
        if (decisionMade.get()) return
        // Immediately cancel auto-dismiss timeout and clear notification/audio the moment user confirms
        countdownJob?.cancel()
        countdownJob = null
        voiceEngine?.stopListening()
        voiceEngine?.stopAll()
        cancelNotification(action.id)

        if (action.type == ScheduledActionType.CALL_CONTACT) {
            val hasCallPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CALL_PHONE,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasCallPerm) {
                uiStage = ConfirmStage.EXECUTING
                uiStatusText = "सीधे कॉल के लिए अनुमति मांग रहा हूँ..."
                callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                return
            }
        }
        executeActionNow(action)
    }

    private fun executeActionNow(action: ScheduledAction) {
        if (!decisionMade.compareAndSet(false, true)) return
        countdownJob?.cancel()
        voiceEngine?.stopListening()
        cancelNotification(action.id)
        uiStage = ConfirmStage.EXECUTING
        uiStatusText = "अभी कर रहा हूँ..."

        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                ScheduledActionManager.executeConfirmedAction(applicationContext, action)
            }
            uiStatusText = outcome.statusMessageHi
            if (!outcome.success) {
                voiceEngine?.speakAndAwait(outcome.statusMessageHi)
            } else if (action.type == ScheduledActionType.REMINDER) {
                voiceEngine?.speakAndAwait(outcome.statusMessageHi)
            }
            releaseResources()
            finish()
        }
    }

    private fun finishCancelled(messageHi: String) {
        if (!decisionMade.compareAndSet(false, true)) return
        countdownJob?.cancel()
        voiceEngine?.stopListening()
        val actionId = activeAction?.id ?: intent.getLongExtra(ScheduledActionManager.EXTRA_ACTION_ID, -1L)
        cancelNotification(actionId)
        uiStage = ConfirmStage.CANCELLED
        uiStatusText = messageHi

        lifecycleScope.launch {
            if (actionId > 0L) {
                withContext(Dispatchers.IO) {
                    ScheduledActionStore.markStatus(
                        applicationContext,
                        actionId,
                        ScheduledActionStore.STATUS_CANCELLED,
                    )
                }
            }
            runCatching { voiceEngine?.speakAndAwait(messageHi) }
            releaseResources()
            finish()
        }
    }

    private fun cancelNotification(actionId: Long) {
        if (actionId <= 0L) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { nm?.cancel(44_000 + (actionId % 10_000).toInt()) }
    }

    private fun releaseResources() {
        countdownJob?.cancel()
        flowJob?.cancel()
        runCatching { voiceEngine?.stopAll() }
        runCatching { voiceEngine?.release() }
        voiceEngine = null
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
        if (activeLockKey.isNotBlank()) {
            ScheduledActionManager.releaseTaskLock(activeLockKey)
            activeLockKey = ""
        }
    }

    override fun onDestroy() {
        releaseResources()
        super.onDestroy()
    }

    companion object {
        private const val LISTEN_TIMEOUT_SECONDS = 10
        private const val WAKE_LOCK_TIMEOUT_MS = 25_000L
    }
}

private enum class ConfirmStage {
    SPEAKING,
    LISTENING,
    EXECUTING,
    CANCELLED,
}

@Composable
private fun ScheduledConfirmScreen(
    action: ScheduledAction?,
    stage: ConfirmStage,
    statusText: String,
    transcriptText: String,
    secondsLeft: Int,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val icon = when (action?.type) {
        ScheduledActionType.WHATSAPP_VIDEO_CALL -> Icons.Rounded.Videocam
        ScheduledActionType.WHATSAPP_VOICE_CALL,
        ScheduledActionType.CALL_CONTACT -> Icons.Rounded.Call
        else -> Icons.Rounded.NotificationsActive
    }
    val stageBadge = when (stage) {
        ConfirmStage.SPEAKING -> "बोल रहा हूँ..."
        ConfirmStage.LISTENING -> "सुन रहा हूँ ($secondsLeft सेकंड)"
        ConfirmStage.EXECUTING -> "चला रहा हूँ..."
        ConfirmStage.CANCELLED -> "रद्द किया गया"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background.copy(alpha = 0.94f))
            .padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .testTag("scheduled_confirm_card"),
            shape = RoundedCornerShape(24.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.outline),
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = scheme.primaryContainer,
                    border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f)),
                    modifier = Modifier.size(68.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = action?.type?.labelHi ?: "शेड्यूल अलर्ट",
                            tint = scheme.primary,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }

                Text(
                    text = action?.type?.labelHi ?: "समय हो गया",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                )

                Text(
                    text = action?.contactName?.ifBlank { action.displayLabel }
                        ?: action?.displayLabel
                        ?: "शेड्यूल किया गया काम",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    textAlign = TextAlign.Center,
                )

                if (!action?.messageBody.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = scheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = action?.messageBody.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (stage == ConfirmStage.LISTENING) Icons.Rounded.Mic else Icons.Rounded.GraphicEq,
                        contentDescription = stageBadge,
                        tint = if (stage == ConfirmStage.CANCELLED) scheme.error else scheme.secondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stageBadge,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (stage == ConfirmStage.CANCELLED) scheme.error else scheme.secondary,
                    )
                }

                if (stage == ConfirmStage.LISTENING) {
                    LinearProgressIndicator(
                        progress = { (secondsLeft / 10f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        color = scheme.primary,
                        trackColor = scheme.surfaceVariant,
                    )
                }

                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                if (transcriptText.isNotBlank()) {
                    Text(
                        text = "आपने कहा: \"$transcriptText\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onPrimaryContainer,
                        textAlign = TextAlign.Center,
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        enabled = stage != ConfirmStage.EXECUTING && stage != ConfirmStage.CANCELLED,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("scheduled_confirm_cancel_button")
                            .semantics { contentDescription = "नहीं, रद्द करो" },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.7f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("नहीं")
                    }

                    Button(
                        onClick = onConfirm,
                        enabled = stage != ConfirmStage.EXECUTING && stage != ConfirmStage.CANCELLED,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("scheduled_confirm_yes_button")
                            .semantics { contentDescription = "हाँ, अभी करो" },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("हाँ, करो")
                    }
                }
            }
        }
    }
}
