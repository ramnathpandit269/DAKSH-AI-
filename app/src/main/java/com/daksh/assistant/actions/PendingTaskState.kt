package com.daksh.assistant.actions

/**
 * Small in-memory follow-up state for unresolved WhatsApp contact/number prompts.
 * Prevents subsequent spoken phone numbers (e.g., "नंबर लिखो 9876543210") from being
 * routed to the App Launcher or Play Store.
 */
data class ContactCandidate(
    val displayName: String,
    val number: String,
)

data class PendingTaskState(
    val type: String,
    val messageText: String,
    val contactHint: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val actionKind: String = PendingTaskManager.ACTION_KIND_WHATSAPP_SEND,
    val candidates: List<ContactCandidate> = emptyList(),
)

object PendingTaskManager {

    const val TYPE_WHATSAPP_SEND = "WHATSAPP_SEND"
    const val TYPE_CONTACT_DISAMBIGUATION = "CONTACT_DISAMBIGUATION"
    const val ACTION_KIND_CALL = "CALL"
    const val ACTION_KIND_WHATSAPP_VIDEO = "WHATSAPP_VIDEO_CALL"
    const val ACTION_KIND_WHATSAPP_SEND = "WHATSAPP_SEND"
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
            actionKind = ACTION_KIND_WHATSAPP_SEND,
        )
    }

    fun setPendingContactChoice(
        actionKind: String,
        contactHint: String,
        candidates: List<ContactCandidate>,
        messageText: String = "",
    ) {
        if (candidates.isEmpty()) return
        activeState = PendingTaskState(
            type = TYPE_CONTACT_DISAMBIGUATION,
            messageText = messageText.trim(),
            contactHint = contactHint.trim(),
            createdAtMs = System.currentTimeMillis(),
            actionKind = actionKind,
            candidates = candidates.take(4),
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

    fun looksLikeDisambiguationReply(rawInput: String, state: PendingTaskState): Boolean {
        if (state.type != TYPE_CONTACT_DISAMBIGUATION || state.candidates.isEmpty()) return false
        return looksLikeCancel(rawInput) || resolveCandidateFromReply(rawInput, state.candidates) != null
    }

    fun resolveCandidateFromReply(
        rawInput: String,
        candidates: List<ContactCandidate>,
    ): ContactCandidate? {
        if (candidates.isEmpty() || rawInput.isBlank()) return null
        val normalized = convertDevanagariDigits(rawInput.trim())
        val lower = normalized.lowercase()

        // 1. Explicit ordinal match ("पहला", "दूसरा", "2nd", "2", etc.)
        val ordinalIndex = when {
            Regex("""(?:^|\b)(?:पहला|पहली|पहले|1st|first|one|एक|1)(?:\b|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> 0
            Regex("""(?:^|\b)(?:दूसरा|दूसरी|दूसरे|2nd|second|two|दो|2)(?:\b|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> 1
            Regex("""(?:^|\b)(?:तीसरा|तीसरी|तीसरे|3rd|third|three|तीन|3)(?:\b|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> 2
            Regex("""(?:^|\b)(?:चौथा|चौथी|चौथे|4th|fourth|four|चार|4)(?:\b|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> 3
            else -> null
        }
        if (ordinalIndex != null && ordinalIndex in candidates.indices) {
            return candidates[ordinalIndex]
        }

        // 2. Spoken emoji/symbol description match (e.g. "हाथ जोड़े वाला", "दिल वाला")
        val emojiCueGroups: List<Pair<List<String>, List<String>>> = listOf(
            listOf("हाथ जोड़", "हाथ जोड़े", "नमस्ते", "प्रणाम", "namaste", "pranam", "folded", "pray", "🙏", "🙌") to listOf("🙏", "🙌"),
            listOf("दिल", "हार्ट", "प्यार", "heart", "love", "❤", "♥", "💖", "💕", "💗", "💓") to listOf("❤", "♥", "💖", "💕", "💗", "💓", "💜", "💙", "💚"),
            listOf("मुस्कान", "हँस", "हंस", "स्माइल", "smile", "happy", "😊", "😄", "🙂", "😁") to listOf("😊", "😄", "🙂", "😁", "😃"),
            listOf("फूल", "गुलाब", "flower", "rose", "🌸", "🌹", "🌺") to listOf("🌸", "🌹", "🌺", "🌻", "💐"),
            listOf("तारा", "स्टार", "star", "⭐", "🌟") to listOf("⭐", "🌟", "✨"),
            listOf("आग", "फायर", "fire", "🔥") to listOf("🔥"),
            listOf("कॉल", "फोन", "phone", "call", "📞", "📱") to listOf("📞", "📱", "☎"),
        )
        for ((cues, symbols) in emojiCueGroups) {
            if (cues.any { lower.contains(it) }) {
                val emojiMatch = candidates.firstOrNull { cand ->
                    symbols.any { sym -> cand.displayName.contains(sym) }
                }
                if (emojiMatch != null) return emojiMatch
            }
        }

        // 3. Phone number digits / last-4 suffix match (handles spaced digits and spoken Hindi digit words)
        val hindiDigitNormalized = lower
            .replace("शून्य", "0").replace("ज़ीरो", "0").replace("जीरो", "0").replace("zero", "0")
            .replace("एक", "1").replace("वन", "1")
            .replace("दो", "2").replace("टू", "2")
            .replace("तीन", "3").replace("थ्री", "3")
            .replace("चार", "4").replace("फोर", "4")
            .replace("पांच", "5").replace("पाँच", "5").replace("फाइव", "5")
            .replace("छह", "6").replace("छे", "6").replace("सिक्स", "6")
            .replace("सात", "7").replace("सेवन", "7")
            .replace("आठ", "8").replace("एट", "8")
            .replace("नौ", "9").replace("नाइन", "9")
        val spokenDigits = hindiDigitNormalized.filter { it.isDigit() }
        if (spokenDigits.length >= 4) {
            val suffix4 = spokenDigits.takeLast(4)
            val digitMatch = candidates.firstOrNull { cand ->
                val numDigits = cand.number.filter { it.isDigit() }
                numDigits.endsWith(suffix4) || numDigits.contains(spokenDigits)
            }
            if (digitMatch != null) return digitMatch
        }

        // 4. Fuzzy token match on candidate display name
        val scored = candidates
            .map { cand -> cand to ContactMatcher.scoreCandidate(rawInput, cand.displayName) }
            .maxByOrNull { it.second }
        if (scored != null && scored.second >= 0.68f) {
            return scored.first
        }

        return null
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
