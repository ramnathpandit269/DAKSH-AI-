package com.daksh.assistant.notifications

import android.content.Context
import android.media.AudioManager
import com.daksh.assistant.data.UserPrefs
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

enum class PersonalMediaKind {
    TEXT,
    PHOTO,
    VIDEO,
    VOICE_NOTE,
    AUDIO,
    DOCUMENT,
    STICKER,
    GIF,
}

sealed interface FollowUpReplyDecision {
    data object Stop : FollowUpReplyDecision
    data object AutoAi : FollowUpReplyDecision
    data class Manual(val messageText: String) : FollowUpReplyDecision
}

object NotificationReplyHelper {

    private val STOP_PHRASES_HI = listOf(
        "रहने दो",
        "बंद करो",
        "छोड़ दो",
        "मत भेजो",
        "अभी नहीं",
        "रिप्लाई मत करो",
        "जवाब मत दो",
        "बाद में",
        "कुछ नहीं",
        "नहीं",
    )

    private val STOP_PHRASES_EN = listOf(
        "rehne do",
        "rahene do",
        "band karo",
        "chhod do",
        "chhor do",
        "mat bhejo",
        "abhi nahi",
        "baad mein",
        "baad me",
        "kuch nahi",
        "kuchh nahi",
        "don't reply",
        "dont reply",
        "no reply",
        "cancel",
        "stop",
        "nope",
    )

    private val EXACT_STOP_TOKENS = setOf("no", "nahi", "nahin", "ना", "नही")

    private val AUTO_AI_PHRASES_HI = listOf(
        "अपने हिसाब से देख लो",
        "अपने हिसाब से जवाब दे दो",
        "अपने हिसाब से रिप्लाई कर दो",
        "अपने हिसाब से लिख दो",
        "अपने हिसाब से भेज दो",
        "तुम ही रिप्लाई कर दो",
        "तुम ही रिप्लाई करो",
        "तुम ही जवाब दे दो",
    )

    private val AUTO_AI_PHRASES_EN = listOf(
        "apne hisab se dekh lo",
        "apne hisab se jawab de do",
        "apne hisab se reply kar do",
        "apne hisab se likh do",
        "apne hisab se bhej do",
        "tum hi reply kar do",
        "tum hi reply karo",
        "tum hi jawab de do",
    )

    private val LEADING_MANUAL_TRIGGERS = Regex(
        """^(?:हे\s*दक्ष|दक्ष|लिख\s*दो(?:\s*कि)?|बोल\s*दो(?:\s*कि)?|कह\s*दो(?:\s*कि)?|जवाब\s*(?:दे\s*)?दो(?:\s*कि)?|रिप्लाई\s*कर(?:ो|\s*दो)(?:\s*कि)?|मैसेज\s*कर(?:ो|\s*दो)(?:\s*कि)?|भेज\s*दो(?:\s*कि)?|कि|hey\s+daksh|daksh|likh\s+do(?:\s+ki)?|bol\s+do(?:\s+ki)?|keh\s+do(?:\s+ki)?|kah\s+do(?:\s+ki)?|jawab\s+(?:de\s+)?do(?:\s+ki)?|reply\s+kar(?:o|\s+do)(?:\s+ki)?|reply|ki|:|-|\s)+""",
        setOf(RegexOption.IGNORE_CASE),
    )

    private val SENSITIVE_INCOMING_TOKENS = listOf(
        "otp", "pin", "password", "passcode", "cvv", "mpin", "upi",
        "ओटीपी", "पिन", "पासवर्ड", "पेमेंट", "पैसे भेज", "ट्रांसफर",
    )

    private val SHORTCODE_OR_SMS_HEADER_REGEX = Regex(
        "^(?:\\d{4,7}|[A-Z]{2}[-_][A-Z0-9]{3,12})$",
    )

    private val PROMO_OR_AUTOMATED_SENDER_TOKENS = listOf(
        "whatsapp", "noreply", "no-reply", "donotreply", "do not reply",
        "alert", "alerts", "notify", "notification", "promo", "promotion",
        "offer", "offers", "discount", "deals", "updates", "support",
        "customer care", "helpdesk", "chatbot", "automated", "bot",
        "bank", "hdfc", "sbi", "icici", "axis", "kotak", "pnb", "bob",
        "paytm", "phonepe", "gpay", "google pay", "amazon", "flipkart",
        "myntra", "meesho", "zomato", "swiggy", "uber", "ola", "rapido",
        "jio", "airtel", "bsnl", "vodafone", "irctc", "lic", "bajaj",
        "verification", "verified business", "official", "unknown",
    )

    private val PROMO_OR_AUTOMATED_BODY_TOKENS = listOf(
        "unsubscribe", "reply stop", "opt out", "opt-out", "stop to opt",
        "automated message", "auto-generated", "system generated", "do not reply",
        "verification code", "security code", "one time password", "one-time password",
        "flat ", "% off", "limited time offer", "coupon code", "promo code",
        "order id", "order #", "tracking id", "awb", "out for delivery",
        "delivered", "dispatched", "invoice", "bill due", "emi due",
        "recharge now", "account debited", "account credited",
    )

    fun isInPhoneCall(context: Context): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        val mode = audioManager.mode
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    fun isAutomatedOrBusinessPromo(
        senderName: String,
        messageText: String,
    ): Boolean {
        val sender = senderName.trim()
        if (sender.isEmpty()) return true
        if (SHORTCODE_OR_SMS_HEADER_REGEX.matches(sender)) return true

        val lowerSender = sender.lowercase()
        if (PROMO_OR_AUTOMATED_SENDER_TOKENS.any { lowerSender.contains(it) }) {
            return true
        }
        if (NotificationRadarStore.isSensitiveMessage(messageText) ||
            NotificationRadarStore.isSensitiveMessage(sender)
        ) {
            return true
        }
        val lowerBody = messageText.lowercase()
        return PROMO_OR_AUTOMATED_BODY_TOKENS.any { lowerBody.contains(it) }
    }

    private val HIDDEN_PREVIEW_REGEX = Regex(
        """^(?:\d+\s+)?(?:new\s+messages?|unread\s+messages?|messages?|you\s+have\s+(?:a\s+|\d+\s+)?new\s+messages?|sent\s+(?:you\s+)?a\s+message|shared\s+a\s+message|नया\s+मैसेज|नए\s+मैसेज|मैसेज\s+भेजा|नया\s+संदेश|संदेश\s+भेजा)[.!।…\s]*$""",
        RegexOption.IGNORE_CASE,
    )

    private val HIDDEN_PREVIEW_CONTAINS_TOKENS = listOf(
        "sent you a message",
        "sent a message",
        "you have a new message",
        "messages from",
        "new message",
        "content hidden",
        "message content hidden",
        "sensitive notification content hidden",
        "मैसेज भेजा है",
        "नया मैसेज आया",
    )

    fun isHiddenMessagePreview(raw: String): Boolean {
        val cleaned = raw.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return true
        if (HIDDEN_PREVIEW_REGEX.matches(cleaned)) return true
        val lower = cleaned.lowercase()
        // Short preview strings containing hidden placeholders (ignore long actual sentences)
        return cleaned.length <= 68 && HIDDEN_PREVIEW_CONTAINS_TOKENS.any { lower.contains(it) }
    }

    fun buildAnnouncement(
        record: PersonalMessageRecord,
        askForReply: Boolean = true,
    ): String {
        val sender = record.senderName.trim()
        val group = record.groupName.trim()
        val appLabel = record.appLabel
        val normalizedBody = record.messageText.replace(Regex("\\s+"), " ").trim()
        val mediaPhrase = when (record.mediaKind) {
            PersonalMediaKind.PHOTO -> "फोटो भेजी है"
            PersonalMediaKind.VIDEO -> "वीडियो भेजा है"
            PersonalMediaKind.VOICE_NOTE -> "वॉइस मैसेज भेजा है"
            PersonalMediaKind.AUDIO -> "ऑडियो भेजा है"
            PersonalMediaKind.DOCUMENT -> "डॉक्यूमेंट भेजा है"
            PersonalMediaKind.STICKER -> "स्टीकर भेजा है"
            PersonalMediaKind.GIF -> "GIF भेजा है"
            PersonalMediaKind.TEXT -> null
        }
        val suffix = if (askForReply) {
            " क्या रिप्लाई भेजना है?"
        } else {
            ""
        }

        if (mediaPhrase != null) {
            val caption = extractCaptionIfAny(normalizedBody)
            val whoWhere = if (group.isNotBlank()) {
                "$appLabel ग्रुप '$group' में $sender ने $mediaPhrase"
            } else {
                "$sender ने $appLabel पर $mediaPhrase"
            }
            return if (caption.isNullOrBlank()) {
                "$whoWhere।$suffix"
            } else {
                val shortCap = if (caption.length > 120) caption.take(120).trimEnd() + "…" else caption
                "$whoWhere: '$shortCap'।$suffix"
            }
        }

        val shortText = if (normalizedBody.length > 140) {
            normalizedBody.take(140).trimEnd() + "…"
        } else {
            normalizedBody
        }
        return if (group.isNotBlank()) {
            "$appLabel ग्रुप '$group' में $sender का मैसेज आया है: '$shortText'।$suffix"
        } else {
            "$sender का $appLabel मैसेज आया है: '$shortText'।$suffix"
        }
    }

    private fun extractCaptionIfAny(body: String): String? {
        val standardPrefixes = setOf(
            "📷 फोटो भेजी है",
            "🎥 वीडियो भेजा है",
            "🎤 वॉइस मैसेज भेजा है",
            "🎵 ऑडियो भेजा है",
            "📄 डॉक्यूमेंट भेजा है",
            "स्टीकर भेजा है",
            "gif भेजा है",
            "photo",
            "video",
            "voice message",
            "audio",
            "document",
            "sticker",
            "gif",
        )
        val lower = body.lowercase().trim()
        if (lower in standardPrefixes) return null
        val colonIdx = body.indexOf(": ")
        if (colonIdx in 1..40) {
            val after = body.substring(colonIdx + 2).trim()
            if (after.isNotBlank() && after.lowercase() !in standardPrefixes) {
                return after
            }
        }
        return null
    }

    fun classifyFollowUpReply(transcript: String): FollowUpReplyDecision {
        val raw = transcript.trim()
        if (raw.isEmpty()) return FollowUpReplyDecision.Stop

        val lower = raw.lowercase()
        if (lower in EXACT_STOP_TOKENS ||
            STOP_PHRASES_HI.any { lower.contains(it) } ||
            STOP_PHRASES_EN.any { lower.contains(it) }
        ) {
            return FollowUpReplyDecision.Stop
        }

        if (AUTO_AI_PHRASES_HI.any { lower.contains(it) } ||
            AUTO_AI_PHRASES_EN.any { lower.contains(it) }
        ) {
            return FollowUpReplyDecision.AutoAi
        }

        val stripped = LEADING_MANUAL_TRIGGERS.replace(raw, "").trim()
        return if (stripped.isBlank()) {
            FollowUpReplyDecision.Stop
        } else {
            FollowUpReplyDecision.Manual(stripped)
        }
    }

    private val AI_DISCLOSURE_REGEX = Regex(
        """(मैं\s*(?:उनका|इनका|एक)?\s*(?:ai|एआई|व्यक्तिगत)?\s*(?:असिस्टेंट|सहायक)\s*(?:दक्ष)?\s*(?:बोल\s*रहा\s*हूँ|हूँ)|असिस्टेंट\s*दक्ष|ai\s*assistant|i\s*am\s*(?:an?\s*)?(?:ai|assistant|daksh)|daksh\s+speaking|अक्षय\s+अभी\s+व्यस्त\s+हैं)""",
        RegexOption.IGNORE_CASE,
    )

    private val JSON_FIELD_REGEX = Regex(
        """"(?:reply|text|message|response|content|say|answer)"\s*:\s*"((?:[^"\\]|\\.)*)"""",
        RegexOption.IGNORE_CASE,
    )

    private val UNAPPROVED_ACTION_PROMISE_REGEX = Regex(
        """(फोटो\s*(?:अभी\s*)?(?:एडिट|बना|भेज)|एडिट\s*करके\s*भेज|पैसे\s*(?:अभी\s*)?(?:भेज|ट्रांसफर)|फाइल\s*(?:अभी\s*)?भेज|अभी\s*(?:आ\s*रहा|मिलने\s*आ|भेज\s*रहा|भेजता\s*हूँ|भेजती\s*हूँ)|editing\s+(?:the\s+)?photo|send(?:ing)?\s+(?:the\s+)?(?:edited\s+)?photo|send(?:ing)?\s+(?:money|payment|file|document)\s+(?:right\s+)?now)""",
        RegexOption.IGNORE_CASE,
    )

    private val CALL_PROMISE_REGEX = Regex(
        """((?:\d+\s*(?:मिनट|मिनिट|मिंट|सेकंड|घंटे|min|mins|minute|minutes)|थोड़ी\s*देर|अभी)\s*(?:में|बाद)?\s*(?:कॉल|फोन|call)\s*(?:करता|करती|करूँगा|करूंगी|कर\s*रहा|कर\s*रही|back)|call\s*(?:you\s*)?back\s*(?:in|shortly|soon|after))""",
        RegexOption.IGNORE_CASE,
    )

    private const val MAX_CONTEXT_TURNS_PER_SENDER = 10
    private val senderConversationHistory = ConcurrentHashMap<String, ArrayDeque<Pair<Boolean, String>>>()

    private const val SPAM_WINDOW_MS = 60_000L
    private const val SPAM_THRESHOLD_COUNT = 3
    private const val SPAM_ALERT_COOLDOWN_MS = 30_000L
    private val senderBurstTimestamps = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val senderLastSpamAlertAtMs = ConcurrentHashMap<String, Long>()

    private val IDENTITY_QUESTION_REGEX = Regex(
        """(तुम\s*कौन\s*हो|आप\s*कौन\s*हो|कौन\s*बोल\s*रहा|कौन\s*है\s*भाई|तुम्हारा\s*नाम|आपका\s*नाम|नाम\s*क्या\s*है|who\s*are\s*you|what\s*is\s*your\s*name|what'?s\s*your\s*name|tum\s*kaun\s*ho|aap\s*kaun\s*ho|kon\s*bol\s*raha|kaun\s*bol\s*raha|naam\s*kya\s*hai|tumhara\s*naam|aapka\s*naam)""",
        RegexOption.IGNORE_CASE,
    )

    fun isIdentityQuestion(raw: String): Boolean {
        val cleaned = raw.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return false
        return IDENTITY_QUESTION_REGEX.containsMatchIn(cleaned)
    }

    fun buildHumanIdentityReply(ownerTitle: String): String {
        val clean = ownerTitle.trim()
        val displayName = when {
            clean.isBlank() ||
                clean.equals("दोस्त", ignoreCase = true) ||
                clean.equals("Boss", ignoreCase = true) ||
                clean.equals("बॉस", ignoreCase = true) ||
                clean.equals("Sir", ignoreCase = true) ||
                clean.equals("सर", ignoreCase = true) -> "अक्षय"
            else -> clean
        }
        return "मैं $displayName बोल रहा हूँ, बताइए क्या काम है?"
    }

    /**
     * Tracks rapid back-to-back messages from the same sender. Returns true when at least
     * 3 messages arrive within 60 seconds (respecting a 30s alert cooldown).
     */
    fun recordAndCheckSpamBurst(
        packageName: String,
        senderOrGroup: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (senderOrGroup.isBlank()) return false
        val key = NotificationPrefs.normalizedSenderKey(packageName, senderOrGroup)
        val queue = senderBurstTimestamps.getOrPut(key) { ArrayDeque() }
        val countInWindow = synchronized(queue) {
            queue.addLast(nowMs)
            while (queue.isNotEmpty() && (nowMs - queue.first()) > SPAM_WINDOW_MS) {
                queue.removeFirst()
            }
            queue.size
        }
        if (countInWindow < SPAM_THRESHOLD_COUNT) return false
        val lastAlert = senderLastSpamAlertAtMs[key] ?: 0L
        if ((nowMs - lastAlert) < SPAM_ALERT_COOLDOWN_MS) return false
        senderLastSpamAlertAtMs[key] = nowMs
        return true
    }

    fun recordSenderContext(
        packageName: String,
        senderOrGroup: String,
        isIncoming: Boolean,
        messageText: String,
    ) {
        val cleaned = cleanOutgoingReply(messageText).take(220)
        if (cleaned.isBlank() || senderOrGroup.isBlank()) return
        val key = NotificationPrefs.normalizedSenderKey(packageName, senderOrGroup)
        val queue = senderConversationHistory.getOrPut(key) { ArrayDeque() }
        synchronized(queue) {
            val last = queue.lastOrNull()
            if (last != null && last.first == isIncoming && last.second.equals(cleaned, ignoreCase = true)) {
                return
            }
            queue.addLast(isIncoming to cleaned)
            while (queue.size > MAX_CONTEXT_TURNS_PER_SENDER) {
                queue.removeFirst()
            }
        }
        if (senderConversationHistory.size > 120) {
            val iterator = senderConversationHistory.entries.iterator()
            var removed = 0
            while (iterator.hasNext() && removed < 30) {
                iterator.next()
                iterator.remove()
                removed++
            }
        }
    }

    fun formatRecentSenderContext(
        packageName: String,
        senderOrGroup: String,
        excludeLatestIncoming: String = "",
    ): String {
        val key = NotificationPrefs.normalizedSenderKey(packageName, senderOrGroup)
        val queue = senderConversationHistory[key] ?: return ""
        val snapshot = synchronized(queue) { queue.toList() }
        if (snapshot.isEmpty()) return ""
        val latestTrimmed = excludeLatestIncoming.trim()
        val trimmed = if (latestTrimmed.isNotEmpty() &&
            snapshot.last().first &&
            snapshot.last().second.equals(latestTrimmed, ignoreCase = true)
        ) {
            snapshot.dropLast(1)
        } else {
            snapshot
        }
        if (trimmed.isEmpty()) return ""
        return trimmed.takeLast(10).joinToString("\n") { (incoming, text) ->
            val role = if (incoming) senderOrGroup.ifBlank { "Them" } else "Me"
            "$role: $text"
        }
    }

    /**
     * Ironclad sanitizer called RIGHT before RemoteInput or ACTION_SET_TEXT.
     * Unwraps any accidental JSON wrapper like {"reply":"..."} and strips braces,
     * backticks, markdown bold markers, and surrounding quotes so raw JSON is NEVER sent.
     */
    fun cleanOutgoingReply(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""

        // Strip markdown code fences (```json ... ```)
        if (text.contains("```")) {
            text = text
                .replace(Regex("```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
                .replace("```", "")
                .trim()
        }

        // Attempt to parse JSON object and extract ONLY the inner reply/text/message value
        val firstBrace = text.indexOf('{')
        val lastBrace = text.lastIndexOf('}')
        if (firstBrace != -1 && lastBrace > firstBrace) {
            val candidateJson = text.substring(firstBrace, lastBrace + 1)
            val parsedValue = runCatching {
                val obj = JSONObject(candidateJson)
                listOf("reply", "text", "message", "response", "content", "say", "answer")
                    .firstNotNullOfOrNull { key ->
                        if (obj.has(key) && !obj.isNull(key)) {
                            obj.optString(key, "").trim().takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                    }
            }.getOrNull()
            if (!parsedValue.isNullOrBlank()) {
                text = parsedValue
            } else {
                val regexHit = JSON_FIELD_REGEX.find(candidateJson)?.groupValues?.getOrNull(1)
                if (!regexHit.isNullOrBlank()) {
                    text = unescapeJsonFragment(regexHit)
                }
            }
        } else if (text.contains("{") && text.contains(":")) {
            // Handle truncated JSON like `{"reply": "Arre bhai...`
            val regexHit = JSON_FIELD_REGEX.find(text)?.groupValues?.getOrNull(1)
            if (!regexHit.isNullOrBlank()) {
                text = unescapeJsonFragment(regexHit)
            }
        }

        // Strip stray prefixes, braces, backticks, markdown stars, and wrapping quotes
        text = text
            .replace(Regex("""^(?:reply|response|message|जवाब)\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .replace("`", "")
            .replace("**", "")
            .replace("*", "")
            .replace("{", "")
            .replace("}", "")
            .replace("\\n", " ")
            .replace("\\\"", "\"")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('"', '\'', '“', '”', '‘', '’')
            .trim()

        return text
    }

    private fun unescapeJsonFragment(raw: String): String =
        raw
            .replace("\\n", " ")
            .replace("\\r", " ")
            .replace("\\t", " ")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .trim()

    fun sanitizeAiDraftForSensitiveContent(
        incomingMessage: String,
        aiDraft: String,
        allowCallBackPromise: Boolean = false,
    ): String {
        val cleaned = cleanOutgoingReply(aiDraft)
        if (cleaned.isBlank()) {
            return "अभी थोड़ा बिज़ी हूँ, थोड़ी देर में देखता हूँ।"
        }
        val containsAiDisclosure = AI_DISCLOSURE_REGEX.containsMatchIn(cleaned) ||
            Regex("""\b(assistant|chatbot|bot)\b""", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) ||
            cleaned.contains("असिस्टेंट") ||
            cleaned.contains("दक्ष")
        if (containsAiDisclosure) {
            return "अभी थोड़ा बिज़ी हूँ, थोड़ी देर में देखता हूँ।"
        }
        if (UNAPPROVED_ACTION_PROMISE_REGEX.containsMatchIn(cleaned) ||
            (!allowCallBackPromise && CALL_PROMISE_REGEX.containsMatchIn(cleaned))
        ) {
            return "अभी थोड़ा बिज़ी हूँ, थोड़ी देर में देख कर बताता हूँ।"
        }
        val lowerIn = incomingMessage.lowercase()
        val asksSensitive = SENSITIVE_INCOMING_TOKENS.any { lowerIn.contains(it) }
        if (!asksSensitive) return cleaned

        val containsDigits = Regex("\\b\\d{4,8}\\b").containsMatchIn(cleaned)
        val lowerOut = cleaned.lowercase()
        val leaksConfirm = containsDigits ||
            lowerOut.contains("otp is") ||
            lowerOut.contains("pin is") ||
            lowerOut.contains("password is") ||
            lowerOut.contains("ओटीपी है") ||
            lowerOut.contains("पिन है") ||
            lowerOut.contains("पेमेंट कन्फर्म") ||
            lowerOut.contains("payment confirmed")
        return if (leaksConfirm) {
            "अभी नहीं भेज सकता, मैं थोड़ी देर में खुद देख कर बताता हूँ।"
        } else {
            cleaned
        }
    }
}
