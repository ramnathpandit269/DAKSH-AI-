package com.daksh.assistant.actions

/**
 * Strict 0-API search query cleaner for YouTube and any other app's search box.
 * Strips command filler words/phrases so ONLY the clean target phrase
 * (e.g., "खेसारी लाल का गाना" or "black t-shirt") is typed into search boxes.
 */
object QueryCleaner {

    const val SEARCH_FOLLOW_UP_HI =
        "सर्च हो गया — अब पहला चलाऊँ, दूसरा चलाऊँ, या नीचे स्क्रॉल करूँ?"

    data class ParsedYouTubeCommand(
        val searchQuery: String,
        val targetIndex: Int,
        val autoPlay: Boolean,
        val askAfterSearch: Boolean,
        val preferChannelLatest: Boolean,
    )

    private val YT_INDEX_MARKER_REGEX = Regex("""__YT_IDX_\d+__""")

    private val LEADING_FILLER_PHRASES = listOf(
        "youtube खोलो और",
        "यूट्यूब खोलो और",
        "youtube ओपन करो और",
        "यूट्यूब ओपन करो और",
        "youtube चालू करो और",
        "यूट्यूब चालू करो और",
        "youtube पर",
        "यूट्यूब पर",
        "यूट्यूब पे",
        "youtube पे",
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
        "यूट्यूब ओपन करो",
        "youtube open karo",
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
        "हे दक्ष",
        "hey daksh",
        "दक्ष",
        "daksh",
        "please",
        "plz",
        "प्लीज़",
        "प्लीज",
        "जरा",
        "ज़रा",
        "मेरे लिए",
        "मेरे को",
        "तुमको",
        "तुम्हें",
        "तुम्हे",
        "आपको",
        "तुझे",
        "मुझे",
        "हमें",
    )

    private val TRAILING_COMMAND_PHRASES = listOf(
        "सर्च करके दिखाओ",
        "सर्च करके",
        "सर्च कर देना",
        "सर्च कर दो",
        "सर्च करको",
        "सर्च करो",
        "ढूंढ के दिखाओ",
        "ढूंढ दो",
        "ढूंढो",
        "खोज के दिखाओ",
        "खोज दो",
        "खोजो",
        "प्ले कर देना",
        "प्ले कर दो",
        "प्ले करो",
        "प्ले मत करना",
        "चला देना है",
        "चला देना",
        "चला दो",
        "चलाओ",
        "चलाव",
        "चलावा",
        "चालू कर देना है",
        "चालू कर देना",
        "चालू कर दो",
        "चालू करो",
        "बजा देना है",
        "बजा देना",
        "बजा दो",
        "बजाओ",
        "सुना देना",
        "सुना दो",
        "सुनाओ",
        "लगा देना",
        "लगा दो",
        "लगाओ",
        "ऑर्डर करो",
        "ऑर्डर कर दो",
        "बुक करो",
        "बुक कर दो",
        "खरीद दो",
        "खरीदो",
        "ओपन कर देना",
        "ओपन कर दो",
        "ओपन करो",
        "खोल देना है",
        "खोल देना",
        "खोल दो",
        "खोलिए",
        "खोलो",
        "दिखाओ",
        "दिखा दो",
        "मुझसे पूछ लेना",
        "पूछ लेना",
        "पूछना",
        "मत चलाना",
        "देना है",
        "कर देना है",
        "कर देना",
        "कर दो",
        "करो",
        "search kar dena",
        "search kar do",
        "search karke",
        "search karo",
        "play kar dena",
        "play kar do",
        "play karo",
        "chala dena",
        "chala do",
        "chala de",
        "chalao",
        "chalu kar dena",
        "chalu kar do",
        "chalu karo",
        "baja dena",
        "baja do",
        "bajao",
        "sunao",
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
        "ask me",
        "puch lena",
        "pooch lena",
        "on youtube",
        "in youtube",
        "youtube",
        "यूट्यूब",
        "सर्च",
        "प्ले",
        "ओपन",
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
        "को",
        "और",
    )

    private val ASK_CLAUSE_REGEX = Regex(
        """(?:(?:और|फिर|and|then)\s+)?(?:मुझसे\s+|हमसे\s+|मुझे\s+)?(?:पूछ\s*लेना|पूछना|बता\s*के\s*चलाना|मत\s*चलाना|प्ले\s*मत\s*करना|ask\s*me|puch\s*lena|pooch\s*lena)""",
        RegexOption.IGNORE_CASE,
    )

    private val ORDINAL_PLAY_CLAUSE_REGEX = Regex(
        """(?:(?:और|फिर|and|then)\s+)?(?:पहला|पहली|पहले|दूसरा|दूसरी|दूसरे|तीसरा|तीसरी|तीसरे|चौथा|चौथी|चौथे|first|second|third|fourth|1st|2nd|3rd|4th)\s*(?:नंबर|नम्बर|वाला|वाली|वाले|रिजल्ट|वीडियो|गाना|फिल्म|number)?\s*(?:का|की|के|वाला|वाली|वाले)?\s*(?:वीडियो|विडियो|गाना|गाने|फिल्म|मूवी|सॉन्ग|रिजल्ट|video|song|film|movie|result)?\s*(?:प्ले\s*कर\s*देना|प्ले\s*कर\s*दो|प्ले\s*करो|प्ले|चला\s*देना|चला\s*दो|चलाओ|बजा\s*देना|बजा\s*दो|बजाओ|खोल\s*दो|खोलो|लगा\s*दो|लगाओ|play(?:\s+kar\s*(?:do|dena|de|karo))?|chala\s*(?:do|dena|de)|chalao|open|click)?""",
        RegexOption.IGNORE_CASE,
    )

    private val CHANNEL_LATEST_CLAUSE_REGEX = Regex(
        """(?:चैनल\s*(?:का|की|के|पर|पे)\s*)?(?:लेटेस्ट|ताज़ा|ताजा|सबसे\s*नया)\s*(?:वीडियो|विडियो|गाना|गाने)?|(?:channel\s+(?:ka|ki|ke|latest|newest)\s*(?:video|song)?|\b(?:latest|newest|recent)\s+(?:video|song|upload)s?\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val TIME_DELAY_PREFIX_REGEX = Regex(
        """(?:आज\s*)?(?:(?:सुबह|दोपहर|शाम|रात)\s*)?(?:(?:\d+|एक|दो|तीन|चार|पांच|पाँच|छह|सात|आठ|नौ|दस|पंद्रह|बीस|तीस|चालीस|पचास|आधे|आधा)\s*(?:सेकंड|सेकंडों|सेकण्ड|सेकेंड|second|seconds|sec|secs|मिनट|मिनटों|minute|minutes|min|mins|घंटे|घंटा|घण्टे|hour|hours|hr|hrs)\s*(?:के\s*बाद|बाद|में|later)|(?:\d{1,2}(?:[:.]\d{2})?|एक|दो|तीन|चार|पांच|पाँच|छह|सात|आठ|नौ|दस|ग्यारह|बारह)\s*(?:बजे|baje)\s*(?:को|पर|पे|में)?)\s*""",
        RegexOption.IGNORE_CASE,
    )

    private val PRONOUN_AND_FILLER_REGEX = Regex(
        """(?<![\p{L}\p{M}])(?:तुमको|तुम्हें|तुम्हे|आपको|तुझे|मुझे|मेरे\s+को|हमें)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )

    private val INLINE_APP_COMMAND_REGEX = Regex(
        """(?i)(?:(?:और|फिर|and|then)\s+)?(?:\b(?:youtube\s+open|open\s+youtube|youtube\s+kholo|search\s+kar(?:\s*(?:do|dena|o))?|play\s+kar(?:\s*(?:do|dena|o))?|chala\s*(?:do|dena)|chalao|order\s+karo|book\s+karo)\b|यूट्यूब\s*(?:खोलो|पर|पे|में)|youtube\s*(?:खोलो|पर|पे|में)|यूट्यूब\s*ओपन\s*करो|ओपन\s*करो|सर्च\s*करके\s*दिखाओ|सर्च\s*करके|सर्च\s*कर\s*देना(?:\s*है)?|सर्च\s*कर\s*दो|सर्च\s*करो|प्ले\s*कर\s*देना(?:\s*है)?|प्ले\s*कर\s*दो|प्ले\s*करो|चला\s*देना(?:\s*है)?|चला\s*दो|चलाओ|बजा\s*दो|बजाओ|सुनाओ|ऑर्डर\s*करो|बुक\s*करो|ढूंढो|खोजो|खोलो)""",
    )

    private val CONNECTOR_BEFORE_MEDIA_REGEX = Regex(
        """(?<=[\p{L}\p{M}0-9])\s+(?:का|की|के|ka|ki|ke)\s+(?=(?:गाना|गाने|गीत|भजन|फिल्म|मूवी|वीडियो|विडियो|सॉन्ग|song|songs|video|videos|film|movie|bhajan)(?![\p{L}\p{M}]))""",
        RegexOption.IGNORE_CASE,
    )

    private val STANDALONE_YOUTUBE_SEARCH_REGEX = Regex(
        """(?<![\p{L}\p{M}])(?:यूट्यूब|youtube|सर्च|search|प्ले|play|चलाओ|खोलो|और\s+सर्च|और\s+प्ले)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )

    private val HAS_PLAY_VERB_REGEX = Regex(
        """(?:प्ले\s*कर\s*देना|प्ले\s*कर\s*दो|प्ले\s*करो|प्ले|चला\s*देना|चला\s*दो|चलाओ|चलाव|चलावा|चालू\s*कर\s*देना|चालू\s*कर\s*दो|चालू\s*करो|बजा\s*देना|बजा\s*दो|बजाओ|सुना\s*दो|सुनाओ|लगा\s*दो|लगाओ|\b(?:play|chalao|chalaw|chalaaw|chala\s*do|chala\s*dena|chala\s*de|chalade|bajao|baja\s*do|baja\s*de|sunao|lagao|laga\s*do)\b)""",
        RegexOption.IGNORE_CASE,
    )

    fun extractTargetOrdinalOrNull(raw: String): Int? {
        val lower = raw.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)
        return when {
            containsAny(lower, "दूसरा", "दूसरी", "दूसरे", "2nd", "second", "2 नंबर", "2 नम्बर") ||
                containsAny(latin, "doosra", "dusra", "doosri", "dusri", "second", "2nd", "2 number") -> 2
            containsAny(lower, "तीसरा", "तीसरी", "तीसरे", "3rd", "third", "3 नंबर", "3 नम्बर") ||
                containsAny(latin, "teesra", "teesri", "third", "3rd", "3 number") -> 3
            containsAny(lower, "चौथा", "चौथी", "चौथे", "4th", "fourth", "4 नंबर", "4 नम्बर") ||
                containsAny(latin, "chautha", "chauthi", "fourth", "4th", "4 number") -> 4
            containsAny(lower, "पहला", "पहली", "पहले", "1st", "first", "1 नंबर", "1 नम्बर") ||
                containsAny(latin, "pehla", "pahla", "pehli", "pahli", "first", "1st", "1 number") -> 1
            else -> null
        }
    }

    fun hasAskAfterSearchCue(raw: String): Boolean {
        val lower = raw.lowercase()
        return ASK_CLAUSE_REGEX.containsMatchIn(lower) ||
            containsAny(lower, "पूछ लेना", "मुझसे पूछ लेना", "मत चलाना", "प्ले मत करना", "ask me", "puch lena", "pooch lena")
    }

    fun parseYouTubeCommand(raw: String): ParsedYouTubeCommand {
        val normalized = LocalCommandParser.normalizeHindiSttTypos(raw.trim())
        val lower = normalized.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)

        val askCue = hasAskAfterSearchCue(normalized)
        val explicitOrdinal = extractTargetOrdinalOrNull(normalized)
        val hasLatest = containsAny(lower, "लेटेस्ट", "ताज़ा", "ताजा", "नया वीडियो", "नई वीडियो", "नए वीडियो", "सबसे नया") ||
            containsAny(latin, "latest", "newest", "recent video", "naya video", "taza video")
        val hasChannel = containsAny(lower, "चैनल") || containsAny(latin, "channel")
        val hasPlayVerb = HAS_PLAY_VERB_REGEX.containsMatchIn(lower) || HAS_PLAY_VERB_REGEX.containsMatchIn(latin)
        val preferChannelLatest = hasLatest || (hasChannel && hasPlayVerb)

        val autoPlay = !askCue && (explicitOrdinal != null || hasPlayVerb || preferChannelLatest)
        val askAfterSearch = askCue || !autoPlay
        val targetIndex = explicitOrdinal ?: 1
        val query = cleanYouTubeQuery(normalized)

        return ParsedYouTubeCommand(
            searchQuery = query,
            targetIndex = targetIndex,
            autoPlay = autoPlay,
            askAfterSearch = askAfterSearch,
            preferChannelLatest = preferChannelLatest,
        )
    }

    fun cleanYouTubeQuery(raw: String): String {
        var s = LocalCommandParser.normalizeHindiSttTypos(raw)
            .replace(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_ASK_MARKER, "")
            .replace(YT_INDEX_MARKER_REGEX, "")
            .trim()
            .trim('"', '\'', '“', '”', '।', '.', ',', '?', '!')
            .replace(Regex("\\s+"), " ")
        if (s.isEmpty()) return ""

        // 1. Strip ask clauses ("और मुझसे पूछ लेना") and ordinal play clauses ("और दूसरा नंबर का गाना प्ले कर देना")
        s = ASK_CLAUSE_REGEX.replace(s, " ")
        s = ORDINAL_PLAY_CLAUSE_REGEX.replace(s, " ")
        s = CHANNEL_LATEST_CLAUSE_REGEX.replace(s, " ")
        s = s.replace(Regex("\\s+"), " ").trim()

        // 2. Run general filler & command stripping
        s = stripCommandAndFiller(s)

        // 3. Strip any remaining standalone "यूट्यूब"/"youtube"/"सर्च"/"खोलो" tokens
        s = STANDALONE_YOUTUBE_SEARCH_REGEX.replace(s, " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 4. Run trailing/leading strip once more after inline removals
        s = stripCommandAndFiller(s)

        // 5. Collapse connector "का/की/के" right before media nouns: "खेसारी लाल का गाना" -> "खेसारी लाल गाना"
        s = CONNECTOR_BEFORE_MEDIA_REGEX.replace(s, " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '—', ',', '.', '।')

        // 6. Collapse consecutive duplicate words if STT/stripping produced e.g. "गाना गाना"
        val words = s.split(Regex("\\s+")).filter { it.isNotBlank() }
        val deduped = mutableListOf<String>()
        for (w in words) {
            if (deduped.isEmpty() || !deduped.last().equals(w, ignoreCase = true)) {
                deduped.add(w)
            }
        }
        return deduped.joinToString(" ").trim()
    }

    fun clean(raw: String): String {
        val cleaned = stripCommandAndFiller(raw)
        if (cleaned.isNotBlank()) return cleaned
        return raw
            .replace(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_ASK_MARKER, "")
            .replace(YT_INDEX_MARKER_REGEX, "")
            .trim()
    }

    private fun stripCommandAndFiller(raw: String): String {
        var s = raw
            .replace(LocalCommandParser.YOUTUBE_AUTOPLAY_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_CHANNEL_LATEST_MARKER, "")
            .replace(LocalCommandParser.YOUTUBE_ASK_MARKER, "")
            .replace(YT_INDEX_MARKER_REGEX, "")
            .trim()
            .trim('"', '\'', '“', '”', '।', '.', ',', '?', '!')
            .replace(Regex("\\s+"), " ")
        if (s.isEmpty()) return ""

        // Strip time-delay clauses, conversational pronouns, ordinal + ask clauses anywhere
        s = TIME_DELAY_PREFIX_REGEX.replace(s, " ")
        s = PRONOUN_AND_FILLER_REGEX.replace(s, " ")
        s = ASK_CLAUSE_REGEX.replace(s, " ")
        s = ORDINAL_PLAY_CLAUSE_REGEX.replace(s, " ")

        // Strip inline multi-word command clauses (with optional preceding "और"/"and")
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

        // Strip leftover leading/trailing connector words
        s = s.replace(Regex("^(और|या|फिर|वाला|वाले|वाली|की|का|के|को|and|then|for|on|in|to)\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(और|या|फिर|वाला|वाले|वाली|की|का|के|को|and|then|for|on|in|to)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '—', ',', '.', '।')

        return s
    }

    private fun containsAny(haystack: String, vararg needles: String): Boolean =
        needles.any { haystack.contains(it) }
}
