package com.daksh.assistant.scheduler

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import com.daksh.assistant.MainActivity
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.system.KeepAwakeController
import com.daksh.assistant.ui.FloatingDakshService
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * BAL-safe BroadcastReceiver for fired Scheduled Actions (Android 14/15 compliant).
 * Always posts a high-priority notification with a 1-tap action button + Dismiss button
 * and speaks a concise Hindi TTS alert. Only auto-launches the target Intent immediately
 * if Daksh's foreground UI or active visible overlay is currently on screen.
 */
class ScheduledActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val actionId = intent.getLongExtra(ScheduledActionManager.EXTRA_ACTION_ID, -1L)
        if (actionId <= 0L) return

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (intent.action == ScheduledActionManager.ACTION_DISMISS_SCHEDULED) {
            nm?.cancel(notificationIdFor(actionId))
            return
        }

        if (intent.action != ScheduledActionManager.ACTION_FIRE_SCHEDULED) return

        val pendingResult = goAsync()
        val wakeToken = "sched_cue:$actionId"
        KeepAwakeController.setActive(appCtx, wakeToken, true, holdWakeLock = true)
        CoroutineScope(Dispatchers.IO).launch {
            var handedOffToTts = false
            try {
                val scheduled = ScheduledActionStore.getById(appCtx, actionId) ?: return@launch
                if (scheduled.status != ScheduledActionStore.STATUS_PENDING) return@launch

                ScheduledActionStore.markStatus(appCtx, actionId, ScheduledActionStore.STATUS_FIRED)
                ensureNotificationChannel(appCtx, nm)

                val title = UserPrefs.getUserTitle(appCtx).ifBlank { "दोस्त" }
                val resolved = ScheduledActionManager.resolveTargetIntent(appCtx, scheduled)
                val spokenAlert = if (!resolved.canAutoLaunch && scheduled.type != ScheduledActionType.REMINDER) {
                    "$title, ${resolved.notificationText}"
                } else {
                    "$title, समय हो गया है: ${scheduled.displayLabel}।"
                }

                val actionPendingIntent = PendingIntent.getActivity(
                    appCtx,
                    (actionId.toInt() * 10) + 1,
                    resolved.intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val dismissIntent = Intent(appCtx, ScheduledActionReceiver::class.java).apply {
                    action = ScheduledActionManager.ACTION_DISMISS_SCHEDULED
                    putExtra(ScheduledActionManager.EXTRA_ACTION_ID, actionId)
                }
                val dismissPendingIntent = PendingIntent.getBroadcast(
                    appCtx,
                    (actionId.toInt() * 10) + 2,
                    dismissIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val openAppIntent = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                val openAppPendingIntent = PendingIntent.getActivity(
                    appCtx,
                    (actionId.toInt() * 10) + 3,
                    openAppIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val notification = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("समय हो गया: ${scheduled.type.labelHi}")
                    .setContentText(resolved.notificationText)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(spokenAlert))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setAutoCancel(true)
                    .setContentIntent(openAppPendingIntent)
                    .addAction(0, resolved.buttonLabelHi, actionPendingIntent)
                    .addAction(0, "Dismiss", dismissPendingIntent)
                    .build()

                runCatching {
                    nm?.notify(notificationIdFor(actionId), notification)
                }

                // Android 14/15 BAL-safe rule: auto-launch ONLY when Daksh foreground UI or visible overlay is active
                val canAutoLaunch = ScheduledActionManager.isAppForeground || FloatingDakshService.isRunning.value
                if (canAutoLaunch && resolved.canAutoLaunch && scheduled.type != ScheduledActionType.REMINDER) {
                    runCatching { appCtx.startActivity(resolved.intent) }
                }

                handedOffToTts = true
                speakShortAlertSafe(appCtx, spokenAlert, wakeToken)
            } finally {
                if (!handedOffToTts) {
                    KeepAwakeController.setActive(appCtx, wakeToken, false)
                }
                pendingResult.finish()
            }
        }
    }

    private fun speakShortAlertSafe(context: Context, text: String, wakeToken: String) {
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            var ttsRef: TextToSpeech? = null
            val releaseTtsAndLock = {
                runCatching { ttsRef?.shutdown() }
                KeepAwakeController.setActive(context, wakeToken, false)
            }
            val shutdownRunnable = Runnable {
                releaseTtsAndLock()
            }
            try {
                ttsRef = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        runCatching {
                            ttsRef?.language = Locale.forLanguageTag("hi-IN")
                            ttsRef?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit
                                override fun onDone(utteranceId: String?) {
                                    mainHandler.post {
                                        mainHandler.removeCallbacks(shutdownRunnable)
                                        releaseTtsAndLock()
                                    }
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    mainHandler.post {
                                        mainHandler.removeCallbacks(shutdownRunnable)
                                        releaseTtsAndLock()
                                    }
                                }

                                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                    mainHandler.post {
                                        mainHandler.removeCallbacks(shutdownRunnable)
                                        releaseTtsAndLock()
                                    }
                                }
                            })
                            val res = ttsRef?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "daksh_sched_alert")
                            if (res == TextToSpeech.ERROR) {
                                mainHandler.removeCallbacks(shutdownRunnable)
                                releaseTtsAndLock()
                            }
                        }.onFailure {
                            mainHandler.removeCallbacks(shutdownRunnable)
                            releaseTtsAndLock()
                        }
                    } else {
                        mainHandler.removeCallbacks(shutdownRunnable)
                        releaseTtsAndLock()
                    }
                }
                mainHandler.postDelayed(shutdownRunnable, 12_000L)
            } catch (_: Throwable) {
                mainHandler.removeCallbacks(shutdownRunnable)
                releaseTtsAndLock()
            }
        }
    }

    private fun ensureNotificationChannel(context: Context, nm: NotificationManager?) {
        if (nm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "शेड्यूल किए गए काम",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Daksh के समयबद्ध रिमाइंडर और एक्शन अलर्ट"
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    private fun notificationIdFor(actionId: Long): Int = 44_000 + (actionId % 10_000).toInt()

    companion object {
        private const val CHANNEL_ID = "daksh_scheduled_actions"
    }
}
