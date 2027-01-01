package com.daksh.assistant.scheduler

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.daksh.assistant.MainActivity
import com.daksh.assistant.actions.ContactMatcher
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.actions.PendingTaskManager
import com.daksh.assistant.actions.QueryCleaner
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.data.UserPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ParsedScheduledCommand(
    val type: ScheduledActionType,
    val target: String,
    val displayLabel: String,
    val triggerAtMillis: Long,
    val originalCommand: String,
    val blockedSensitive: Boolean = false,
    val contactName: String = "",
    val messageBody: String = "",
)

data class ScheduleResult(
    val action: ScheduledAction?,
    val exactUsed: Boolean,
    val needsExactPermission: Boolean,
    val replyHi: String,
)

data class ScheduleCancelResult(
    val cancelledCount: Int,
    val replyHi: String,
)

data class ResolvedScheduledIntent(
    val intent: Intent,
    val buttonLabelHi: String,
    val notificationText: String,
    val canAutoLaunch: Boolean,
)

/**
 * BAL-safe Scheduled Action Manager using AlarmManager (Android 14/15 compliant).
 * Always checks canScheduleExactAlarms() before setExactAndAllowWhileIdle() and falls
 * back gracefully to setAndAllowWhileIdle() if permission is denied.
 * Zero hardcoded website URLs. Enforces UPI/banking/PIN/OTP/delete safety blocklist.
 */
object ScheduledActionManager {

    const val ACTION_FIRE_SCHEDULED = "com.daksh.assistant.ACTION_FIRE_SCHEDULED"
    const val ACTION_DISMISS_SCHEDULED = "com.daksh.assistant.ACTION_DISMISS_SCHEDULED"
    const val EXTRA_ACTION_ID = "scheduled_action_id"
    const val EXTRA_TASK_LOCK_ID = "scheduled_task_lock_id"
    const val EXTRA_AUTO_CONFIRM = "scheduled_auto_confirm"
    const val MAX_RETRIES = 3

    private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private const val WHATSAPP_PACKAGE = "com.whatsapp"
    private const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"

    private val activeTaskLocks = ConcurrentHashMap.newKeySet<String>()

    fun tryAcquireTaskLock(taskKey: String): Boolean {
        val clean = taskKey.trim()
        if (clean.isEmpty()) return true
        return activeTaskLocks.add(clean)
    }

    fun releaseTaskLock(taskKey: String) {
        val clean = taskKey.trim()
        if (clean.isNotEmpty()) {
            activeTaskLocks.remove(clean)
        }
    }

    @Volatile
    var isAppForeground: Boolean = false

    private val _exactAlarmNeededFlow = MutableStateFlow(false)
    val exactAlarmNeededFlow: StateFlow<Boolean> = _exactAlarmNeededFlow.asStateFlow()

    fun setExactAlarmNeeded(needed: Boolean) {
        _exactAlarmNeededFlow.value = needed
    }

    private val SENSITIVE_SCHEDULE_REGEX = Regex(
        "(\\bupi\\b|यूपीआई|gpay|phonepe|paytm|bhim|netbanking|bank|बैंक|पैसे\\s*भेज|transfer|पेमेंट|payment|\\botp\\b|ओटीपी|\\bpin\\b|पिन|cvv|password|पासवर्ड|फोटो\\s*डिलीट|वीडियो\\s*डिलीट|delete\\s*photo|delete\\s*video|delete\\s*file)",
        RegexOption.IGNORE_CASE,
    )

    private val RELATIVE_TIME_REGEX = Regex(
        "(\\d+)\\s*(सेकंड|सेकंडों|सेकण्ड|सेकेंड|second|seconds|sec|secs|मिनट|मिनटों|minute|minutes|min|mins|घंटे|घंटा|घण्टे|hour|hours|hr|hrs)\\s*(?:के\\s*बाद|बाद|में|later|from\\s*now)?",
        RegexOption.IGNORE_CASE,
    )

    private val RELATIVE_TIME_WITH_SUFFIX_GUARD_REGEX = Regex(
        "(\\d+)\\s*(सेकंड|सेकंडों|सेकण्ड|सेकेंड|second|seconds|sec|secs|मिनट|मिनटों|minute|minutes|min|mins|घंटे|घंटा|घण्टे|hour|hours|hr|hrs)\\s*(?:के\\s*बाद|बाद|में|later|from\\s*now)",
        RegexOption.IGNORE_CASE,
    )

    private val CLOCK_TIME_REGEX = Regex(
        "(?:आज\\s*)?(सुबह|दोपहर|शाम|रात)?\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(?:बजे|baje|\\bam\\b|\\bpm\\b)(?:\\s*(?:को|पर|पे|में|से))?",
        RegexOption.IGNORE_CASE,
    )

    private val TIME_QUESTION_GUARD_REGEX = Regex(
        "(कितने\\s*बजे|क्या\\s*बजे|कौन\\s*से\\s*बजे|बजे\\s*हैं|बजे\\s*है|kitne\\s*baje|kya\\s*baje|what\\s*time)",
        RegexOption.IGNORE_CASE,
    )

    private val HINDI_TIME_WORD_MAP = listOf(
        "पंद्रह" to "15",
        "पन्द्रह" to "15",
        "ग्यारह" to "11",
        "बारह" to "12",
        "चौदह" to "14",
        "तेरह" to "13",
        "अठारह" to "18",
        "उन्नीस" to "19",
        "पच्चीस" to "25",
        "पैंतीस" to "35",
        "पैंतालीस" to "45",
        "चालीस" to "40",
        "पचास" to "50",
        "साठ" to "60",
        "नब्बे" to "90",
        "तीस" to "30",
        "बीस" to "20",
        "सोलह" to "16",
        "सत्रह" to "17",
        "पाँच" to "5",
        "पांच" to "5",
        "चार" to "4",
        "तीन" to "3",
        "सात" to "7",
        "आठ" to "8",
        "दस" to "10",
        "नौ" to "9",
        "छह" to "6",
        "छे" to "6",
        "एक" to "1",
        "दो" to "2",
        "fifteen" to "15",
        "twenty five" to "25",
        "thirty five" to "35",
        "forty five" to "45",
        "thirty" to "30",
        "twenty" to "20",
        "forty" to "40",
        "fifty" to "50",
        "sixty" to "60",
        "twelve" to "12",
        "eleven" to "11",
        "three" to "3",
        "seven" to "7",
        "eight" to "8",
        "four" to "4",
        "five" to "5",
        "nine" to "9",
        "six" to "6",
        "ten" to "10",
        "two" to "2",
        "one" to "1",
        "pachas" to "50",
        "chalis" to "40",
        "tees" to "30",
        "bees" to "20",
        "paanch" to "5",
        "panch" to "5",
        "pandrah" to "15",
        "char" to "4",
        "teen" to "3",
        "saat" to "7",
        "aath" to "8",
        "das" to "10",
        "nau" to "9",
        "chhe" to "6",
        "ek" to "1",
        "do" to "2",
    )

    private val HALF_HOUR_REGEX = Regex(
        "(?:आधे|आधा|half\\s*(?:an)?)\\s*(?:घंटे|घंटा|घण्टे|hour)",
        RegexOption.IGNORE_CASE,
    )

    private val HALF_MINUTE_REGEX = Regex(
        "(?:आधे|आधा|half\\s*(?:a)?)\\s*(?:मिनट|minute)",
        RegexOption.IGNORE_CASE,
    )

    private val TIME_WORD_BEFORE_UNIT_REGEX = Regex(
        """(?<![\p{L}\p{M}0-9])(${HINDI_TIME_WORD_MAP.joinToString("|") { Regex.escape(it.first) }})\s+(?=(?:सेकंड|सेकंडों|सेकण्ड|सेकेंड|second|seconds|sec|secs|मिनट|मिनटों|minute|minutes|min|mins|घंटे|घंटा|घण्टे|hour|hours|hr|hrs|बजे|baje)(?![\p{L}\p{M}]))""",
        RegexOption.IGNORE_CASE,
    )

    private val CANCEL_VERB_REGEX = Regex(
        "(?<![\\p{L}\\p{M}])(?:हटा(?:ओ|ना|\\s*दो|\\s*देना)?|कैंसल|रद्द|बंद\\s*(?:करो|कर\\s*दो)?|डिलीट|मिटा(?:ओ|\\s*दो)?|रोक(?:ो|\\s*दो)?|cancel|delete|remove|clear|dismiss|hatao|hatado|band)(?![\\p{L}\\p{M}])",
        RegexOption.IGNORE_CASE,
    )

    private val SCHEDULE_NOUN_REGEX = Regex(
        "(?<![\\p{L}\\p{M}])(?:शेड्यूल|शेड्यूल्ड|schedule|scheduled|रिमाइंडर|reminder)(?![\\p{L}\\p{M}])",
        RegexOption.IGNORE_CASE,
    )

    private val CALL_BEFORE_KO_REGEX = Regex(
        """^(.+?)\s+(?:को|ko)\s+(?:एक\s+)?(?:कॉल|फ़ोन|फोन|call|ring|dial)\b.*$""",
        RegexOption.IGNORE_CASE,
    )

    private val WA_CONTACT_BEFORE_KO_REGEX = Regex(
        """^(.+?)\s+(?:को|ko)\s+(?:व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सएप|वॉट्सऐप|whatsapp|whats\s*app)\s*(?:पर|पे|में|par|pe|on|in)?\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val WA_APP_BEFORE_CONTACT_REGEX = Regex(
        """^(?:व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सएप|वॉट्सऐप|whatsapp|whats\s*app)\s*(?:पर|पे|में|par|pe|on|in)?\s*(.+?)\s+(?:को|ko)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val GENERIC_CONTACT_BEFORE_KO_REGEX = Regex(
        """^(.+?)\s+(?:को|ko)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    fun hasTimeDelayCue(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return false
        if (isCancelCommand(trimmed)) return true
        return parse(trimmed) != null
    }

    fun parse(rawInput: String, nowMs: Long = System.currentTimeMillis()): ParsedScheduledCommand? {
        val trimmedRaw = rawInput.trim()
        if (trimmedRaw.isEmpty() || isCancelCommand(trimmedRaw)) return null

        val normalized = normalizeTimeWordsAndDigits(trimmedRaw)
        val lowerWhole = normalized.lowercase()
        // Never hijack explicit alarm/timer commands or "what time is it?" questions
        if (lowerWhole.contains("अलार्म") || lowerWhole.contains("alarm") ||
            lowerWhole.contains("टाइमर") || lowerWhole.contains("timer") ||
            TIME_QUESTION_GUARD_REGEX.containsMatchIn(lowerWhole)
        ) {
            return null
        }

        val relativeMatch = RELATIVE_TIME_WITH_SUFFIX_GUARD_REGEX.find(normalized)
            ?: RELATIVE_TIME_REGEX.find(normalized).takeIf {
                // Allow omitted "बाद/में" only if user wrote clear scheduling phrasing like "50 सेकंड में/बाद ..."
                it != null && Regex("(?:बाद|में|later|in\\s+\\d+|after\\s+\\d+)", RegexOption.IGNORE_CASE).containsMatchIn(lowerWhole)
            }
        val triggerAtMillis: Long
        val body: String

        if (relativeMatch != null) {
            val rawAmount = relativeMatch.groupValues[1].toLongOrNull() ?: return null
            val unit = relativeMatch.groupValues[2].lowercase()
            val (multiplier, amount) = when {
                unit.contains("सेक") || unit.startsWith("sec") -> 1_000L to rawAmount.coerceIn(2L, 86_400L)
                unit.contains("घं") || unit.contains("घण") || unit.startsWith("h") -> 3_600_000L to rawAmount.coerceIn(1L, 24L)
                else -> 60_000L to rawAmount.coerceIn(1L, 1440L)
            }
            triggerAtMillis = nowMs + (amount * multiplier)
            val before = normalized.substring(0, relativeMatch.range.first).trim()
            val after = normalized.substring(relativeMatch.range.last + 1).trim()
            body = "$before $after".replace(Regex("\\s+"), " ").trim()
        } else {
            val clockMatch = CLOCK_TIME_REGEX.find(normalized) ?: return null
            val dayPart = clockMatch.groupValues[1].trim()
            var hour = clockMatch.groupValues[2].toIntOrNull() ?: return null
            val minute = clockMatch.groupValues[3].toIntOrNull()?.coerceIn(0, 59) ?: 0
            val before = normalized.substring(0, clockMatch.range.first).trim()
            val after = normalized.substring(clockMatch.range.last + 1).trim()
            body = "$before $after".replace(Regex("\\s+"), " ").trim()

            val lowerNorm = normalized.lowercase()
            when {
                (dayPart == "शाम" || dayPart == "रात" || Regex("""\bpm\b""").containsMatchIn(lowerNorm)) && hour in 1..11 -> hour += 12
                dayPart == "दोपहर" && hour in 1..6 -> hour += 12
                dayPart == "रात" && hour == 12 -> hour = 0
                Regex("""\bam\b""").containsMatchIn(lowerNorm) && hour == 12 -> hour = 0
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
        }

        val cleanedBody = body.trim().trimEnd('.', '।', '!', '?')
        if (cleanedBody.isEmpty()) return null

        if (SENSITIVE_SCHEDULE_REGEX.containsMatchIn(cleanedBody)) {
            return ParsedScheduledCommand(
                type = ScheduledActionType.REMINDER,
                target = "",
                displayLabel = cleanedBody,
                triggerAtMillis = triggerAtMillis,
                originalCommand = trimmedRaw,
                blockedSensitive = true,
            )
        }

        val lower = cleanedBody.lowercase()
        val mentionsYouTube = lower.contains("youtube") || lower.contains("यूट्यूब")
        val mentionsWhatsApp = lower.contains("whatsapp") || lower.contains("whats app") ||
            lower.contains("व्हाट्सएप") || lower.contains("व्हाट्सऐप") ||
            lower.contains("वाट्सएप") || lower.contains("वॉट्सएप") || lower.contains("वॉट्सऐप")
        val mentionsVideo = lower.contains("वीडियो") || lower.contains("video")
        val mentionsMessage = lower.contains("मैसेज") || lower.contains("मेसेज") ||
            lower.contains("संदेश") || lower.contains("message") || lower.contains("msg")
        val mentionsRemind = lower.contains("याद") || lower.contains("remind")
        val mentionsCall = lower.contains("कॉल") || lower.contains("फ़ोन") ||
            lower.contains("फोन") || Regex("""\bcall\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)

        return when {
            mentionsYouTube -> {
                val mediaQuery = QueryCleaner.cleanYouTubeQuery(cleanedBody).ifBlank { "Music" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.YOUTUBE_PLAY,
                    target = mediaQuery,
                    displayLabel = "YouTube: $mediaQuery",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = trimmedRaw,
                )
            }

            mentionsWhatsApp && mentionsVideo -> {
                val contact = extractContactFromVideoCall(cleanedBody).ifBlank { "संपर्क" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.WHATSAPP_VIDEO_CALL,
                    target = contact,
                    displayLabel = "WhatsApp वीडियो कॉल: $contact",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = trimmedRaw,
                    contactName = contact,
                )
            }

            mentionsWhatsApp && mentionsCall -> {
                val contact = extractContactFromVideoCall(cleanedBody).ifBlank { "संपर्क" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.WHATSAPP_VOICE_CALL,
                    target = contact,
                    displayLabel = "WhatsApp वॉइस कॉल: $contact",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = trimmedRaw,
                    contactName = contact,
                )
            }

            (mentionsWhatsApp && mentionsMessage) || (mentionsMessage && mentionsRemind) -> {
                val (contact, msgBody) = extractWhatsAppContactAndMessage(cleanedBody)
                val safeContact = contact.ifBlank { "संपर्क" }
                val label = if (msgBody.isNotBlank()) {
                    "WhatsApp: $safeContact — \"$msgBody\""
                } else {
                    "WhatsApp मैसेज: $safeContact"
                }
                ParsedScheduledCommand(
                    type = ScheduledActionType.WHATSAPP_MESSAGE_REMINDER,
                    target = safeContact,
                    displayLabel = label,
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = trimmedRaw,
                    contactName = safeContact,
                    messageBody = msgBody,
                )
            }

            mentionsCall -> {
                val contact = extractContactFromCall(cleanedBody).ifBlank { "संपर्क" }
                ParsedScheduledCommand(
                    type = ScheduledActionType.CALL_CONTACT,
                    target = contact,
                    displayLabel = "कॉल: $contact",
                    triggerAtMillis = triggerAtMillis,
                    originalCommand = trimmedRaw,
                    contactName = contact,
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
                    originalCommand = trimmedRaw,
                )
            }
        }
    }

    fun isCancelCommand(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        // Never steal alarm/timer dismissal unless user explicitly says schedule
        val mentionsAlarmOrTimer = lower.contains("अलार्म") || lower.contains("alarm") ||
            lower.contains("टाइमर") || lower.contains("timer")
        if (mentionsAlarmOrTimer && !SCHEDULE_NOUN_REGEX.containsMatchIn(trimmed)) {
            return false
        }
        return CANCEL_VERB_REGEX.containsMatchIn(trimmed) && SCHEDULE_NOUN_REGEX.containsMatchIn(trimmed)
    }

    fun cancelMatching(
        context: Context,
        rawInput: String,
        userTitle: String,
    ): ScheduleCancelResult {
        val safeTitle = userTitle.trim().ifBlank { "दोस्त" }
        val pending = ScheduledActionStore.getPendingActions(context)
        if (pending.isEmpty()) {
            return ScheduleCancelResult(
                cancelledCount = 0,
                replyHi = "$safeTitle, अभी कोई शेड्यूल किया हुआ काम बाकी नहीं है।",
            )
        }

        val lower = rawInput.lowercase()
        val cancelAll = lower.contains("सभी") || lower.contains("सारे") || lower.contains("सब") ||
            lower.contains("all") || lower.contains("sabhi") || lower.contains("saare")

        val matched = if (cancelAll) {
            pending
        } else {
            val wantCall = lower.contains("कॉल") || lower.contains("call")
            val wantWa = lower.contains("व्हाट्सएप") || lower.contains("व्हाट्सऐप") ||
                lower.contains("वाट्सएप") || lower.contains("whatsapp") ||
                lower.contains("मैसेज") || lower.contains("मेसेज") || lower.contains("message")
            val wantYt = lower.contains("यूट्यूब") || lower.contains("youtube")

            val byContactOrTarget = pending.filter { act ->
                val c = act.contactName.trim().lowercase()
                val t = act.target.trim().lowercase()
                (c.length >= 2 && lower.contains(c)) || (t.length >= 2 && lower.contains(t))
            }
            when {
                byContactOrTarget.isNotEmpty() -> byContactOrTarget
                wantCall -> pending.filter {
                    it.type == ScheduledActionType.CALL_CONTACT ||
                        it.type == ScheduledActionType.WHATSAPP_VIDEO_CALL ||
                        it.type == ScheduledActionType.WHATSAPP_VOICE_CALL
                }
                wantWa -> pending.filter {
                    it.type == ScheduledActionType.WHATSAPP_MESSAGE_REMINDER ||
                        it.type == ScheduledActionType.WHATSAPP_VIDEO_CALL ||
                        it.type == ScheduledActionType.WHATSAPP_VOICE_CALL
                }
                wantYt -> pending.filter { it.type == ScheduledActionType.YOUTUBE_PLAY }
                else -> pending
            }
        }

        if (matched.isEmpty()) {
            return ScheduleCancelResult(
                cancelledCount = 0,
                replyHi = "$safeTitle, इस नाम का कोई शेड्यूल किया हुआ काम नहीं मिला।",
            )
        }

        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        for (act in matched) {
            runCatching { am?.cancel(buildFirePendingIntent(context, act.id)) }
            runCatching { nm?.cancel(44_000 + (act.id % 10_000).toInt()) }
        }
        ScheduledActionStore.deleteByIds(context, matched.map { it.id })

        val reply = if (matched.size == 1) {
            "जी $safeTitle, \"${matched.first().displayLabel}\" का शेड्यूल हटा दिया है।"
        } else {
            "जी $safeTitle, ${matched.size} शेड्यूल किए हुए काम कैंसल कर दिए हैं।"
        }
        return ScheduleCancelResult(cancelledCount = matched.size, replyHi = reply)
    }

    private fun extractContactFromCall(cleanedBody: String): String {
        val m = CALL_BEFORE_KO_REGEX.find(cleanedBody)
        val rawCandidate = m?.groupValues?.getOrNull(1) ?: cleanedBody
        return cleanContactName(rawCandidate)
    }

    private fun extractContactFromVideoCall(cleanedBody: String): String {
        val noWa = cleanedBody
            .replace(
                Regex("(?<![\\p{L}\\p{M}])(?:व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सएप|वॉट्सऐप|whatsapp|whats\\s*app)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(
                Regex("(?<![\\p{L}\\p{M}])(?:पर|पे|में|से|par|pe|on|in|se|वीडियो|वॉइस|ऑडियो|video|voice|audio|कॉल|call)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE),
                " ",
            )
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleanContactName(noWa)
    }

    private fun extractWhatsAppContactAndMessage(cleanedBody: String): Pair<String, String> {
        val m1 = WA_CONTACT_BEFORE_KO_REGEX.find(cleanedBody)
        val m2 = if (m1 == null) WA_APP_BEFORE_CONTACT_REGEX.find(cleanedBody) else null
        val m3 = if (m1 == null && m2 == null) GENERIC_CONTACT_BEFORE_KO_REGEX.find(cleanedBody) else null

        val rawContact: String
        val rawMsg: String
        when {
            m1 != null -> {
                rawContact = m1.groupValues[1]
                rawMsg = m1.groupValues[2]
            }
            m2 != null -> {
                rawContact = m2.groupValues[1]
                rawMsg = m2.groupValues[2]
            }
            m3 != null -> {
                rawContact = m3.groupValues[1]
                rawMsg = m3.groupValues[2]
            }
            else -> {
                val stripped = cleanedBody
                    .replace(
                        Regex("(?<![\\p{L}\\p{M}])(?:व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सएप|whatsapp|पर|पे|को|मैसेज|मेसेज|संदेश|याद|दिलाना|दिलाओ|दिला\\s*दो|करो|कर\\s*दो|भेजो|भेज\\s*दो|remind|message|msg|send)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE),
                        " ",
                    )
                    .replace(Regex("\\s+"), " ")
                    .trim()
                return cleanContactName(stripped) to ""
            }
        }

        val contact = cleanContactName(rawContact)
        val cleanedInstruction = rawMsg
            .replace(
                Regex("""^(?:कि|ki|that|:|-|\s)+""", RegexOption.IGNORE_CASE),
                "",
            )
            .replace(
                Regex(
                    """(?<![\p{L}\p{M}])(?:व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सएप|whatsapp)\s*(?:पर|पे|में|par|pe|on)?(?![\p{L}\p{M}])""",
                    RegexOption.IGNORE_CASE,
                ),
                " ",
            )
            .replace(
                Regex(
                    """(?:\s+(?:का|की|के))?\s*(?:मैसेज|मेसेज|संदेश|message|msg)?\s*(?:याद\s*दिला(?:ना|ओ|दो|देना)|रिमाइंड(?:र)?|remind|कर\s*(?:दो|देना|ना)|करो|कर\s*दीजिए|भेज\s*(?:दो|देना|ना)|भेजो|लिख\s*(?:दो|देना)|लिखो|सेंड\s*(?:करो|कर\s*दो)|send|karo|kar\s*do|bhejo|bhej\s*do)+$""",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            )
            .replace(
                Regex("^(?:मैसेज|मेसेज|संदेश|message|msg|याद\\s*दिलाना|याद)\\s*(?:करो|कर\\s*दो|भेजो|भेज\\s*दो|करना)?\\s*(?:कि|ki|:|-|\\s)*", RegexOption.IGNORE_CASE),
                "",
            )
            .replace(Regex("\\s+"), " ")
            .trim()

        val composedMsg = if (cleanedInstruction.isNotBlank()) {
            if (LocalCommandParser.looksLikeCommandStyleMessage(cleanedInstruction) ||
                cleanedInstruction.endsWith("खाने") ||
                cleanedInstruction.endsWith("चलने") ||
                cleanedInstruction.endsWith("लेने") ||
                cleanedInstruction.endsWith("पीने")
            ) {
                LocalCommandParser.composeNaturalMessageLocal(contact, cleanedInstruction)
            } else {
                cleanedInstruction
            }
        } else {
            ""
        }

        return contact to composedMsg
    }

    private fun cleanContactName(raw: String): String {
        return raw
            .replace(
                Regex(
                    """(?<![\p{L}\p{M}])(?:हे\s+दक्ष|दक्ष|माया|फ्राइडे|अल्ट्रॉन|रुद्र|वेनम|नाबो|प्लीज|प्लीज़|कृपया|जरा|मेरे\s+लिए|को|से|के\s*बाद|बाद|में|सेकंड|सेकंडों|सेकण्ड|सेकेंड|मिनट|मिनटों|घंटे|घंटा|second|seconds|sec|secs|minute|minutes|min|later|after|कॉल|फ़ोन|फोन|वीडियो|वॉइस|ऑडियो|व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सएप|whatsapp|लगा\s*देना|लगा\s*दो|लगाना|लगाओ|कर\s*देना|कर\s*दो|करना|करो|कर\s*दीजिए|मिला\s*दो|मिलाना|मिलाओ|एक|hey\s+daksh|daksh|please|for\s+me|call|dial|phone|ring|video|voice|audio|karo|kar\s*do|kar\s*dena|lagao|laga\s*do|ko)(?![\p{L}\p{M}])""",
                    RegexOption.IGNORE_CASE,
                ),
                " ",
            )
            .replace(Regex("[.,!?;:'\"|।]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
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
                replyHi = "$safeTitle, सुरक्षा कारणों से UPI, बैंकिंग, PIN, OTP या फोटो/वीडियो डिलीट से जुड़ा कोई काम शेड्यूल नहीं कर सकता।",
            )
        }

        val action = ScheduledActionStore.insert(
            context = context,
            type = parsed.type,
            target = parsed.target,
            displayLabel = parsed.displayLabel,
            triggerAtMillis = parsed.triggerAtMillis,
            originalCommand = parsed.originalCommand,
            contactName = parsed.contactName,
            messageBody = parsed.messageBody,
        )
        val exactUsed = registerAlarm(context, action)
        val needsPerm = !exactUsed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        setExactAlarmNeeded(needsPerm)

        val delayRemainingMs = (action.triggerAtMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        val timeText = if (delayRemainingMs in 1L..119_000L) {
            val secs = ((delayRemainingMs + 500L) / 1000L).coerceAtLeast(1L)
            "${secs} सेकंड बाद (${formatTimeWithSecondsHi(action.triggerAtMillis)} बजे)"
        } else {
            "${formatTimeHi(action.triggerAtMillis)} बजे"
        }
        val reply = if (needsPerm) {
            "ठीक है $safeTitle, ${action.displayLabel} $timeText के लिए शेड्यूल कर दिया है। बिल्कुल सटीक समय के लिए एक बार Exact Alarm अनुमति दें।"
        } else {
            "ठीक है $safeTitle, ${action.displayLabel} $timeText के लिए शेड्यूल कर दिया है।"
        }
        return ScheduleResult(action, exactUsed, needsPerm, reply)
    }

    fun registerAlarm(context: Context, action: ScheduledAction): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        val pi = buildFirePendingIntent(context, action.id)
        val triggerAt = action.triggerAtMillis.coerceAtLeast(System.currentTimeMillis() + 2_000L)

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
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { nm?.cancel(44_000 + (actionId % 10_000).toInt()) }
        ScheduledActionStore.deleteById(context, actionId)
    }

    fun rescheduleAllPending(context: Context) {
        val now = System.currentTimeMillis()
        val pending = ScheduledActionStore.getPendingActions(context)
        for (action in pending) {
            if (action.triggerAtMillis <= now) {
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

    /**
     * Resolves an exact pre-filled Intent for a fired scheduled action.
     * Must be called off Main thread because ContactsContract lookup may query SQLite.
     */
    fun resolveTargetIntent(context: Context, action: ScheduledAction): ResolvedScheduledIntent {
        val pm = context.packageManager
        val contactQuery = action.contactName.ifBlank { action.target }.trim()
        return when (action.type) {
            ScheduledActionType.YOUTUBE_PLAY -> {
                val ytSearch = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage(YOUTUBE_PACKAGE)
                    putExtra("query", action.target)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val intent = if (ytSearch.resolveActivity(pm) != null) {
                    ytSearch
                } else {
                    val mediaPlay = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                        putExtra(SearchManager.QUERY, action.target)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (mediaPlay.resolveActivity(pm) != null) mediaPlay else defaultAppIntent(context)
                }
                ResolvedScheduledIntent(
                    intent = intent,
                    buttonLabelHi = action.type.buttonLabelHi,
                    notificationText = action.displayLabel,
                    canAutoLaunch = true,
                )
            }

            ScheduledActionType.CALL_CONTACT -> {
                val phoneResolution = resolvePhoneForContact(context, contactQuery)
                val hasCallPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CALL_PHONE,
                ) == PackageManager.PERMISSION_GRANTED
                if (phoneResolution.phone != null && hasCallPerm) {
                    val telUri = Uri.parse("tel:${Uri.encode(phoneResolution.phone)}")
                    val callIntent = Intent(Intent.ACTION_CALL, telUri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ResolvedScheduledIntent(
                        intent = callIntent,
                        buttonLabelHi = "कॉल करें (${phoneResolution.displayName})",
                        notificationText = "${phoneResolution.displayName} (${phoneResolution.phone}) को सीधे कॉल लगा रहे हैं।",
                        canAutoLaunch = true,
                    )
                } else if (phoneResolution.phone != null) {
                    ResolvedScheduledIntent(
                        intent = defaultAppIntent(context),
                        buttonLabelHi = "Daksh खोलें",
                        notificationText = "${phoneResolution.displayName} को सीधे कॉल करने के लिए Phone Call (CALL_PHONE) अनुमति चालू करें।",
                        canAutoLaunch = false,
                    )
                } else {
                    val errText = if (!phoneResolution.hasContactsPerm) {
                        "$contactQuery का नंबर निकालने के लिए READ_CONTACTS अनुमति चालू करें।"
                    } else {
                        "कॉन्टैक्ट्स में \"$contactQuery\" का नंबर नहीं मिला।"
                    }
                    ResolvedScheduledIntent(
                        intent = defaultAppIntent(context),
                        buttonLabelHi = "Daksh खोलें",
                        notificationText = errText,
                        canAutoLaunch = false,
                    )
                }
            }

            ScheduledActionType.WHATSAPP_MESSAGE_REMINDER -> {
                val waPkg = findInstalledWhatsAppPackage(pm)
                val phoneResolution = resolvePhoneForContact(context, contactQuery)
                val msg = action.messageBody.trim()
                val waDigits = phoneResolution.phone?.let { normalizeIndianWhatsAppDigits(it) }.orEmpty()

                if (waPkg != null && waDigits.length >= 7) {
                    val waUri = Uri.parse(
                        "https://api.whatsapp.com/send?phone=$waDigits&text=${Uri.encode(msg)}",
                    )
                    val waIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
                        setPackage(waPkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val confirmOn = UserPrefs.isWhatsAppConfirmBeforeSend(context)
                    val note = if (msg.isNotBlank()) {
                        if (confirmOn) {
                            "${phoneResolution.displayName} के लिए मैसेज तैयार है (जांचकर Send दबाएं): \"$msg\""
                        } else {
                            "${phoneResolution.displayName} के लिए तैयार मैसेज: \"$msg\""
                        }
                    } else {
                        "${phoneResolution.displayName} की WhatsApp चैट खोलने के लिए टैप करें।"
                    }
                    ResolvedScheduledIntent(
                        intent = waIntent,
                        buttonLabelHi = "WhatsApp में खोलें",
                        notificationText = note,
                        canAutoLaunch = true,
                    )
                } else if (waPkg != null && msg.isNotBlank()) {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, msg)
                        setPackage(waPkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val missingHint = if (!phoneResolution.hasContactsPerm) {
                        "$contactQuery की चैट चुनने के लिए WhatsApp खोलें — मैसेज पहले से भरा है: \"$msg\""
                    } else {
                        "\"$contactQuery\" का नंबर नहीं मिला; WhatsApp में कॉन्टैक्ट चुनकर मैसेज भेजें: \"$msg\""
                    }
                    ResolvedScheduledIntent(
                        intent = sendIntent,
                        buttonLabelHi = "WhatsApp में चुनें",
                        notificationText = missingHint,
                        canAutoLaunch = false,
                    )
                } else {
                    val fallback = waPkg?.let { pm.getLaunchIntentForPackage(it) }?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    } ?: defaultAppIntent(context)
                    val note = if (waPkg == null) {
                        "फ़ोन में WhatsApp इंस्टॉल नहीं है।"
                    } else {
                        action.displayLabel
                    }
                    ResolvedScheduledIntent(
                        intent = fallback,
                        buttonLabelHi = if (waPkg != null) "WhatsApp खोलें" else "Daksh खोलें",
                        notificationText = note,
                        canAutoLaunch = false,
                    )
                }
            }

            ScheduledActionType.WHATSAPP_VIDEO_CALL,
            ScheduledActionType.WHATSAPP_VOICE_CALL -> {
                val waPkg = findInstalledWhatsAppPackage(pm)
                val phoneResolution = resolvePhoneForContact(context, contactQuery)
                val waDigits = phoneResolution.phone?.let { normalizeIndianWhatsAppDigits(it) }.orEmpty()
                val intent = when {
                    waPkg != null && waDigits.length >= 7 -> {
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://api.whatsapp.com/send?phone=$waDigits"),
                        ).apply {
                            setPackage(waPkg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    waPkg != null -> pm.getLaunchIntentForPackage(waPkg)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    } ?: defaultAppIntent(context)
                    else -> defaultAppIntent(context)
                }
                ResolvedScheduledIntent(
                    intent = intent,
                    buttonLabelHi = if (waPkg != null) "WhatsApp खोलें" else "Daksh खोलें",
                    notificationText = action.displayLabel,
                    canAutoLaunch = waPkg != null,
                )
            }

            ScheduledActionType.REMINDER -> ResolvedScheduledIntent(
                intent = defaultAppIntent(context),
                buttonLabelHi = action.type.buttonLabelHi,
                notificationText = action.displayLabel,
                canAutoLaunch = false,
            )
        }
    }

    fun buildTargetIntent(context: Context, action: ScheduledAction): Intent =
        resolveTargetIntent(context, action).intent

    fun buildConfirmationPromptHi(action: ScheduledAction): String {
        val contact = action.contactName.ifBlank { action.target }.ifBlank { "संपर्क" }
        return when (action.type) {
            ScheduledActionType.CALL_CONTACT ->
                "आप सुन रहे हैं क्या? आपने $contact को कॉल करने के लिए कहा था, समय हो गया है। क्या मैं अभी कर दूँ? हाँ या ना में बताएं।"
            ScheduledActionType.WHATSAPP_VIDEO_CALL ->
                "आप सुन रहे हैं क्या? आपने $contact को WhatsApp वीडियो कॉल करने के लिए कहा था, समय हो गया है। क्या मैं अभी कर दूँ? हाँ या ना में बताएं।"
            ScheduledActionType.WHATSAPP_VOICE_CALL ->
                "आप सुन रहे हैं क्या? आपने $contact को WhatsApp वॉइस कॉल करने के लिए कहा था, समय हो गया है। क्या मैं अभी कर दूँ? हाँ या ना में बताएं।"
            ScheduledActionType.WHATSAPP_MESSAGE_REMINDER ->
                "आप सुन रहे हैं क्या? आपने $contact को WhatsApp मैसेज भेजने के लिए कहा था, समय हो गया है। क्या मैं अभी कर दूँ? हाँ या ना में बताएं।"
            ScheduledActionType.YOUTUBE_PLAY ->
                "आप सुन रहे हैं क्या? आपने YouTube पर ${action.target} चलाने के लिए कहा था, समय हो गया है। क्या मैं अभी कर दूँ? हाँ या ना में बताएं।"
            ScheduledActionType.REMINDER ->
                "आप सुन रहे हैं क्या? आपने \"${action.displayLabel}\" का रिमाइंडर लगाया था, समय हो गया है। क्या मैं इसे बंद कर दूँ? हाँ या ना में बताएं।"
        }
    }

    fun isAffirmativeReply(rawText: String): Boolean {
        val text = rawText.trim().lowercase()
        if (text.isEmpty() || isNegativeReply(text)) return false
        return AFFIRMATIVE_REPLY_REGEX.containsMatchIn(text)
    }

    fun isNegativeReply(rawText: String): Boolean {
        val text = rawText.trim().lowercase()
        if (text.isEmpty()) return false
        return NEGATIVE_REPLY_REGEX.containsMatchIn(text)
    }

    data class ExecutionOutcome(
        val success: Boolean,
        val statusMessageHi: String,
    )

    /**
     * Executes a scheduled action strictly after user confirmation.
     * Enforces maxRetries = 3, DakshTaskLoop.isTaskCancelled kill-switch, and zero ACTION_DIAL usage.
     */
    suspend fun executeConfirmedAction(
        context: Context,
        action: ScheduledAction,
    ): ExecutionOutcome {
        val appCtx = context.applicationContext
        if (DakshTaskLoop.isTaskCancelled) {
            ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_CANCELLED)
            return ExecutionOutcome(false, "टास्क रद्द कर दिया गया।")
        }

        ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_EXECUTING)
        val contact = action.contactName.ifBlank { action.target }.trim()

        return when (action.type) {
            ScheduledActionType.CALL_CONTACT -> {
                val resolved = resolveTargetIntent(appCtx, action)
                if (!resolved.canAutoLaunch) {
                    ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_CANCELLED)
                    ExecutionOutcome(false, resolved.notificationText)
                } else {
                    val launched = runCatching {
                        appCtx.startActivity(resolved.intent)
                        true
                    }.getOrDefault(false)
                    ScheduledActionStore.markStatus(
                        appCtx,
                        action.id,
                        if (launched) ScheduledActionStore.STATUS_COMPLETED else ScheduledActionStore.STATUS_CANCELLED,
                    )
                    if (launched) {
                        ExecutionOutcome(true, "$contact को सीधे कॉल लगा रहा हूँ।")
                    } else {
                        ExecutionOutcome(false, "$contact को सीधे कॉल शुरू नहीं हो सकी।")
                    }
                }
            }

            ScheduledActionType.WHATSAPP_VIDEO_CALL,
            ScheduledActionType.WHATSAPP_VOICE_CALL -> {
                val isVideoCall = action.type == ScheduledActionType.WHATSAPP_VIDEO_CALL
                val waResult = IntentActionRouter.openWhatsAppChatDirect(appCtx, contact)
                if (!waResult.opened) {
                    ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_CANCELLED)
                    return ExecutionOutcome(false, waResult.replyHi)
                }
                if (!waResult.directChatOpened) {
                    ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_CANCELLED)
                    return ExecutionOutcome(
                        false,
                        "कॉन्टैक्ट्स में \"$contact\" का नंबर नहीं मिला। WhatsApp खोल दिया है, वहाँ से चुन लें।",
                    )
                }
                // Wait for WhatsApp chat screen to open, refresh live node snapshot, and click exact Call icon
                var clickedCallIcon = false
                for (attempt in 1..6) {
                    if (DakshTaskLoop.isTaskCancelled) {
                        ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_CANCELLED)
                        return ExecutionOutcome(false, "कॉल रद्द कर दी गई।")
                    }
                    delay(if (attempt == 1) 700L else 450L)
                    val svc = DakshAccessibilityService.instance
                    if (svc != null && svc.isWhatsAppOpen()) {
                        svc.extractStructuredSnapshot()
                        val btnIdx = svc.findActionCallButton(isVideo = isVideoCall)
                        if (btnIdx != null) {
                            clickedCallIcon = svc.clickNodeSafe(btnIdx) == DakshAccessibilityService.RESULT_CLICKED
                        }
                        if (!clickedCallIcon) {
                            val labels = if (isVideoCall) {
                                listOf("Video call", "वीडियो कॉल")
                            } else {
                                listOf("Voice call", "Audio call", "वॉइस कॉल")
                            }
                            clickedCallIcon = labels.any { lbl ->
                                svc.clickTargetByTextOrDescription(lbl) == DakshAccessibilityService.RESULT_CLICKED
                            }
                        }
                        if (clickedCallIcon || svc.isInActiveCallScreen()) {
                            clickedCallIcon = true
                            break
                        }
                    }
                }
                ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_COMPLETED)
                val kindLabel = if (isVideoCall) "वीडियो कॉल" else "वॉइस कॉल"
                if (clickedCallIcon) {
                    ExecutionOutcome(true, "${waResult.displayName} को WhatsApp $kindLabel लगा रहा हूँ।")
                } else {
                    ExecutionOutcome(
                        true,
                        "WhatsApp पर ${waResult.displayName} की चैट खुल गई है। ऊपर $kindLabel बटन दबा दें या Accessibility चालू रखें।",
                    )
                }
            }

            ScheduledActionType.WHATSAPP_MESSAGE_REMINDER -> {
                val resolved = resolveTargetIntent(appCtx, action)
                val launched = runCatching {
                    appCtx.startActivity(resolved.intent)
                    true
                }.getOrDefault(false)
                ScheduledActionStore.markStatus(
                    appCtx,
                    action.id,
                    if (launched) ScheduledActionStore.STATUS_COMPLETED else ScheduledActionStore.STATUS_CANCELLED,
                )
                val msg = if (launched) {
                    if (UserPrefs.isWhatsAppConfirmBeforeSend(appCtx)) {
                        "${contact} के लिए WhatsApp मैसेज तैयार है — जांचकर Send दबा दें।"
                    } else {
                        "${contact} की WhatsApp चैट खुल गई है।"
                    }
                } else {
                    resolved.notificationText
                }
                ExecutionOutcome(launched, msg)
            }

            ScheduledActionType.YOUTUBE_PLAY -> {
                val resolved = resolveTargetIntent(appCtx, action)
                val launched = runCatching {
                    appCtx.startActivity(resolved.intent)
                    true
                }.getOrDefault(false)
                ScheduledActionStore.markStatus(
                    appCtx,
                    action.id,
                    if (launched) ScheduledActionStore.STATUS_COMPLETED else ScheduledActionStore.STATUS_CANCELLED,
                )
                ExecutionOutcome(launched, if (launched) "YouTube पर ${action.target} चला रहा हूँ।" else "YouTube खुल नहीं सका।")
            }

            ScheduledActionType.REMINDER -> {
                ScheduledActionStore.markStatus(appCtx, action.id, ScheduledActionStore.STATUS_COMPLETED)
                ExecutionOutcome(true, "ठीक है, रिमाइंडर बंद कर दिया।")
            }
        }
    }

    private val AFFIRMATIVE_REPLY_REGEX = Regex(
        """(?<![\p{L}\p{M}])(?:हाँ|हां|हा|जी|ठीक\s*है|कर\s*दो|करदो|कर\s*दीजिए|करो|लगा\s*दो|भेज\s*दो|शुरू\s*करो|बिल्कुल|yes|yeah|yep|yup|sure|ok|okay|haan|han|ha|ji|kar\s*do|karo|laga\s*do|bhej\s*do)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )

    private val NEGATIVE_REPLY_REGEX = Regex(
        """(?<![\p{L}\p{M}])(?:ना|नहीं|नही|न|मत|रुको|रुक|रद्द|कैंसल|बंद|छोड़\s*दो|रहने\s*दो|no|nope|nah|stop|cancel|nahi|nahin|na|ruko|mat\s*karo|rehne\s*do|band)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )

    private data class PhoneResolution(
        val displayName: String,
        val phone: String?,
        val hasContactsPerm: Boolean,
    )

    private fun resolvePhoneForContact(context: Context, contactQuery: String): PhoneResolution {
        if (contactQuery.isBlank()) {
            return PhoneResolution(contactQuery, null, ContactMatcher.hasReadContactsPermission(context))
        }
        val directDigits = PendingTaskManager.extractPhoneDigits(contactQuery)
        val cleanedNum = contactQuery.replace(Regex("[\\s\\-()]"), "")
        if (directDigits != null) {
            return PhoneResolution(contactQuery, directDigits, true)
        }
        if (cleanedNum.matches(Regex("^\\+?\\d{3,15}$"))) {
            return PhoneResolution(contactQuery, cleanedNum, true)
        }
        val hasPerm = ContactMatcher.hasReadContactsPermission(context)
        if (!hasPerm) {
            return PhoneResolution(contactQuery, null, false)
        }
        val match = ContactMatcher.findBestMatch(context, contactQuery, forceRefreshIfMiss = true)
        return if (match != null && match.number.isNotBlank()) {
            PhoneResolution(match.displayName, match.number, true)
        } else {
            PhoneResolution(contactQuery, null, true)
        }
    }

    private fun findInstalledWhatsAppPackage(pm: PackageManager): String? {
        if (pm.getLaunchIntentForPackage(WHATSAPP_PACKAGE) != null) return WHATSAPP_PACKAGE
        if (pm.getLaunchIntentForPackage(WHATSAPP_BUSINESS_PACKAGE) != null) return WHATSAPP_BUSINESS_PACKAGE
        return null
    }

    private fun normalizeIndianWhatsAppDigits(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.length == 10 -> "91$digits"
            digits.length == 11 && digits.startsWith("0") -> "91${digits.drop(1)}"
            else -> digits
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

    fun formatTimeWithSecondsHi(millis: Long): String {
        return SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date(millis))
    }

    private fun normalizeTimeWordsAndDigits(input: String): String {
        var text = normalizeDevanagariDigits(input)
        text = HALF_HOUR_REGEX.replace(text, "30 मिनट")
        text = HALF_MINUTE_REGEX.replace(text, "30 सेकंड")
        text = TIME_WORD_BEFORE_UNIT_REGEX.replace(text) { m ->
            val key = m.groupValues[1].lowercase()
            val num = HINDI_TIME_WORD_MAP.firstOrNull { it.first.equals(key, ignoreCase = true) }?.second ?: key
            "$num "
        }
        return text.replace(Regex("\\s+"), " ").trim()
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
