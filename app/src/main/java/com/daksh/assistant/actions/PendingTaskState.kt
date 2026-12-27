package com.daksh.assistant.actions

/**
 * Small in-memory follow-up state for unresolved WhatsApp contact/number prompts.
 * Prevents subsequent spoken phone numbers (e.g., "नंबर लिखो 9876543210") from being
 * routed to the App Launcher or Play Store.
 */
data class PendingTaskState(
    val type: String,
    val messageText: String,
    val contactHint: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

object PendingTaskManager {

    const val TYPE_WHATSAPP_SEND = "WHATSAPP_SEND"
    const val TTL_MS = 45_000L // 45 seconds auto-expiry context hint

    @Volatile
    private var activeState: PendingTaskState? = null

    fun setPendingWhatsApp(messageText: String, contactHint: String) {
        val cleanedMsg = messageText.trim()
        if (cleanedMsg.isEmpty()) return
        activeState = PendingTaskState(
            type = TYPE_WHATSAPP_SEND,
            messageText = cleanedMsg,
            contactHint = contactHint.trim(),
            createdAtMs = System.currentTimeMillis(),
        )
    }

    fun getActive(): PendingTaskState? {
        val state = activeState ?: return null
        if (System.currentTimeMillis() - state.createdAtMs > TTL_MS) {
            activeState = null
            return null
        }
        return state
    }

    fun clear() {
        activeState = null
    }

    /**
     * Converts Devanagari digits to ASCII, strips spaces/hyphens and spoken prefixes
     * like "नंबर लिखो", "नंबर है", "मेरा नंबर", then returns WhatsApp-ready digits
     * (prepending "91" when exactly 10 digits). Returns null if fewer than 10 digits.
     */
    fun extractPhoneDigits(rawInput: String): String? {
        if (rawInput.isBlank()) return null
        var cleaned = convertDevanagariDigits(rawInput.trim())
        val prefixes = listOf(
            "नंबर लिखो", "नंबर लिख लो", "नंबर है", "मेरा नंबर", "उसका नंबर", "इनका नंबर",
            "यह नंबर", "ये नंबर", "फोन नंबर", "फ़ोन नंबर", "मोबाइल नंबर",
            "number likho", "number hai", "mera number", "uska number", "inka number",
            "yeh number", "ye number", "phone number", "mobile number", "number",
            "नंबर", "फ़ोन", "फोन", "लिखो", "लिख लो", "है",
        ).sortedByDescending { it.length }

        for (prefix in prefixes) {
            cleaned = cleaned.replace(
                Regex("""(?<![\p{L}\p{M}])${Regex.escape(prefix)}(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE),
                " ",
            )
        }

        val digitsOnly = cleaned.filter { it.isDigit() }
        if (digitsOnly.length < 10) return null
        return when {
            digitsOnly.length == 10 -> "91$digitsOnly"
            digitsOnly.length == 11 && digitsOnly.startsWith("0") -> "91${digitsOnly.drop(1)}"
            digitsOnly.length in 10..15 -> digitsOnly
            else -> digitsOnly.takeLast(12)
        }
    }

    fun looksLikeCancel(rawInput: String): Boolean {
        val lower = rawInput.trim().lowercase()
        val cancelTokens = listOf(
            "रहने दो", "छोड़ दो", "छोड दो", "बंद करो", "कैंसल", "मत भेजो", "नहीं भेजना",
            "कुछ नहीं", "बाद में", "cancel", "stop", "never mind", "rehne do", "chhodo", "mat bhejo",
        )
        return cancelTokens.any { lower.contains(it) }
    }

    fun looksLikeUnrelatedCommand(rawInput: String): Boolean {
        val lower = rawInput.trim().lowercase()
        val unrelated = listOf(
            "टॉर्च", "torch", "फ्लैशलाइट", "flashlight", "वॉल्यूम", "volume", "आवाज़ बढ़ा",
            "आवाज़ कम", "म्यूट", "mute", "अलार्म", "alarm", "टाइमर", "timer",
            "यूट्यूब", "youtube", "गाना", "song", "सेटिंग", "settings", "नोटिफिकेशन",
        )
        return unrelated.any { lower.contains(it) }
    }

    private fun convertDevanagariDigits(input: String): String {
        val out = StringBuilder(input.length)
        for (ch in input) {
            val mapped = when (ch) {
                '०' -> '0'
                '१' -> '1'
                '२' -> '2'
                '३' -> '3'
                '४' -> '4'
                '५' -> '5'
                '६' -> '6'
                '७' -> '7'
                '८' -> '8'
                '९' -> '9'
                else -> ch
            }
            out.append(mapped)
        }
        return out.toString()
    }
}
