package com.daksh.assistant.memory

import android.content.Context
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.data.db.DakshDatabase
import com.daksh.assistant.data.db.UserMemoryFact
import com.daksh.assistant.notifications.NotificationRadarStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Lightweight, privacy-safe automatic user-fact memory backed by Room (`user_memory_facts`).
 *
 * - All Room queries/writes execute on [Dispatchers.IO] — zero Main-thread SQLite.
 * - Maintains an in-memory [cachedPromptBlock] so Gemini prompt builders can read user context
 *   synchronously without blocking.
 * - Strictly blocks saving passwords, OTPs, UPI PINs, bank/card/CVV/Aadhaar/PAN details.
 */
object AutoMemoryManager {

    private const val MAX_PROMPT_FACTS = 12
    private const val MAX_PROMPT_CHARS = 700

    private val _factsFlow = MutableStateFlow<List<UserMemoryFact>>(emptyList())
    val factsFlow: StateFlow<List<UserMemoryFact>> = _factsFlow.asStateFlow()

    @Volatile
    private var cachedPromptBlock: String = ""

    @Volatile
    private var warmedUp = false

    private val SECRET_GUARD_REGEX = Regex(
        """(\b(?:otp|pin|upi|cvv|mpin|tpin|password|passcode|ifsc|aadhaar|aadhar|pan\s*card|debit\s*card|credit\s*card|bank\s*account|account\s*(?:no|number)|secret\s*key|api\s*key)\b|ओटीपी|पिन|पासवर्ड|यूपीआई|आधार|बैंक\s*(?:खाता|अकाउंट))""",
        RegexOption.IGNORE_CASE,
    )

    private val DIGIT_SECRET_REGEX = Regex("""\b\d{4,16}\b""")

    private val NAME_PATTERNS = listOf(
        Regex("""(?:my\s+name\s+is|call\s+me|i\s+am)\s+([A-Za-z][A-Za-z\s]{1,28})""", RegexOption.IGNORE_CASE),
        Regex("""(?:मेरा\s+नाम|मुझे)\s+([^\n,.!?।]{2,30}?)\s+(?:है|कहते|बोलते|कहो)"""),
        Regex("""(?:mera\s+naam|mera\s+name)\s+([A-Za-z][A-Za-z\s]{1,28}?)(?:\s+hai|\s*$)""", RegexOption.IGNORE_CASE),
    )

    private val EDUCATION_PATTERNS = listOf(
        Regex("""\b(?:i\s*(?:am|'m)\s+in|studying\s+in|class|grade)\s+((?:class|grade)?\s*(?:\d{1,2}(?:st|nd|rd|th)?|b\.?tech|m\.?tech|b\.?sc|m\.?sc|bca|mca|ba|ma|bcom|mbbs|diploma)[^\n,.!?]{0,28})""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:preparing\s+for|targeting|exam\s+goal|goal\s+is)\s+([^\n,.!?]{2,45})""", RegexOption.IGNORE_CASE),
        Regex("""(?:मैं|मेरा)\s+((?:क्लास|कक्षा)\s*\d{1,2}[^\n,.!?।]{0,25}|(?:JEE|NEET|UPSC|SSC|GATE|CUET|B\.?Tech|10th|12th)[^\n,.!?।]{0,30})\s*(?:में|की\s*तैयारी|पढ़)""", RegexOption.IGNORE_CASE),
        Regex("""(?:main|mai)\s+(?:class\s*)?(\d{1,2}(?:th)?|10th|12th|btech|jee|neet|upsc|ssc)\s*(?:mein|me|ki\s+taiyari)""", RegexOption.IGNORE_CASE),
    )

    private val SUBJECT_PREF_PATTERNS = listOf(
        Regex("""\b(?:my\s+favorite\s+(?:subject|topic|language|coding\s+language)\s+is|i\s+(?:really\s+)?like|i\s+prefer|i\s+love)\s+([^\n,.!?]{2,55})""", RegexOption.IGNORE_CASE),
        Regex("""(?:मेरा\s+(?:पसंदीदा|फेवरेट)\s+(?:विषय|सब्जेक्ट|भाषा)|मुझे)\s+([^\n,.!?।]{2,50}?)\s+(?:पसंद\s+है|अच्छा\s+लगता)"""),
        Regex("""(?:mujhe|mera\s+favorite)\s+([^\n,.!?]{2,48}?)\s+(?:pasand\s+hai|subject\s+hai)""", RegexOption.IGNORE_CASE),
    )

    private val PROJECT_PATTERNS = listOf(
        Regex("""\b(?:working\s+on|building|developing|making)\s+(?:an?\s+|my\s+)?([^\n,.!?]{3,60}?(?:app|project|website|bot|system|model|assistant))""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:my\s+(?:current\s+)?project\s+is)\s+([^\n,.!?]{3,60})""", RegexOption.IGNORE_CASE),
        Regex("""(?:मैं|मेरा)\s+([^\n,.!?।]{3,55}?(?:प्रोजेक्ट|ऐप|वेबसाइट|मॉडल))\s+(?:बना\s+रहा|पर\s+काम)"""),
    )

    private val RELATION_PATTERNS = listOf(
        Regex("""\bmy\s+(sister|brother|mom|mother|dad|father|friend|best\s+friend|wife|husband|cousin)'?s?\s+name\s+is\s+([A-Za-z][A-Za-z\s]{1,28})""", RegexOption.IGNORE_CASE),
        Regex("""(?:मेरी|मेरे)\s+(बहन|भाई|मम्मी|माँ|पापा|दोस्त)\s+का\s+नाम\s+([^\n,.!?।]{2,28}?)\s*(?:है|$)"""),
    )

    private val EXPLICIT_REMEMBER_PATTERNS = listOf(
        Regex("""^(?:please\s+)?(?:remember\s+that|note\s+that|keep\s+in\s+mind\s+that)\s+(.{4,120})""", RegexOption.IGNORE_CASE),
        Regex("""^(?:कृपया\s+)?(?:याद\s+रखना\s+कि|याद\s+रखो\s+कि)\s+(.{4,120})"""),
    )

    suspend fun warmUpIo(context: Context) {
        if (warmedUp) return
        reloadFromDbIo(context)
    }

    suspend fun reloadFromDbIo(context: Context): List<UserMemoryFact> = withContext(Dispatchers.IO) {
        val list = runCatching {
            DakshDatabase.getInstance(context.applicationContext).userMemoryDao().getAllFacts()
        }.getOrDefault(emptyList())
        _factsFlow.value = list
        cachedPromptBlock = buildPromptBlock(list)
        warmedUp = true
        list
    }

    fun getPromptContextBlock(): String = cachedPromptBlock

    suspend fun extractAndSaveFromUserTextIo(context: Context, rawUserText: String) = withContext(Dispatchers.IO) {
        val text = rawUserText.trim()
        if (text.length < 6) return@withContext
        if (isSensitiveOrUnsafe(text)) return@withContext

        val extracted = mutableListOf<Triple<String, String, String>>() // key, category, factText

        // 1. User Name
        for (regex in NAME_PATTERNS) {
            val m = regex.find(text) ?: continue
            val name = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (isCleanFactValue(name, maxWords = 3) && !looksLikeCommandOrQuestion(name)) {
                extracted += Triple("user_name", "Identity", "User's name is $name")
                break
            }
        }

        // 2. Education / Exam goal
        for (regex in EDUCATION_PATTERNS) {
            val m = regex.find(text) ?: continue
            val edu = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (isCleanFactValue(edu, maxWords = 8)) {
                extracted += Triple("education_goal", "Study", "Education / Study goal: $edu")
                break
            }
        }

        // 3. Subjects / Preferences
        for (regex in SUBJECT_PREF_PATTERNS) {
            val m = regex.find(text) ?: continue
            val pref = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (isCleanFactValue(pref, maxWords = 8) && !looksLikeAppControlPhrase(pref)) {
                val key = "pref_${abs(pref.lowercase().hashCode())}"
                extracted += Triple(key, "Preference", "Likes / prefers: $pref")
                break
            }
        }

        // 4. Ongoing Project
        for (regex in PROJECT_PATTERNS) {
            val m = regex.find(text) ?: continue
            val proj = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (isCleanFactValue(proj, maxWords = 10)) {
                extracted += Triple("active_project", "Project", "Working on: $proj")
                break
            }
        }

        // 5. Family / Friend names
        for (regex in RELATION_PATTERNS) {
            val m = regex.find(text) ?: continue
            val role = m.groupValues[1].trim().lowercase()
            val person = m.groupValues[2].trim().replace(Regex("\\s+"), " ")
            if (isCleanFactValue(person, maxWords = 4)) {
                extracted += Triple("relation_$role", "People", "User's $role is named $person")
                break
            }
        }

        // 6. Explicit "remember that..." statements
        for (regex in EXPLICIT_REMEMBER_PATTERNS) {
            val m = regex.find(text) ?: continue
            val fact = m.groupValues[1].trim().replace(Regex("\\s+"), " ").take(120)
            if (isCleanFactValue(fact, maxWords = 18) && !isSensitiveOrUnsafe(fact)) {
                val key = "note_${abs(fact.lowercase().hashCode())}"
                extracted += Triple(key, "Memory", fact)
                break
            }
        }

        if (extracted.isEmpty()) return@withContext

        val dao = DakshDatabase.getInstance(context.applicationContext).userMemoryDao()
        val now = System.currentTimeMillis()
        for ((key, category, factText) in extracted) {
            if (isSensitiveOrUnsafe(factText)) continue
            runCatching {
                dao.upsertFact(
                    UserMemoryFact(
                        factKey = key,
                        category = category,
                        factText = factText.take(140),
                        updatedAt = now,
                    ),
                )
            }
        }
        reloadFromDbIo(context)
    }

    suspend fun deleteFactIo(context: Context, id: Long) = withContext(Dispatchers.IO) {
        runCatching {
            DakshDatabase.getInstance(context.applicationContext).userMemoryDao().deleteFactById(id)
        }
        reloadFromDbIo(context)
    }

    suspend fun clearAllFactsIo(context: Context) = withContext(Dispatchers.IO) {
        runCatching {
            DakshDatabase.getInstance(context.applicationContext).userMemoryDao().clearAllFacts()
        }
        reloadFromDbIo(context)
    }

    private fun isSensitiveOrUnsafe(text: String): Boolean {
        if (DakshAccessibilityService.isUnsafeUserGoal(text) != null) return true
        if (NotificationRadarStore.isSensitiveMessage(text)) return true
        if (SECRET_GUARD_REGEX.containsMatchIn(text)) return true
        if (DIGIT_SECRET_REGEX.containsMatchIn(text) &&
            Regex("""(?:pin|otp|code|password|card|account|upi|cvv)""", RegexOption.IGNORE_CASE).containsMatchIn(text)
        ) {
            return true
        }
        return false
    }

    private fun isCleanFactValue(value: String, maxWords: Int): Boolean {
        if (value.length < 2 || value.length > 120) return false
        if (value.contains("?") || value.contains("http://") || value.contains("https://")) return false
        val words = value.split(Regex("\\s+")).filter { it.isNotBlank() }
        return words.size in 1..maxWords
    }

    private fun looksLikeCommandOrQuestion(value: String): Boolean {
        val lower = value.lowercase()
        return lower in setOf(
            "daksh", "jarvis", "fine", "good", "ready", "here", "back", "done",
            "asking", "looking", "trying", "going", "playing", "opening",
        )
    }

    private fun looksLikeAppControlPhrase(value: String): Boolean {
        val lower = value.lowercase()
        return lower.contains("open ") || lower.contains("scroll") || lower.contains("youtube") ||
            lower.contains("whatsapp") || lower.contains("kholo") || lower.contains("bhejo")
    }

    private fun buildPromptBlock(facts: List<UserMemoryFact>): String {
        if (facts.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("USER MEMORY (remembered facts — use naturally when helpful, do not recite unprompted):\n")
        var count = 0
        for (fact in facts) {
            if (count >= MAX_PROMPT_FACTS) break
            val line = "- ${fact.factText}\n"
            if (sb.length + line.length > MAX_PROMPT_CHARS) break
            sb.append(line)
            count += 1
        }
        return sb.toString().trim()
    }
}
