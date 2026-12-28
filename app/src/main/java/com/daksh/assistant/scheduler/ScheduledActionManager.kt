package com.daksh.assistant.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import com.daksh.assistant.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class ParsedScheduledCommand(
    val type: ScheduledActionType,
    val target: String,
    val displayLabel: String,
    val triggerAtMillis: Long,
    val originalCommand: String,
    val blockedSensitive: Boolean = false,
)

data class ScheduleResult(
    val action: ScheduledAction?,
    val exactUsed: Boolean,
    val needsExactPermission: Boolean,
    val replyHi: String,
)

/**
 * BAL-safe Scheduled Action Manager using AlarmManager (Android 14/15 compliant).
 * Always checks canScheduleExactAlarms() before setExactAndAllowWhileIdle() and falls
 * back gracefully to setAndAllowWhileIdle() if permission is denied.
 * Zero hardcoded website URLs. Enforces UPI/banking/PIN/OTP blocklist.
 */
object ScheduledActionManager {

    const val ACTION_FIRE_SCHEDULED = "com.daksh.assistant.ACTION_FIRE_SCHEDULED"
    const val ACTION_DISMISS_SCHEDULED = "com.daksh.assistant.ACTION_DISMISS_SCHEDULED"
    const val EXTRA_ACTION_ID = "scheduled_action_id"

    private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private const val WHATSAPP_PACKAGE = "com.whatsapp"

    @Volatile
    var isAppForeground: Boolean = false

    private val _exactAlarmNeededFlow = MutableStateFlow(false)
    val exactAlarmNeededFlow: StateFlow<Boolean> = _exactAlarmNeededFlow.asStateFlow()

    fun setExactAlarmNeeded(needed: Boolean) {
        _exactAlarmNeededFlow.value = needed
    }

    private val SENSITIVE_SCHEDULE_REGEX = Regex(
        "(\\bupi\\b|यूपीआई|gpay|phonepe|paytm|bhim|netbanking|bank|बैंक|पैसे\\s*भेज|transfer|पेमेंट|payment|\\botp\\b|ओटीपी|\\bpin\\b|पिन|cvv|password|पासवर्ड)",
        RegexOption.IGNORE_CASE,
    )

    private val RELATIVE_TIME_REGEX = Regex(
        "(\\d+)\\s*(मिनट|मिनटों|minute|minutes|min|घंटे|घंटा|घण्टे|hour|hours|hr|hrs)\\s*(?:बाद|के\\s*बाद|में|later|from\\s*now)\\s*(.+)",
        RegexOption.IGNORE_CASE,
    )

    private val CLOCK_TIME_REGEX = Regex(
        "(?:आज\\s*)?(सुबह|दोपहर|शाम|रात)?\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(?:बजे|baje|am|pm)?\\s*(.+)",
        RegexOption.IGNORE_CASE,
    )

    fun parse(rawInput: String, nowMs: Long = System.currentTimeMillis()): ParsedScheduledCommand? {
        val normalized = normalizeDevanagariDigits(rawInput.trim())
        if (normalized.isEmpty()) return null

        val relativeMatch = RELATIVE_TIME_REGEX.find(normalized)
        val triggerAtMillis: Long
        val body: String

        if (relativeMatch != null) {
            val amount = relativeMatch.groupValues[1].toLongOrNull()?.coerceIn(1L, 1440L) ?: return null
            val unit = relativeMatch.groupValues[2].lowercase()
            val multiplier = if (unit.contains("घं") || unit.contains("घण") || unit.startsWith("h")) {
                3_600_000L
            } else {
                60_000L
            }
            triggerAtMillis = nowMs + (amount * multiplier)
            body = relativeMatch.groupValues[3].trim()
        } else if (normalized.contains("आज") && (normalized.contains("बजे") || normalized.contains("baje", ignoreCase = true))) {
            val clockMatch = CLOCK_TIME_REGEX.find(normalized) ?: return null
            val dayPart = clockMatch.groupValues[1].trim()
            var hour = clockMatch.groupValues[2].toIntOrNull() ?: return null
            val minute = clockMatch.groupValues[3].toIntOrNull()?.coerceIn(0, 59) ?: 0
            body = clockMatch.groupValues[4].trim()

            val lowerNorm = normalized.lowercase()
            when {
                (dayPart == "शाम" || dayPart == "रात" || lowerNorm.contains("pm")) && hour in 1..11 -> hour += 12
                dayPart == "दोपहर" && hour in 1..6 -> hour += 12
                dayPart == "रात" && hour == 12 -> hour = 0
                lowerNorm.contains("am") && hour == 12 -> hour = 0
            }
            if (hour !in 0..23) return null

            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis <= nowMs + 15_000L) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            triggerAtMillis = cal.timeInMillis
        } else {
            return null
        }

        val cleanedBody = body.trim().trimEnd('.', '।', '!', '?')
        if (cleanedBody.isEmpty()) return null

        if (SENSITIVE_SCHEDULE_REGEX.containsMatchIn(cleanedBody)) {
            return ParsedScheduledCommand(
                type = ScheduledActionType.REMINDER,
                target = "",
                displayLabel = cleanedBody,
                triggerAtMillis = triggerAtMillis,
                originalCommand = rawInput.trim(),
                blockedSensitive = true,
            )
        }

        val lower = cleanedBody.lowercase()
        return when {
            (lower.contains("youtube") || lower.contains("यूट्यूब")) -> {
                val mediaQuery = cleanedBody
                    .replace(Regex("(?i)(youtube|यूट्यूब)\\s*(par|pe|पर)?"), " ")
                    .replace(Regex("(चला\\s*देना|चलाना|प्ले\\s*करना|प्ले\\s*करो|बजा\\s*देना|चलाओ|play)"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { "Music" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.YOUTUBE_PLAY,
                    target = mediaQuery,
                    displayLabel = "YouTube: $mediaQuery",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = rawInput.trim(),
                )
            }
            (lower.contains("whatsapp") || lower.contains("व्हाट्सएप") || lower.contains("वॉट्सएप")) &&
                (lower.contains("वीडियो") || lower.contains("video")) -> {
                val contact = cleanedBody
                    .replace(Regex("(?i)(whatsapp|व्हाट्सएप|वॉट्सएप|video|वीडियो|call|कॉल|को|करना|कर\\s*देना|लगाना)"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { "संपर्क" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.WHATSAPP_VIDEO_CALL,
                    target = contact,
                    displayLabel = "WhatsApp वीडियो कॉल: $contact",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = rawInput.trim(),
                )
            }
            (lower.contains("मैसेज") || lower.contains("मेसेज") || lower.contains("message")) &&
                (lower.contains("याद") || lower.contains("remind")) -> {
                val contact = cleanedBody
                    .replace(Regex("(?i)(को|मैसेज|मेसेज|message|याद|दिलाना|दिला\\s*देना|remind|करने\\s*की|करना)"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { "मैसेज" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.WHATSAPP_MESSAGE_REMINDER,
                    target = contact,
                    displayLabel = "मैसेज याद दिलाना: $contact",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = rawInput.trim(),
                )
            }
            (lower.contains("कॉल") || lower.contains("call")) -> {
                val contact = cleanedBody
                    .replace(Regex("(?i)(को|कॉल|call|करना|कर\\s*देना|लगाना|लगा\\s*देना)"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { "संपर्क" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.CALL_CONTACT,
                    target = contact,
                    displayLabel = "कॉल: $contact",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = rawInput.trim(),
                )
            }
            else -> {
                val reminderText = cleanedBody
                    .replace(Regex("(याद\\s*दिलाना|याद\\s*दिला\\s*देना|रिमाइंडर\\s*लगाना|रिमाइंडर)"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { cleanedBody }
                ParsedScheduledCommand(
                    type = ScheduledActionType.REMINDER,
                    target = reminderText,
                    displayLabel = reminderText,
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = rawInput.trim(),
                )
            }
        }
    }

    fun canScheduleExact(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun schedule(
        context: Context,
        parsed: ParsedScheduledCommand,
        userTitle: String,
    ): ScheduleResult {
        val safeTitle = userTitle.trim().ifBlank { "दोस्त" }
        if (parsed.blockedSensitive) {
            return ScheduleResult(
                action = null,
                exactUsed = false,
                needsExactPermission = false,
                replyHi = "$safeTitle, सुरक्षा कारणों से UPI, बैंकिंग, PIN या OTP से जुड़ा कोई काम शेड्यूल नहीं कर सकता।",
            )
        }

        val action = ScheduledActionStore.insert(
            context = context,
            type = parsed.type,
            target = parsed.target,
            displayLabel = parsed.displayLabel,
            triggerAtMillis = parsed.triggerAtMillis,
            originalCommand = parsed.originalCommand,
        )
        val exactUsed = registerAlarm(context, action)
        val needsPerm = !exactUsed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        setExactAlarmNeeded(needsPerm)

        val timeText = formatTimeHi(action.triggerAtMillis)
        val reply = if (needsPerm) {
            "ठीक है $safeTitle, ${action.displayLabel} $timeText बजे के लिए शेड्यूल कर दिया है। बिल्कुल सटीक समय के लिए एक बार Exact Alarm अनुमति दें।"
        } else {
            "ठीक है $safeTitle, ${action.displayLabel} $timeText बजे के लिए शेड्यूल कर दिया है।"
        }
        return ScheduleResult(action, exactUsed, needsPerm, reply)
    }

    fun registerAlarm(context: Context, action: ScheduledAction): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        val pi = buildFirePendingIntent(context, action.id)
        val triggerAt = action.triggerAtMillis.coerceAtLeast(System.currentTimeMillis() + 5_000L)

        if (canScheduleExact(context)) {
            return try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                true
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                false
            }
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        return false
    }

    fun cancel(context: Context, actionId: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        am?.cancel(buildFirePendingIntent(context, actionId))
        ScheduledActionStore.markStatus(context, actionId, ScheduledActionStore.STATUS_CANCELLED)
    }

    fun rescheduleAllPending(context: Context) {
        val now = System.currentTimeMillis()
        val pending = ScheduledActionStore.getPendingActions(context)
        for (action in pending) {
            if (action.triggerAtMillis <= now) {
                // Already passed while device was off — notify immediately via receiver
                val immediate = Intent(context, ScheduledActionReceiver::class.java).apply {
                    this.action = ACTION_FIRE_SCHEDULED
                    putExtra(EXTRA_ACTION_ID, action.id)
                }
                context.sendBroadcast(immediate)
            } else {
                registerAlarm(context, action)
            }
        }
    }

    fun buildTargetIntent(context: Context, action: ScheduledAction): Intent {
        val pm = context.packageManager
        return when (action.type) {
            ScheduledActionType.YOUTUBE_PLAY -> {
                val ytSearch = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage(YOUTUBE_PACKAGE)
                    putExtra("query", action.target)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (ytSearch.resolveActivity(pm) != null) {
                    ytSearch
                } else {
                    val mediaPlay = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                        putExtra(SearchManager.QUERY, action.target)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (mediaPlay.resolveActivity(pm) != null) mediaPlay else defaultAppIntent(context)
                }
            }
            ScheduledActionType.CALL_CONTACT -> {
                Intent(Intent.ACTION_DIAL).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            ScheduledActionType.WHATSAPP_VIDEO_CALL,
            ScheduledActionType.WHATSAPP_MESSAGE_REMINDER,
            -> {
                pm.getLaunchIntentForPackage(WHATSAPP_PACKAGE)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                } ?: defaultAppIntent(context)
            }
            ScheduledActionType.REMINDER -> defaultAppIntent(context)
        }
    }

    private fun defaultAppIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    private fun buildFirePendingIntent(context: Context, actionId: Long): PendingIntent {
        val intent = Intent(context, ScheduledActionReceiver::class.java).apply {
            action = ACTION_FIRE_SCHEDULED
            putExtra(EXTRA_ACTION_ID, actionId)
        }
        return PendingIntent.getBroadcast(
            context,
            actionId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun formatTimeHi(millis: Long): String {
        return SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(millis))
    }

    private fun normalizeDevanagariDigits(input: String): String {
        val dev = "०१२३४५६७८९"
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val idx = dev.indexOf(ch)
            sb.append(if (idx >= 0) ('0' + idx) else ch)
        }
        return sb.toString()
    }
}
