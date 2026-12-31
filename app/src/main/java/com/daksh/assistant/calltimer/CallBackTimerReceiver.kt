package com.daksh.assistant.calltimer

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class CallBackTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> {
                CallBackTimerManager.rescheduleAllPending(context)
            }

            CallBackTimerManager.ACTION_TIMER_FIRED -> {
                val timerId = intent.getIntExtra(CallBackTimerManager.EXTRA_TIMER_ID, -1)
                if (timerId <= 0) return
                val contactName = intent.getStringExtra(CallBackTimerManager.EXTRA_CONTACT_NAME).orEmpty().ifBlank { "संपर्क" }
                val phoneNumber = intent.getStringExtra(CallBackTimerManager.EXTRA_PHONE_NUMBER)?.takeIf { it.isNotBlank() }
                val actionMode = CallTimerActionMode.fromId(intent.getStringExtra(CallBackTimerManager.EXTRA_ACTION_MODE))
                val sourceText = intent.getStringExtra(CallBackTimerManager.EXTRA_SOURCE_TEXT).orEmpty()

                val removed = CallTimerPrefs.removeTimer(context, timerId)
                val entry = removed ?: CallBackTimerEntry(
                    id = timerId,
                    contactName = contactName,
                    phoneNumber = phoneNumber,
                    triggerAtMs = System.currentTimeMillis(),
                    actionMode = actionMode,
                    sourceText = sourceText,
                    createdAtMs = System.currentTimeMillis(),
                )
                CallBackTimerManager.showFiredTimerNotification(context, entry)
                if (entry.actionMode == CallTimerActionMode.AUTO_DIAL) {
                    CallBackTimerManager.openDialerOrCall(
                        context = context,
                        phoneNumber = entry.phoneNumber,
                        preferDirectCall = true,
                    )
                }
            }

            CallBackTimerManager.ACTION_CALL_NOW -> {
                val timerId = intent.getIntExtra(CallBackTimerManager.EXTRA_TIMER_ID, -1)
                val phoneNumber = intent.getStringExtra(CallBackTimerManager.EXTRA_PHONE_NUMBER)
                if (timerId > 0) {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.cancel(timerId)
                }
                CallBackTimerManager.openDialerOrCall(
                    context = context,
                    phoneNumber = phoneNumber,
                    preferDirectCall = true,
                )
            }

            CallBackTimerManager.ACTION_DISMISS -> {
                val timerId = intent.getIntExtra(CallBackTimerManager.EXTRA_TIMER_ID, -1)
                if (timerId > 0) {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.cancel(timerId)
                }
            }
        }
    }
}
