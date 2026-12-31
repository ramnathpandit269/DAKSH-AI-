package com.daksh.assistant.calltimer

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.R
import java.util.concurrent.atomic.AtomicInteger

sealed class DetectedCallBackIntent {
    data class ScheduleTimer(
        val delayMs: Long,
        val labelHi: String,
    ) : DetectedCallBackIntent()

    data object ImmediateCallRequest : DetectedCallBackIntent()
}

object CallBackTimerManager {
    const val CHANNEL_CALL_TIMERS = "daksh_call_back_timers"
    const val CHANNEL_SPAM_ALERTS = "daksh_spam_alerts"

    const val ACTION_TIMER_FIRED = "com.daksh.assistant.calltimer.TIMER_FIRED"
    const val ACTION_CALL_NOW = "com.daksh.assistant.calltimer.CALL_NOW"
    const val ACTION_DISMISS = "com.daksh.assistant.calltimer.DISMISS"

    const val EXTRA_TIMER_ID = "extra_timer_id"
    const val EXTRA_CONTACT_NAME = "extra_contact_name"
    const val EXTRA_PHONE_NUMBER = "extra_phone_number"
    const val EXTRA_ACTION_MODE = "extra_action_mode"
    const val EXTRA_SOURCE_TEXT = "extra_source_text"

    private val idCounter = AtomicInteger((System.currentTimeMillis() and 0x7FFF).toInt())

    private val MINUTES_CALLBACK_REGEX = Regex(
        """(\d{1,3})\s*(?:मिनट|min(?:ute)?s?)\s*(?:बाद|में|me|mein|baad|later)?\s*(?:कॉल|call|फोन|phone)""",
        RegexOption.IGNORE_CASE,
    )
    private val HOURS_CALLBACK_REGEX = Regex(
        """(\d{1,2})\s*(?:घंटे|घंटा|hour|hr)s?\s*(?:बाद|में|me|mein|baad|later)?\s*(?:कॉल|call|फोन|phone)""",
        RegexOption.IGNORE_CASE,
    )
    private val DAYS_CALLBACK_REGEX = Regex(
        """(?:(\d{1,2})\s*(?:दिन|day)s?|थोड़े\s*दिन|thode\s*din)\s*(?:बाद|में|me|mein|baad|later)?\s*(?:कॉल|call|फोन|phone)""",
        RegexOption.IGNORE_CASE,
    )
    private val LATER_CALLBACK_REGEX = Regex(
        """(?:थोड़ी\s*देर\s*(?:में|बाद)|थोड़ा\s*देर\s*(?:में|बाद)|thodi\s*der\s*(?:me|mein|baad)|baad\s*me(?:in)?|call\s*(?:you\s*)?later)\s*(?:कॉल|call|फोन|phone|करता|करती|करूँगा|करूंगा|lagaunga|karunga)?""",
        RegexOption.IGNORE_CASE,
    )
    private val CALL_REQUEST_REGEX = Regex(
        """(?:कॉल\s*लगाओ|कॉल\s*करो|फोन\s*करो|मुझे\s*कॉल\s*करो|call\s*me|call\s*karo|call\s*lagao|phone\s*karo|give\s*me\s*a\s*call|baat\s*karo\s*call\s*pe)""",
        RegexOption.IGNORE_CASE,
    )
    private val CALL_PROMISE_WORDS = listOf("कॉल करता", "कॉल करती", "कॉल करूँगा", "कॉल करूंगा", "call करूंगा", "call karta", "call karunga", "call later", "कॉल लगाता")

    fun detectCallBackIntent(rawText: String, defaultDelayMin: Int): DetectedCallBackIntent? {
        val text = rawText.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()

        MINUTES_CALLBACK_REGEX.find(text)?.let { match ->
            val mins = match.groupValues.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 720)
            if (mins != null) {
                return DetectedCallBackIntent.ScheduleTimer(
                    delayMs = mins * 60_000L,
                    labelHi = "$mins मिनट बाद",
                )
            }
        }

        HOURS_CALLBACK_REGEX.find(text)?.let { match ->
            val hrs = match.groupValues.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 72)
            if (hrs != null) {
                return DetectedCallBackIntent.ScheduleTimer(
                    delayMs = hrs * 3_600_000L,
                    labelHi = "$hrs घंटे बाद",
                )
            }
        }

        DAYS_CALLBACK_REGEX.find(text)?.let { match ->
            val days = match.groupValues.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 14) ?: 1
            return DetectedCallBackIntent.ScheduleTimer(
                delayMs = days * 86_400_000L,
                labelHi = "$days दिन बाद",
            )
        }

        if (LATER_CALLBACK_REGEX.containsMatchIn(text) &&
            (CALL_PROMISE_WORDS.any { lower.contains(it) } || lower.contains("call") || lower.contains("कॉल") || lower.contains("फोन"))
        ) {
            val safeMin = defaultDelayMin.coerceIn(1, 10_080)
            return DetectedCallBackIntent.ScheduleTimer(
                delayMs = safeMin * 60_000L,
                labelHi = "$safeMin मिनट बाद",
            )
        }

        if (CALL_REQUEST_REGEX.containsMatchIn(text)) {
            return DetectedCallBackIntent.ImmediateCallRequest
        }

        return null
    }

    fun scheduleTimer(
        context: Context,
        contactName: String,
        delayMs: Long,
        sourceText: String,
        explicitPhone: String? = null,
        explicitMode: CallTimerActionMode? = null,
    ): CallBackTimerEntry {
        val appCtx = context.applicationContext
        val id = idCounter.incrementAndGet() and 0x7FFF_FFFF
        val now = System.currentTimeMillis()
        val triggerAt = now + delayMs.coerceAtLeast(10_000L)
        val phone = explicitPhone?.takeIf { it.isNotBlank() } ?: resolvePhoneNumberForContact(appCtx, contactName)
        val mode = explicitMode ?: CallTimerPrefs.getActionMode(appCtx)
        val entry = CallBackTimerEntry(
            id = id,
            contactName = contactName.trim().ifBlank { "संपर्क" },
            phoneNumber = phone,
            triggerAtMs = triggerAt,
            actionMode = mode,
            sourceText = sourceText.take(140),
            createdAtMs = now,
        )
        CallTimerPrefs.upsertTimer(appCtx, entry)
        scheduleAlarmForEntry(appCtx, entry)
        return entry
    }

    fun scheduleAlarmForEntry(context: Context, entry: CallBackTimerEntry) {
        val appCtx = context.applicationContext
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pending = buildFiredPendingIntent(appCtx, entry)
        runCatching {
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alarmManager.canScheduleExactAlarms()
            } else {
                true
            }
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    entry.triggerAtMs,
                    pending,
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    entry.triggerAtMs,
                    pending,
                )
            }
        }.onFailure {
            runCatching {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    entry.triggerAtMs,
                    pending,
                )
            }
        }
    }

    fun cancelTimer(context: Context, timerId: Int) {
        val appCtx = context.applicationContext
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val dummyIntent = Intent(appCtx, CallBackTimerReceiver::class.java).apply {
            action = ACTION_TIMER_FIRED
        }
        val pi = PendingIntent.getBroadcast(
            appCtx,
            timerId,
            dummyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching { alarmManager?.cancel(pi) }
        pi.cancel()
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(timerId)
        CallTimerPrefs.removeTimer(appCtx, timerId)
    }

    fun rescheduleAllPending(context: Context) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        for (entry in CallTimerPrefs.getPendingTimers(appCtx)) {
            if (entry.triggerAtMs > now + 2_000L) {
                scheduleAlarmForEntry(appCtx, entry)
            }
        }
    }

    fun resolvePhoneNumberForContact(context: Context, contactName: String): String? {
        val target = contactName.trim()
        if (target.length < 2) return null
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        return runCatching {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            context.contentResolver.query(
                uri,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$target%"),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(1)?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    fun openDialerOrCall(context: Context, phoneNumber: String?, preferDirectCall: Boolean) {
        val cleanNum = phoneNumber?.replace(Regex("[^+\\d]"), "").orEmpty()
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED

        val intent = when {
            preferDirectCall && hasCallPerm && cleanNum.isNotEmpty() ->
                Intent(Intent.ACTION_CALL, Uri.parse("tel:$cleanNum"))
            cleanNum.isNotEmpty() ->
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanNum"))
            else ->
                Intent(Intent.ACTION_DIAL)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun playShortAlertChime(context: Context) {
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val ringtone = RingtoneManager.getRingtone(context.applicationContext, uri)
            ringtone?.play()
        }
    }

    fun triggerImmediateCallRequestAlert(
        context: Context,
        senderName: String,
        appLabel: String,
        messageText: String,
    ) {
        val appCtx = context.applicationContext
        ensureNotificationChannels(appCtx)
        playShortAlertChime(appCtx)
        val phone = resolvePhoneNumberForContact(appCtx, senderName)
        val notifId = 50_000 + (senderName.hashCode() and 0x1FFF)

        val callNowPi = PendingIntent.getBroadcast(
            appCtx,
            notifId + 1,
            Intent(appCtx, CallBackTimerReceiver::class.java).apply {
                action = ACTION_CALL_NOW
                putExtra(EXTRA_TIMER_ID, notifId)
                putExtra(EXTRA_PHONE_NUMBER, phone.orEmpty())
                putExtra(EXTRA_CONTACT_NAME, senderName)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissPi = PendingIntent.getBroadcast(
            appCtx,
            notifId + 2,
            Intent(appCtx, CallBackTimerReceiver::class.java).apply {
                action = ACTION_DISMISS
                putExtra(EXTRA_TIMER_ID, notifId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notif = NotificationCompat.Builder(appCtx, CHANNEL_CALL_TIMERS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("$senderName कॉल करने को कह रहे हैं ($appLabel)")
            .setContentText(messageText.take(120))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .addAction(0, "Call Now", callNowPi)
            .addAction(0, "Dismiss", dismissPi)
            .build()

        postNotificationSafe(appCtx, notifId, notif)
    }

    fun triggerSpamBurstAlert(
        context: Context,
        senderName: String,
        appLabel: String,
        latestMessage: String,
    ) {
        val appCtx = context.applicationContext
        ensureNotificationChannels(appCtx)
        playShortAlertChime(appCtx)
        val notifId = 60_000 + (senderName.hashCode() and 0x1FFF)
        val notif = NotificationCompat.Builder(appCtx, CHANNEL_SPAM_ALERTS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("स्पैम/लगातार मैसेज अलर्ट: $senderName ($appLabel)")
            .setContentText("लगातार कई मैसेज आए हैं — ऑटो-रिप्लाई जारी है। आख़िरी: ${latestMessage.take(80)}")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        postNotificationSafe(appCtx, notifId, notif)
    }

    fun showFiredTimerNotification(context: Context, entry: CallBackTimerEntry) {
        val appCtx = context.applicationContext
        ensureNotificationChannels(appCtx)
        playShortAlertChime(appCtx)

        val callNowPi = PendingIntent.getBroadcast(
            appCtx,
            entry.id + 100_000,
            Intent(appCtx, CallBackTimerReceiver::class.java).apply {
                action = ACTION_CALL_NOW
                putExtra(EXTRA_TIMER_ID, entry.id)
                putExtra(EXTRA_PHONE_NUMBER, entry.phoneNumber.orEmpty())
                putExtra(EXTRA_CONTACT_NAME, entry.contactName)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissPi = PendingIntent.getBroadcast(
            appCtx,
            entry.id + 200_000,
            Intent(appCtx, CallBackTimerReceiver::class.java).apply {
                action = ACTION_DISMISS
                putExtra(EXTRA_TIMER_ID, entry.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val subtitle = if (entry.actionMode == CallTimerActionMode.AUTO_DIAL) {
            "कॉल डायलर खोला जा रहा है — ${entry.contactName}"
        } else {
            entry.sourceText.ifBlank { "${entry.contactName} को कॉल करने का समय हो गया है!" }
        }

        val notif = NotificationCompat.Builder(appCtx, CHANNEL_CALL_TIMERS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("कॉल-बैक रिमाइंडर: ${entry.contactName}")
            .setContentText(subtitle)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .addAction(0, "Call Now", callNowPi)
            .addAction(0, "Dismiss", dismissPi)
            .build()

        postNotificationSafe(appCtx, entry.id, notif)
    }

    private fun buildFiredPendingIntent(context: Context, entry: CallBackTimerEntry): PendingIntent {
        val intent = Intent(context, CallBackTimerReceiver::class.java).apply {
            action = ACTION_TIMER_FIRED
            putExtra(EXTRA_TIMER_ID, entry.id)
            putExtra(EXTRA_CONTACT_NAME, entry.contactName)
            putExtra(EXTRA_PHONE_NUMBER, entry.phoneNumber.orEmpty())
            putExtra(EXTRA_ACTION_MODE, entry.actionMode.id)
            putExtra(EXTRA_SOURCE_TEXT, entry.sourceText)
        }
        return PendingIntent.getBroadcast(
            context,
            entry.id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun ensureNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val timerChannel = NotificationChannel(
            CHANNEL_CALL_TIMERS,
            "Call-Back Timers",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "कॉल-बैक टाइमर और कॉल अनुरोध अलर्ट"
            enableVibration(true)
            setSound(soundUri, android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
        }
        val spamChannel = NotificationChannel(
            CHANNEL_SPAM_ALERTS,
            "Spam Burst Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "लगातार कई मैसेज आने पर तुरंत अलर्ट"
            enableVibration(true)
            setSound(soundUri, android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
        }
        nm.createNotificationChannel(timerChannel)
        nm.createNotificationChannel(spamChannel)
    }

    private fun postNotificationSafe(
        context: Context,
        notifId: Int,
        notification: android.app.Notification,
    ) {
        val canPost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (!canPost) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(notifId, notification) }
    }
}
