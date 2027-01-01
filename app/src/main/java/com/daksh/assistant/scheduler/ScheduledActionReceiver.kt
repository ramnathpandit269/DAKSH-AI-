package com.daksh.assistant.scheduler

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.daksh.assistant.agent.DakshTaskLoop
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * BroadcastReceiver for fired Scheduled Actions.
 * Removes raw system TextToSpeech alerts — instead wakes the screen and immediately launches
 * ScheduledConfirmActivity which speaks via Gemini Native Audio TTS and listens 10s for Yes/No.
 * Enforces unique taskLockId + maxRetries = 3 so alarms never loop or fire twice.
 */
class ScheduledActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val actionId = intent.getLongExtra(ScheduledActionManager.EXTRA_ACTION_ID, -1L)
        if (actionId <= 0L) return

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (intent.action == ScheduledActionManager.ACTION_DISMISS_SCHEDULED) {
            nm?.cancel(notificationIdFor(actionId))
            val lockExtra = intent.getStringExtra(ScheduledActionManager.EXTRA_TASK_LOCK_ID).orEmpty()
            if (lockExtra.isNotBlank()) {
                ScheduledActionManager.releaseTaskLock(lockExtra)
            }
            CoroutineScope(Dispatchers.IO).launch {
                ScheduledActionStore.markStatus(appCtx, actionId, ScheduledActionStore.STATUS_CANCELLED)
            }
            return
        }

        if (intent.action != ScheduledActionManager.ACTION_FIRE_SCHEDULED) return
        if (DakshTaskLoop.isTaskCancelled) {
            CoroutineScope(Dispatchers.IO).launch {
                ScheduledActionStore.markStatus(appCtx, actionId, ScheduledActionStore.STATUS_CANCELLED)
            }
            return
        }

        val pendingResult = goAsync()
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        @Suppress("DEPRECATION")
        val wakeLock = runCatching {
            pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "daksh:scheduled_receiver_wake_$actionId",
            )?.apply {
                setReferenceCounted(false)
                acquire(RECEIVER_WAKE_LOCK_MS)
            }
        }.getOrNull()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Atomic claim prevents duplicate triggers and enforces maxRetries = 3
                val claimed = ScheduledActionStore.tryClaimForExecution(
                    appCtx,
                    actionId,
                    maxRetries = ScheduledActionManager.MAX_RETRIES,
                )
                if (!claimed) return@launch

                val scheduled = ScheduledActionStore.getById(appCtx, actionId) ?: return@launch
                ensureNotificationChannel(appCtx, nm)

                val lockKey = scheduled.taskLockId.ifBlank { "sched_${scheduled.type.actionTypeCode}_$actionId" }
                val promptText = ScheduledActionManager.buildConfirmationPromptHi(scheduled)

                val confirmIntent = Intent(appCtx, ScheduledConfirmActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                    putExtra(ScheduledActionManager.EXTRA_ACTION_ID, actionId)
                    putExtra(ScheduledActionManager.EXTRA_TASK_LOCK_ID, lockKey)
                }

                val confirmPendingIntent = PendingIntent.getActivity(
                    appCtx,
                    (actionId.toInt() * 10) + 1,
                    confirmIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val confirmNowIntent = Intent(appCtx, ScheduledConfirmActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                    putExtra(ScheduledActionManager.EXTRA_ACTION_ID, actionId)
                    putExtra(ScheduledActionManager.EXTRA_TASK_LOCK_ID, lockKey)
                    putExtra(ScheduledActionManager.EXTRA_AUTO_CONFIRM, true)
                }

                val confirmNowPendingIntent = PendingIntent.getActivity(
                    appCtx,
                    (actionId.toInt() * 10) + 3,
                    confirmNowIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val dismissIntent = Intent(appCtx, ScheduledActionReceiver::class.java).apply {
                    action = ScheduledActionManager.ACTION_DISMISS_SCHEDULED
                    putExtra(ScheduledActionManager.EXTRA_ACTION_ID, actionId)
                    putExtra(ScheduledActionManager.EXTRA_TASK_LOCK_ID, lockKey)
                }
                val dismissPendingIntent = PendingIntent.getBroadcast(
                    appCtx,
                    (actionId.toInt() * 10) + 2,
                    dismissIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val notification = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("समय हो गया: ${scheduled.type.labelHi}")
                    .setContentText(scheduled.displayLabel)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(promptText))
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .setContentIntent(confirmPendingIntent)
                    .setFullScreenIntent(confirmPendingIntent, true)
                    .addAction(0, "हाँ, करो", confirmNowPendingIntent)
                    .addAction(0, "नहीं", dismissPendingIntent)
                    .build()

                runCatching {
                    nm?.notify(notificationIdFor(actionId), notification)
                }

                // Immediately attempt to open wake-up voice confirmation screen
                runCatching {
                    appCtx.startActivity(confirmIntent)
                }
            } finally {
                runCatching {
                    if (wakeLock?.isHeld == true) {
                        wakeLock.release()
                    }
                }
                pendingResult.finish()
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
            description = "Daksh के समयबद्ध कॉल और वीडियो कॉल कन्फ़र्मेशन अलर्ट"
            enableVibration(true)
            lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    private fun notificationIdFor(actionId: Long): Int = 44_000 + (actionId % 10_000).toInt()

    companion object {
        private const val CHANNEL_ID = "daksh_scheduled_actions"
        private const val RECEIVER_WAKE_LOCK_MS = 15_000L
    }
}
