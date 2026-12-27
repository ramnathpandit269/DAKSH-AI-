package com.daksh.assistant.notifications

import android.content.Context
import android.media.AudioManager
import com.daksh.assistant.data.UserPrefs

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
        "बाद में",
        "कुछ नहीं",
    )

    private val STOP_PHRASES_EN = listOf(
        "rehne do",
        "rahene do",
        "band karo",
        "chhod do",
        "chhor do",
        "baad mein",
        "baad me",
        "kuch nahi",
        "kuchh nahi",
        "cancel",
        "stop",
    )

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

    fun isInPhoneCall(context: Context): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        val mode = audioManager.mode
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    fun buildAnnouncement(record: PersonalMessageRecord): String {
        val normalizedBody = record.messageText.replace(Regex("\\s+"), " ").trim()
        val shortText = if (normalizedBody.length > 140) {
            normalizedBody.take(140).trimEnd() + "…"
        } else {
            normalizedBody
        }
        return "${UserPrefs.getUserTitle()}, ${record.senderName} का ${record.appLabel} मैसेज आया है — $shortText। क्या जवाब दूँ?"
    }

    fun classifyFollowUpReply(transcript: String): FollowUpReplyDecision {
        val raw = transcript.trim()
        if (raw.isEmpty()) return FollowUpReplyDecision.Stop

        val lower = raw.lowercase()
        if (STOP_PHRASES_HI.any { lower.contains(it) } ||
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
