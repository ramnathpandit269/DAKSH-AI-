package com.daksh.assistant.actions

/**
 * Strict 0-API search query cleaner for YouTube and any other app's search box.
 * Strips command filler words/phrases so ONLY the clean target phrase
 * (e.g., "खेसारी लाल का गाना" or "black t-shirt") is typed into search boxes.
 */
object QueryCleaner {

    const val SEARCH_FOLLOW_UP_HI =
        "खोज हो गई है — अब पहला चलाऊँ, नीचे स्क्रॉल करूँ, या कुछ और?"

    private val LEADING_FILLER_PHRASES = listOf(
        "youtube खोलो और",
        "यूट्यूब खोलो और",
        "youtube ओपन करो और",
        "यूट्यूब ओपन करो और",
        "youtube पर",
        "यूट्यूब पर",
        "youtube में",
        "यूट्यूब में",
        "amazon पर",
        "अमेज़न पर",
        "अमेजन पर",
        "flipkart पर",
        "फ्लिपकार्ट पर",
        "meesho पर",
        "मीशो पर",
        "myntra पर",
        "मिंत्रा पर",
        "यूट्यूब खोलो",
        "youtube खोलो",
        "ओपन करो और",
        "खोलो और",
        "open youtube and",
        "search for",
        "search on youtube",
        "play on youtube",
        "find me",
        "order me",
        "buy me",
        "book me",
        "please",
        "plz",
        "प्लीज़",
        "प्लीज",
        "जरा",
        "ज़रा",
        "मेरे लिए",
    )

    private val TRAILING_COMMAND_PHRASES = listOf(
        "सर्च करके दिखाओ",
        "सर्च करके",
        "ढूंढ के दिखाओ",
        "खोज के दिखाओ",
        "सर्च करो",
        "सर्च कर दो",
        "ढूंढो",
        "ढूंढ दो",
        "खोजो",
        "खोज दो",
        "प्ले करो",
        "प्ले कर दो",
        "चला दो",
        "चला देना",
        "चलाओ",
        "बजा दो",
        "बजा देना",
        "बजाओ",
        "ऑर्डर करो",
        "ऑर्डर कर दो",
        "बुक करो",
        "बुक कर दो",
        "खरीद दो",
        "खरीदो",
        "ओपन करो",
        "खोल दो",
        "खोलो",
        "दिखाओ",
        "दिखा दो",
        "search karo",
        "search kar do",
        "play karo",
        "play kar do",
        "chala do",
        "chala dena",
        "chalao",
        "dhundho",
        "khojo",
        "order karo",
        "order kar do",
        "book karo",
        "book kar do",
        "open karo",
        "kholo",
        "khol do",
        "dikhao",
        "on youtube",
        "in youtube",
        "search",
        "play",
        "open",
        "find",
        "order",
        "book",
        "buy",
        "वाला",
        "वाले",
        "वाली",
        "की",
        "का",
        "के",
    )

    private val INLINE_APP_COMMAND_REGEX = Regex(
        "(?i)\\b(youtube\\s+open|open\\s+youtube|search\\s+karo|play\\s+karo|order\\s+karo|book\\s+karo)\\b|" +
            "(यूट्यूब\\s*खोलो|यूट्यूब\\s*ओपन\\s*करो|ओपन\\s*करो|सर्च\\s*करो|प्ले\\s*करो|चला\\s*दो|ऑर्डर\\s*करो|बुक\\s*करो|ढूंढो|खोजो)",
    )

    fun clean(raw: String): String {
        var s = raw
            .replace(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER, "")
            .trim()
            .trim('"', '\'', '“', '”', '।', '.', ',', '?', '!')
            .replace(Regex("\\s+"), " ")
        if (s.isEmpty()) return ""

        // Strip inline multi-word command clauses
        s = INLINE_APP_COMMAND_REGEX.replace(s, " ").replace(Regex("\\s+"), " ").trim()

        // Strip leading filler phrases iteratively
        var changed = true
        while (changed) {
            changed = false
            val lower = s.lowercase()
            for (phrase in LEADING_FILLER_PHRASES) {
                val pLower = phrase.lowercase()
                if (lower == pLower) {
                    s = ""
                    changed = true
                    break
                }
                if (lower.startsWith("$pLower ")) {
                    s = s.substring(phrase.length).trim()
                    changed = true
                    break
                }
            }
        }

        // Strip trailing command/particle filler words iteratively
        changed = true
        while (changed) {
            changed = false
            val lower = s.lowercase()
            for (phrase in TRAILING_COMMAND_PHRASES) {
                val pLower = phrase.lowercase()
                if (lower == pLower) {
                    s = ""
                    changed = true
                    break
                }
                if (lower.endsWith(" $pLower")) {
                    s = s.substring(0, s.length - phrase.length).trim()
                    changed = true
                    break
                }
            }
        }

        // Strip leftover leading connector words like "और", "कि", "ka", "ki"
        s = s.replace(Regex("^(और|या|वाला|की|का|के|and|for|on|in|to)\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '—', ',', '.', '।')

        return s.ifBlank { raw.trim() }
    }
}
