package com.daksh.assistant.actions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fast 0ms in-memory Hindi <-> English contact matcher with phonetic normalization
 * and fuzzy token matching. Zero API calls.
 */
object ContactMatcher {

    data class ContactEntry(
        val displayName: String,
        val number: String,
        val normalizedFull: String,
        val phoneticFull: String,
        val tokens: List<String>,
        val phoneticTokens: List<String>,
        val skeletonTokens: List<String>,
    )

    data class ContactMatchResult(
        val displayName: String,
        val number: String,
        val score: Float,
    )

    private const val CACHE_TTL_MS = 60_000L
    private const val MIN_REFRESH_GAP_MS = 5_000L

    @Volatile
    private var cachedContacts: List<ContactEntry> = emptyList()

    @Volatile
    private var lastCacheAtMs: Long = 0L

    fun hasReadContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * Preloads or refreshes the in-memory phone contact cache cleanly.
     */
    @Synchronized
    fun refreshCache(context: Context, force: Boolean = false) {
        if (!hasReadContactsPermission(context)) {
            cachedContacts = emptyList()
            lastCacheAtMs = 0L
            return
        }
        val now = System.currentTimeMillis()
        if (!force && cachedContacts.isNotEmpty() && (now - lastCacheAtMs) < CACHE_TTL_MS) {
            return
        }
        if (force && cachedContacts.isNotEmpty() && (now - lastCacheAtMs) < MIN_REFRESH_GAP_MS) {
            return
        }

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        val entries = mutableListOf<ContactEntry>()
        val seenKeys = HashSet<String>()

        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty().trim() else ""
                    val rawNumber = if (numCol >= 0) cursor.getString(numCol).orEmpty().trim() else ""
                    if (displayName.isBlank() || rawNumber.isBlank()) continue
                    val digitsKey = rawNumber.filter { it.isDigit() }.takeLast(10)
                    val dedupKey = "${displayName.lowercase()}|$digitsKey"
                    if (!seenKeys.add(dedupKey)) continue

                    val cleanedTokens = tokenizeCleaned(displayName)
                    val phoneticTokens = cleanedTokens.map { toPhoneticKey(it) }.filter { it.isNotEmpty() }
                    val skeletonTokens = phoneticTokens.map { toConsonantSkeleton(it) }.filter { it.isNotEmpty() }
                    val normFull = cleanedTokens.joinToString("")
                    val phoneticFull = phoneticTokens.joinToString("")

                    entries.add(
                        ContactEntry(
                            displayName = displayName,
                            number = rawNumber,
                            normalizedFull = normFull,
                            phoneticFull = phoneticFull,
                            tokens = cleanedTokens,
                            phoneticTokens = phoneticTokens,
                            skeletonTokens = skeletonTokens,
                        ),
                    )
                }
            }
            cachedContacts = entries
            lastCacheAtMs = now
        } catch (_: SecurityException) {
            // Permission revoked mid-session.
        } catch (_: Exception) {
            // Keep existing cache on transient resolver errors.
        }
    }

    /**
     * Finds the best matching contact for a Hindi, Hinglish, or English spoken name.
     */
    fun findBestMatch(
        context: Context,
        rawQuery: String,
        forceRefreshIfMiss: Boolean = true,
    ): ContactMatchResult? {
        if (!hasReadContactsPermission(context)) return null
        val cleanedQuery = stripFillerWords(rawQuery)
        if (cleanedQuery.isBlank()) return null

        refreshCache(context, force = false)
        var best = matchAgainstList(cachedContacts, rawQuery.trim(), cleanedQuery)
        if (best == null && forceRefreshIfMiss) {
            refreshCache(context, force = true)
            best = matchAgainstList(cachedContacts, rawQuery.trim(), cleanedQuery)
        }
        return best
    }

    /**
     * Returns ALL matching contacts (deduplicated by last 10 digits) sorted best-first,
     * enabling disambiguation when a spoken name matches multiple saved contacts.
     */
    fun findAllMatches(
        context: Context,
        rawQuery: String,
        maxResults: Int = 5,
        forceRefreshIfMiss: Boolean = true,
    ): List<ContactMatchResult> {
        if (!hasReadContactsPermission(context)) return emptyList()
        val cleanedQuery = stripFillerWords(rawQuery)
        if (cleanedQuery.isBlank()) return emptyList()

        refreshCache(context, force = false)
        var matches = allMatchesAgainstList(cachedContacts, rawQuery.trim(), cleanedQuery, maxResults)
        if (matches.isEmpty() && forceRefreshIfMiss) {
            refreshCache(context, force = true)
            matches = allMatchesAgainstList(cachedContacts, rawQuery.trim(), cleanedQuery, maxResults)
        }
        return matches
    }

    /**
     * Extracts a spoken/typed raw phone number (Latin or Devanagari digits, optional +country code,
     * spaces or hyphens ignored), returning null when no >=7-digit phone number is present.
     */
    fun extractRawPhoneNumber(rawInput: String): String? {
        if (rawInput.isBlank()) return null
        val mapped = buildString(rawInput.length) {
            for (ch in rawInput) {
                when (ch) {
                    in '०'..'९' -> append(('0'.code + (ch - '०')).toChar())
                    else -> append(ch)
                }
            }
        }
        val match = Regex("""(?<!\d)(\+?\d[\d\s\-()]{5,18}\d)(?!\d)""").find(mapped) ?: return null
        val hasPlus = match.value.trimStart().startsWith('+')
        val digits = match.value.filter { it.isDigit() }
        if (digits.length < 7 || digits.length > 15) return null
        return if (hasPlus) "+$digits" else digits
    }

    /**
     * Removes noisy Hindi/Hinglish search fillers ("नाम से", "व्यक्ति को", "खोजो", "जी", "को", "भाई")
     * while preserving real contact words (like "प्रिंस ब्रो", "अंकुश राज", "पापा", "भैया", "मम्मी").
     */
    fun stripFillerWords(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""

        val fillerPhrases = listOf(
            "नाम से", "नाम का", "नाम की", "नाम के", "व्यक्ति को", "व्यक्ति का", "व्यक्ति",
            "सर्च करो", "खोजो", "ढूंढो", "नंबर", "फ़ोन", "फोन", "व्हाट्सएप", "व्हाट्सऐप",
            "वाट्सएप", "मैसेज", "मेसेज", "भेजो", "भेज दो", "करो", "कर दो", "लगाओ", "लगा दो",
            "बोलो", "बोलना", "प्लीज", "प्लीज़", "कृपया", "जरा", "मेरे", "मेरा", "को", "से",
            "का", "की", "के", "पर", "पे", "जी", "भाई", "बॉस", "सर",
            "naam se", "naam ka", "naam ki", "vyakti ko", "vyakti", "khojo", "dhundo",
            "search", "find", "contact", "number", "phone", "please", "ji", "ko", "se",
            "bhai", "boss", "sir", "call", "message", "msg",
        ).sortedByDescending { it.length }

        for (phrase in fillerPhrases) {
            val pattern = Regex(
                """(?<![\p{L}\p{M}])${Regex.escape(phrase)}(?![\p{L}\p{M}])""",
                RegexOption.IGNORE_CASE,
            )
            text = pattern.replace(text, " ")
        }
        return text
            .replace(Regex("[.,!?;:'\"|।()\\-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Devanagari-to-Latin transliteration tailored for Indian contact names.
     */
    fun transliterateNameDevanagariToLatin(input: String): String {
        var text = input.trim().lowercase()
        if (text.isEmpty()) return ""

        // Exact common Hindi kinship / title name mappings before char-by-char fallback
        for ((hi, en) in KNOWN_NAME_REPLACEMENTS) {
            if (text.contains(hi)) {
                text = text.replace(hi, " $en ")
            }
        }

        val out = StringBuilder(text.length * 2)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val consonant = DEVANAGARI_CONSONANTS[ch]
            if (consonant != null) {
                out.append(consonant)
                val next = text.getOrNull(i + 1)
                when {
                    next == '\u094D' -> {
                        // Virama / halant suppresses inherent vowel
                        i += 1
                    }
                    next != null && DEVANAGARI_MATRAS.containsKey(next) -> {
                        out.append(DEVANAGARI_MATRAS[next])
                        i += 1
                    }
                    next != null && (next == 'ं' || next == 'ँ') -> {
                        // Inherent 'a' + nasal 'n' (e.g. अंकुश -> ankush)
                        out.append("an")
                        i += 1
                    }
                    next != null && (next.isWhitespace() || !DEVANAGARI_CONSONANTS.containsKey(next)) -> {
                        // End of word consonant omits schwa in Hindi names (राज -> raj, नमन -> naman)
                    }
                    else -> {
                        out.append('a')
                    }
                }
            } else {
                val mapped = DEVANAGARI_VOWELS_AND_SIGNS[ch] ?: DEVANAGARI_MATRAS[ch]
                if (mapped != null) {
                    out.append(mapped)
                } else {
                    out.append(ch)
                }
            }
            i += 1
        }
        return out.toString()
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Folds Hindi/English spelling variants to a common phonetic key:
     * "prince" -> "prins", "प्रिंस" -> "prins", "mummy" -> "mumi", "ankush" -> "ankus"
     */
    fun toPhoneticKey(token: String): String {
        var t = transliterateNameDevanagariToLatin(token)
            .lowercase()
            .replace(Regex("[^a-z0-9]"), "")
        if (t.isEmpty()) return ""

        // Map kinship synonyms onto canonical roots
        t = SYNONYM_CANONICAL[t] ?: t

        t = t
            .replace("sch", "sh")
            .replace("tch", "ch")
            .replace("ce", "se")
            .replace("ci", "si")
            .replace("cy", "si")
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("q", "k")
            .replace("w", "v")
            .replace("z", "s")
            .replace("sh", "s")
            .replace("bh", "bh")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("rh", "r")
            .replace("ee", "i")
            .replace("ea", "i")
            .replace("oo", "u")
            .replace("ou", "u")
            .replace("aa", "a")
            .replace("ai", "e")
            .replace("ay", "e")
            .replace("au", "o")
            .replace("y", "i")
            .replace("c", "k")
            .replace(Regex("(.)\\1+"), "$1")
            .replace(Regex("e$"), "")
            .trim()

        return t
    }

    private fun toConsonantSkeleton(phonetic: String): String {
        if (phonetic.length <= 2) return phonetic
        val first = phonetic.first()
        val rest = phonetic.drop(1).replace(Regex("[aeiou]"), "")
        return (first + rest).replace(Regex("(.)\\1+"), "$1")
    }

    private fun tokenizeCleaned(raw: String): List<String> {
        val cleaned = stripFillerWords(raw)
        val source = if (cleaned.isNotBlank()) cleaned else raw
        val latin = transliterateNameDevanagariToLatin(source)
        return latin
            .lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotBlank() }
    }

    private fun matchAgainstList(
        entries: List<ContactEntry>,
        rawQuery: String,
        cleanedQuery: String,
    ): ContactMatchResult? {
        if (entries.isEmpty()) return null

        val rawLower = rawQuery.lowercase()
        val cleanedLower = cleanedQuery.lowercase()
        val queryTokens = tokenizeCleaned(cleanedQuery).ifEmpty { tokenizeCleaned(rawQuery) }
        val queryPhoneticTokens = queryTokens.map { toPhoneticKey(it) }.filter { it.isNotEmpty() }
        val querySkeletonTokens = queryPhoneticTokens.map { toConsonantSkeleton(it) }.filter { it.isNotEmpty() }
        if (queryPhoneticTokens.isEmpty()) return null

        val queryNormFull = queryTokens.joinToString("")
        val queryPhoneticFull = queryPhoneticTokens.joinToString("")

        var bestResult: ContactMatchResult? = null
        for (entry in entries) {
            val score = scoreEntry(
                entry = entry,
                rawLower = rawLower,
                cleanedLower = cleanedLower,
                queryNormFull = queryNormFull,
                queryPhoneticFull = queryPhoneticFull,
                queryPhoneticTokens = queryPhoneticTokens,
                querySkeletonTokens = querySkeletonTokens,
            )
            if (score >= MIN_MATCH_SCORE && (bestResult == null || score > bestResult.score)) {
                bestResult = ContactMatchResult(
                    displayName = entry.displayName,
                    number = entry.number,
                    score = score,
                )
            }
        }
        return bestResult
    }

    private fun allMatchesAgainstList(
        entries: List<ContactEntry>,
        rawQuery: String,
        cleanedQuery: String,
        maxResults: Int,
    ): List<ContactMatchResult> {
        if (entries.isEmpty()) return emptyList()

        val rawLower = rawQuery.lowercase()
        val cleanedLower = cleanedQuery.lowercase()
        val queryTokens = tokenizeCleaned(cleanedQuery).ifEmpty { tokenizeCleaned(rawQuery) }
        val queryPhoneticTokens = queryTokens.map { toPhoneticKey(it) }.filter { it.isNotEmpty() }
        val querySkeletonTokens = queryPhoneticTokens.map { toConsonantSkeleton(it) }.filter { it.isNotEmpty() }
        if (queryPhoneticTokens.isEmpty()) return emptyList()

        val queryNormFull = queryTokens.joinToString("")
        val queryPhoneticFull = queryPhoneticTokens.joinToString("")

        val bestByDigits = LinkedHashMap<String, ContactMatchResult>()
        for (entry in entries) {
            val score = scoreEntry(
                entry = entry,
                rawLower = rawLower,
                cleanedLower = cleanedLower,
                queryNormFull = queryNormFull,
                queryPhoneticFull = queryPhoneticFull,
                queryPhoneticTokens = queryPhoneticTokens,
                querySkeletonTokens = querySkeletonTokens,
            )
            if (score >= MIN_MATCH_SCORE) {
                val digitsKey = entry.number.filter { it.isDigit() }.takeLast(10).ifBlank { entry.displayName.lowercase() }
                val existing = bestByDigits[digitsKey]
                if (existing == null || score > existing.score) {
                    bestByDigits[digitsKey] = ContactMatchResult(
                        displayName = entry.displayName,
                        number = entry.number,
                        score = score,
                    )
                }
            }
        }
        return bestByDigits.values
            .sortedByDescending { it.score }
            .take(maxResults.coerceIn(1, 10))
    }

    fun scoreCandidate(rawQuery: String, displayName: String): Float {
        val trimmedQuery = rawQuery.trim()
        val trimmedName = displayName.trim()
        if (trimmedQuery.isEmpty() || trimmedName.isEmpty()) return 0f
        val cleanedQuery = stripFillerWords(trimmedQuery).ifBlank { trimmedQuery }
        val queryTokens = tokenizeCleaned(cleanedQuery).ifEmpty { tokenizeCleaned(trimmedQuery) }
        val queryPhoneticTokens = queryTokens.map { toPhoneticKey(it) }.filter { it.isNotEmpty() }
        val querySkeletonTokens = queryPhoneticTokens.map { toConsonantSkeleton(it) }.filter { it.isNotEmpty() }
        if (queryPhoneticTokens.isEmpty()) return 0f

        val nameTokens = tokenizeCleaned(trimmedName)
        val namePhoneticTokens = nameTokens.map { toPhoneticKey(it) }.filter { it.isNotEmpty() }
        val nameSkeletonTokens = namePhoneticTokens.map { toConsonantSkeleton(it) }.filter { it.isNotEmpty() }
        val entry = ContactEntry(
            displayName = trimmedName,
            number = "",
            normalizedFull = nameTokens.joinToString(""),
            phoneticFull = namePhoneticTokens.joinToString(""),
            tokens = nameTokens,
            phoneticTokens = namePhoneticTokens,
            skeletonTokens = nameSkeletonTokens,
        )
        return scoreEntry(
            entry = entry,
            rawLower = trimmedQuery.lowercase(),
            cleanedLower = cleanedQuery.lowercase(),
            queryNormFull = queryTokens.joinToString(""),
            queryPhoneticFull = queryPhoneticTokens.joinToString(""),
            queryPhoneticTokens = queryPhoneticTokens,
            querySkeletonTokens = querySkeletonTokens,
        )
    }

    private fun scoreEntry(
        entry: ContactEntry,
        rawLower: String,
        cleanedLower: String,
        queryNormFull: String,
        queryPhoneticFull: String,
        queryPhoneticTokens: List<String>,
        querySkeletonTokens: List<String>,
    ): Float {
        val entryLower = entry.displayName.lowercase()

        // 1. Exact display name match
        if (entryLower == rawLower || entryLower == cleanedLower) return 1.0f

        // 2. Exact normalized or phonetic full match
        if (queryNormFull.isNotEmpty() && entry.normalizedFull == queryNormFull) return 0.98f
        if (queryPhoneticFull.isNotEmpty() && entry.phoneticFull == queryPhoneticFull) return 0.96f

        // 3. Full substring phonetic match (e.g., "पापा जी" -> "papa" inside "Papa Ji" or vice versa)
        if (queryPhoneticFull.length >= 3 && entry.phoneticFull.isNotEmpty()) {
            if (entry.phoneticFull.contains(queryPhoneticFull) ||
                queryPhoneticFull.contains(entry.phoneticFull)
            ) {
                val ratio = min(entry.phoneticFull.length, queryPhoneticFull.length).toFloat() /
                    max(entry.phoneticFull.length, queryPhoneticFull.length).toFloat()
                return (0.76f + 0.18f * ratio).coerceAtMost(0.94f)
            }
        }

        // 4. Multi-token fuzzy phonetic & consonant-skeleton matching
        if (entry.phoneticTokens.isEmpty()) return 0f

        var totalBest = 0f
        var strongTokenMatches = 0
        for ((idx, qTok) in queryPhoneticTokens.withIndex()) {
            val qSkel = querySkeletonTokens.getOrNull(idx).orEmpty()
            var bestTokenScore = 0f
            for ((eIdx, eTok) in entry.phoneticTokens.withIndex()) {
                val eSkel = entry.skeletonTokens.getOrNull(eIdx).orEmpty()
                val tokenScore = when {
                    qTok == eTok -> 1.0f
                    qTok.length >= 3 && eTok.length >= 3 && (eTok.contains(qTok) || qTok.contains(eTok)) -> 0.88f
                    qSkel.length >= 2 && qSkel == eSkel -> 0.86f
                    else -> {
                        val lev = similarity(qTok, eTok)
                        val skelLev = if (qSkel.length >= 2 && eSkel.length >= 2) {
                            similarity(qSkel, eSkel) * 0.92f
                        } else {
                            0f
                        }
                        max(lev, skelLev)
                    }
                }
                if (tokenScore > bestTokenScore) bestTokenScore = tokenScore
            }
            if (bestTokenScore >= 0.72f) strongTokenMatches += 1
            totalBest += bestTokenScore
        }

        if (strongTokenMatches == 0) return 0f
        val avgQueryCoverage = totalBest / queryPhoneticTokens.size.toFloat()
        val matchRatio = strongTokenMatches.toFloat() / queryPhoneticTokens.size.toFloat()

        // Single-token query must have a strong match (>= 0.78) to avoid wrong contact sends
        if (queryPhoneticTokens.size == 1 && totalBest < 0.78f) return 0f

        // Multi-token query: boost when all query tokens match contact tokens
        val combined = avgQueryCoverage * 0.70f + matchRatio * 0.25f
        val extraTokenPenalty = if (entry.phoneticTokens.size > queryPhoneticTokens.size) {
            0.03f * (entry.phoneticTokens.size - queryPhoneticTokens.size).coerceAtMost(3)
        } else {
            0f
        }
        return (combined - extraTokenPenalty).coerceIn(0f, 0.95f)
    }

    private fun similarity(a: String, b: String): Float {
        if (a == b) return 1.0f
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0f
        val dist = levenshtein(a, b)
        return (1f - dist.toFloat() / maxLen.toFloat()).coerceIn(0f, 1f)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost,
                )
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }

    private const val MIN_MATCH_SCORE = 0.72f

    private val KNOWN_NAME_REPLACEMENTS: List<Pair<String, String>> = listOf(
        "प्रिंस ब्रो" to "prince bro",
        "अंकुश राज" to "ankush raj",
        "प्रिंस" to "prince",
        "अंकुश" to "ankush",
        "ब्रो" to "bro",
        "ब्रदर" to "brother",
        "पापाजी" to "papa ji",
        "पापा जी" to "papa ji",
        "पापा" to "papa",
        "मम्मीजी" to "mummy ji",
        "मम्मी" to "mummy",
        "ममी" to "mummy",
        "मम्मा" to "mumma",
        "भैयाजी" to "bhaiya ji",
        "भैया" to "bhaiya",
        "भईया" to "bhaiya",
        "दीदीजी" to "didi ji",
        "दीदी" to "didi",
        "चाचा" to "chacha",
        "चाची" to "chachi",
        "मामा" to "mama",
        "मामी" to "mami",
        "दादा" to "dada",
        "दादी" to "dadi",
        "नाना" to "nana",
        "नानी" to "nani",
        "भाभी" to "bhabhi",
        "दोस्त" to "dost",
        "फूफा" to "fufa",
        "बुआ" to "bua",
        "राज" to "raj",
        "अमित" to "amit",
        "रोहित" to "rohit",
        "राहुल" to "rahul",
        "अक्षय" to "akshay",
        "विशाल" to "vishal",
        "विकास" to "vikas",
        "विकी" to "vicky",
        "सोनू" to "sonu",
        "मोनू" to "monu",
        "गोलू" to "golu",
        "राजू" to "raju",
        "पंकज" to "pankaj",
        "दीपक" to "deepak",
        "सूरज" to "suraj",
        "अरविंद" to "arvind",
        "मनीष" to "manish",
        "संदीप" to "sandeep",
        "प्रदीप" to "pradeep",
        "संजय" to "sanjay",
        "अजय" to "ajay",
        "विजय" to "vijay",
        "रवि" to "ravi",
        "सनी" to "sunny",
        "सुमित" to "sumit",
        "नितिन" to "nitin",
        "सचिन" to "sachin",
        "गौरव" to "gaurav",
        "सौरभ" to "saurabh",
        "अभिषेक" to "abhishek",
        "आकाश" to "akash",
        "आयुष" to "ayush",
        "शिवम" to "shivam",
        "शुभम" to "shubham",
        "आदित्य" to "aditya",
        "अर्जुन" to "arjun",
        "करण" to "karan",
        "कृष्णा" to "krishna",
        "श्याम" to "shyam",
        "राम" to "ram",
        "सीता" to "sita",
        "प्रिया" to "priya",
        "पूजा" to "pooja",
        "नेहा" to "neha",
        "अंजली" to "anjali",
        "काजल" to "kajal",
        "पूनम" to "poonam",
        "रानी" to "rani",
    ).sortedByDescending { it.first.length }

    private val SYNONYM_CANONICAL: Map<String, String> = mapOf(
        "dad" to "papa",
        "daddy" to "papa",
        "father" to "papa",
        "papaji" to "papa",
        "mom" to "mummy",
        "mommy" to "mummy",
        "mumma" to "mummy",
        "mother" to "mummy",
        "mami" to "mami",
        "bhaiyya" to "bhaiya",
        "bhaya" to "bhaiya",
        "bhayya" to "bhaiya",
        "bro" to "bro",
        "brother" to "bro",
        "sis" to "didi",
        "sister" to "didi",
    )

    private val DEVANAGARI_CONSONANTS: Map<Char, String> = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "f", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        'क़' to "k", 'ख़' to "kh", 'ग़' to "g", 'ज़' to "z", 'ड़' to "r", 'ढ़' to "rh", 'फ़' to "f",
    )

    private val DEVANAGARI_MATRAS: Map<Char, String> = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ृ' to "ri",
        'ॅ' to "e", 'ॉ' to "o",
    )

    private val DEVANAGARI_VOWELS_AND_SIGNS: Map<Char, String> = mapOf(
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri",
        'ं' to "n", 'ँ' to "n", 'ः' to "h", '्' to "", '़' to "",
        '०' to "0", '१' to "1", '२' to "2", '३' to "3", '४' to "4",
        '५' to "5", '६' to "6", '७' to "7", '८' to "8", '९' to "9",
    )
}
