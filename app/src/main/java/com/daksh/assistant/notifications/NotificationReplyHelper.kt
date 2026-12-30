package com.daksh.assistant.notifications

import android.content.Context
import android.media.AudioManager
import com.daksh.assistant.data.UserPrefs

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

    fun buildAnnouncement(
        record: PersonalMessageRecord,
        askForReply: Boolean = true,
    ): String {
        val userTitle = UserPrefs.getUserTitle()
        val sender = record.senderName.trim()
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
            " क्या मैं आपसे पूछकर रिप्लाई करूँ, या खुद समझकर ड्राफ्ट बनाऊँ?"
        } else {
            ""
        }

        if (mediaPhrase != null) {
            val caption = extractCaptionIfAny(normalizedBody)
            return if (caption.isNullOrBlank()) {
                "$sender ने ${record.appLabel} पर $mediaPhrase।$suffix"
            } else {
                val shortCap = if (caption.length > 120) caption.take(120).trimEnd() + "…" else caption
                "$sender ने ${record.appLabel} पर $mediaPhrase: '$shortCap'।$suffix"
            }
        }

        val shortText = if (normalizedBody.length > 140) {
            normalizedBody.take(140).trimEnd() + "…"
        } else {
            normalizedBody
        }
        return "$sender का ${record.appLabel} मैसेज आया है: '$shortText'।$suffix"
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

    fun sanitizeAiDraftForSensitiveContent(incomingMessage: String, aiDraft: String): String {
        val cleaned = aiDraft.trim()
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
