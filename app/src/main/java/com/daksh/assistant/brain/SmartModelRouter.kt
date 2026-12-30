package com.daksh.assistant.brain

import com.daksh.assistant.data.GeminiModels

/**
 * Local zero-API smart model router. Classifies each request instantaneously
 * on-device before any network call and produces an ordered free-tier fallback
 * chain so HTTP 429/503 errors step down silently without crashing or speaking
 * raw error codes / model IDs.
 */
object SmartModelRouter {

    enum class RouteKind {
        TASK_STEP,
        BUTTON_PICK,
        QUERY_CLEAN,
        NOTIFICATION_REPLY,
        CHAT_QA,
        VISION,
    }

    /**
     * Ordered dual-brain model chain:
     * - Layer 2 (Gemma 14,400 RPD for tiny text ONLY): QUERY_CLEAN & NOTIFICATION_REPLY
     *   try Gemma first -> fallback to Gemini Fast Chain.
     * - Layer 3 (Gemini Fast Chain): TASK_STEP & BUTTON_PICK use strictly
     *   gemini-3.5-flash-lite -> gemini-3.1-flash-lite -> gemini-3.8-flash -> gemini-helium
     *   (NEVER sends screenshots or complex planning to Gemma).
     */
    fun planTaskModels(
        savedModel: String,
        kind: RouteKind = RouteKind.TASK_STEP,
        escalationLevel: Int = 0,
        strictHighQuota: Boolean = false,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = strictHighQuota || trimmed.isEmpty() || trimmed == GeminiModels.AUTO

        // Always use the fast Gemini chain for task planning, button picking, and helpers (never Gemma-26B).
        if (!isAuto && trimmed in GeminiModels.supported && trimmed !in GEMMA_BACKUP_TAIL) {
            ordered.add(trimmed)
        } else {
            when {
                escalationLevel <= 0 -> {
                    ordered.add(GeminiModels.FLASH_LITE)
                    ordered.add(GeminiModels.FLASH_31)
                    ordered.add(GeminiModels.FLASH_38)
                    ordered.add(GeminiModels.HELIUM)
                }
                escalationLevel == 1 -> {
                    ordered.add(GeminiModels.FLASH_31)
                    ordered.add(GeminiModels.FLASH_38)
                    ordered.add(GeminiModels.HELIUM)
                    ordered.add(GeminiModels.FLASH_LITE)
                }
                else -> {
                    ordered.add(GeminiModels.FLASH_38)
                    ordered.add(GeminiModels.FLASH_31)
                    ordered.add(GeminiModels.HELIUM)
                    ordered.add(GeminiModels.FLASH_LITE)
                }
            }
        }

        // Layer 3 Gemini Fast Chain ONLY (never send complex planning or screenshots to Gemma)
        ordered.addAll(AUTO_PRIORITY_CHAIN)
        return ordered.toList()
    }

    /**
     * Layer 2 tiny-text-only chain for simple intent classification & quick 1-line banter.
     * NEVER use when screenshots, long chat history, coding, study formulas, or complex planning are involved.
     */
    fun planTinyIntentModels(
        savedModel: String,
        @Suppress("UNUSED_PARAMETER") hasScreenHint: Boolean,
        @Suppress("UNUSED_PARAMETER") userText: String,
    ): List<String> {
        // Never switch to slow Gemma-26B for intent/task routing; stick strictly to fast Gemini chain.
        return planTaskModels(savedModel = savedModel, kind = RouteKind.TASK_STEP, escalationLevel = 0)
    }

    /**
     * Layer 3 chat routing:
     * - Google Search (live info) queries ALWAYS use the unified chain
     *   gemini-3.5-flash-lite -> gemini-3.1-flash-lite -> gemini-3.8-flash -> gemini-helium
     *   (never switching directly to gemini-helium and never using Gemma).
     * - Image, coding, study formulas, or detailed chat ->
     *   strictly Gemini Fast Chain, NEVER Gemma.
     * - Casual short banter only -> may fall back to Gemma if all 4 Gemini models fail.
     */
    fun planChatModels(
        savedModel: String,
        userText: String,
        hasImage: Boolean = false,
        forceDetailedChat: Boolean = false,
        enableGoogleSearch: Boolean = false,
    ): List<String> {
        val searchRequired = enableGoogleSearch || SearchNeedClassifier.needsGoogleSearch(userText)
        if (searchRequired) {
            return AUTO_PRIORITY_CHAIN
        }

        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = trimmed.isEmpty() || trimmed == GeminiModels.AUTO
        val lower = userText.trim().lowercase()
        val isHeavyOrStudy = hasImage ||
            HEAVY_KEYWORDS.any { lower.contains(it) } ||
            STUDY_OR_SEARCH_KEYWORDS.any { lower.contains(it) }

        if (!isAuto && trimmed in GeminiModels.supported && !(isHeavyOrStudy && trimmed in GEMMA_BACKUP_TAIL)) {
            ordered.add(trimmed)
        } else {
            val primary = classifyChatPrimaryModel(userText, hasImage, forceDetailedChat)
            ordered.add(primary)
        }

        ordered.addAll(AUTO_PRIORITY_CHAIN)
        // Last-resort Gemma fallback ONLY for tiny non-study/non-coding/non-search/non-image chat
        if (!isHeavyOrStudy && !forceDetailedChat && userText.length <= 160) {
            ordered.addAll(GEMMA_BACKUP_TAIL)
        }
        return ordered.toList()
    }

    /**
     * Vision / screenshots ALWAYS use Layer 3 Gemini Fast Chain (NEVER Gemma).
     */
    fun planVisionModels(savedModel: String): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = trimmed.isEmpty() || trimmed == GeminiModels.AUTO
        if (!isAuto && trimmed in GeminiModels.supported && trimmed !in GEMMA_BACKUP_TAIL) {
            ordered.add(trimmed)
        } else {
            ordered.add(GeminiModels.FLASH_38)
        }
        ordered.addAll(AUTO_PRIORITY_CHAIN)
        return ordered.toList()
    }

    fun isCasualGreeting(userText: String): Boolean {
        val cleaned = userText.trim()
        if (cleaned.isEmpty()) return false
        val lower = cleaned.lowercase()
        if (STUDY_OR_SEARCH_KEYWORDS.any { lower.contains(it) }) return false
        if (HEAVY_KEYWORDS.any { lower.contains(it) }) return false
        if (ACTION_OR_APP_HIJACK_GUARD.any { lower.contains(it) }) return false
        if (CASUAL_CHAT_EXACT_OR_PHRASE.any { lower.contains(it) }) {
            return !DETAIL_QUESTION_KEYWORDS.any { lower.contains(it) }
        }
        if (lower.contains("?") || lower.contains("।?")) return false
        if (DETAIL_QUESTION_KEYWORDS.any { lower.contains(it) }) return false
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size > 4) return false
        return LIGHT_CHAT_EXACT_OR_TOKEN.any { token ->
            lower == token || lower.startsWith("$token ") || lower.endsWith(" $token")
        }
    }

    private val CASUAL_CHAT_EXACT_OR_PHRASE = listOf(
        "खाना खाया", "खाना खा लिया", "खाना खाये", "खाना खाए", "नाश्ता किया", "चाय पी",
        "सो गए", "जाग रहे", "क्या कर रहे", "क्या कर रही", "कैसे हो", "कैसी हो", "क्या हाल",
        "मजे में", "सब बढ़िया", "तबीयत कैसी", "तुम कौन हो", "तुम ठीक हो", "याद है मैं",
        "khana khaya", "khana kha liya", "kya kar rahe", "kya kar rahi", "kaise ho", "kaisi ho",
        "kya haal", "ka haal ba", "theek ho", "how are you", "what are you doing", "had dinner", "had lunch",
    )

    private val ACTION_OR_APP_HIJACK_GUARD = listOf(
        "खोल", "ओपन", "बुक", "ऑर्डर", "सर्च", "ढूंढ", "खोज", "चला", "प्ले", "कॉल", "मैसेज", "भेज", "करो",
        "open", "launch", "book", "order", "search", "find", "play", "call", "send", "message",
        "meesho", "मीशो", "youtube", "यूट्यूब", "whatsapp", "व्हाट्सएप", "व्हाट्सऐप",
        "amazon", "अमेज़न", "flipkart", "फ्लिपकार्ट", "chrome", "क्रोम", "ola", "ओला",
        "uber", "उबर", "swiggy", "स्विगी", "zomato", "ज़ोमैटो", "जोमैटो", "myntra", "मिंत्रा",
        "zepto", "ब्लिंकिट", "blinkit", "instagram", "इंस्टाग्राम", "telegram", "टेलीग्राम",
        "paytm", "phonepe", "gpay", "maps", "मैप्स", "spotify", "netflix", "hotstar",
    )

    internal fun classifyChatPrimaryModel(
        userText: String,
        hasImage: Boolean,
        @Suppress("UNUSED_PARAMETER") forceDetailedChat: Boolean = false,
    ): String {
        if (hasImage) return GeminiModels.FLASH_38

        val cleaned = userText.trim()
        val lower = cleaned.lowercase()

        if (HEAVY_KEYWORDS.any { lower.contains(it) }) {
            return GeminiModels.FLASH_38
        }

        return GeminiModels.FLASH_LITE
    }

    fun shortModelTag(model: String): String = when (model.trim()) {
        GeminiModels.FLASH_LITE -> "Flash-3.5"
        GeminiModels.FLASH_31 -> "Flash-3.1"
        GeminiModels.FLASH_38 -> "Flash-3.8"
        GeminiModels.HELIUM -> "Helium"
        GeminiModels.GEMMA_26B -> "Gemma-26B"
        GeminiModels.GEMMA_31B -> "Gemma-31B"
        GeminiModels.AUTO -> "AUTO"
        "gemini-4-hydrogen" -> "Hydrogen-4"
        "gemma-4" -> "Gemma-4"
        else -> model.trim().take(12).ifBlank { "AI" }
    }

    fun displayModelName(model: String): String = when (model.trim()) {
        GeminiModels.FLASH_LITE -> "Gemini 3.5 Flash-Lite"
        GeminiModels.FLASH_31 -> "Gemini 3.1 Flash-Lite"
        GeminiModels.FLASH_38 -> "Gemini 3.8 Flash"
        GeminiModels.HELIUM -> "Gemini Helium"
        GeminiModels.GEMMA_26B -> "Gemma 4 26B"
        GeminiModels.GEMMA_31B -> "Gemma 4 31B"
        GeminiModels.AUTO -> "Auto (Gemini Chain)"
        "gemini-4-hydrogen" -> "Gemini 4 Hydrogen"
        "gemma-4" -> "Gemma 4"
        else -> model.trim().ifBlank { "Gemini 3.5 Flash-Lite" }
    }

    val AUTO_PRIORITY_CHAIN: List<String> = listOf(
        GeminiModels.FLASH_LITE,
        GeminiModels.FLASH_31,
        GeminiModels.FLASH_38,
        GeminiModels.HELIUM,
    )

    private val GEMMA_BACKUP_TAIL: List<String> = listOf(
        GeminiModels.GEMMA_26B,
        GeminiModels.GEMMA_31B,
    )

    /**
     * Exact unified step-down chain across all saved keys on HTTP 429 / RESOURCE_EXHAUSTED / error / timeout:
     * gemini-3.5-flash-lite -> gemini-3.1-flash-lite -> gemini-3.8-flash -> gemini-helium
     * (Never switches to slow Gemma-26B during task planning or Google Search.)
     */
    val FALLBACK_CHAIN_429_503: List<String> = AUTO_PRIORITY_CHAIN

    private val HEAVY_KEYWORDS = listOf(
        "सिद्ध करो",
        "अवकलन",
        "समाकलन",
        "numerical",
        "code",
        "program",
        "debug",
        "equation",
        "solve",
        "proof",
        "समीकरण",
        "प्रमेय",
        "प्रोग्राम",
        "कोड",
    )

    private val STUDY_OR_SEARCH_KEYWORDS = listOf(
        "formula",
        "formulas",
        "सूत्र",
        "trigonometry",
        "त्रिकोणमिति",
        "algebra",
        "geometry",
        "science",
        "physics",
        "chemistry",
        "python",
        "kotlin",
        "java",
        "html",
        "css",
        "javascript",
        "sql",
        "error",
        "crash",
        "bug",
        "gold rate",
        "weather",
        "news",
        "score",
        "सोना",
        "भाव",
        "मौसम",
        "खबर",
    )

    private val DETAIL_QUESTION_KEYWORDS = listOf(
        "explain",
        "samjhao",
        "समझाओ",
        "समझाइए",
        "बताओ",
        "बताइए",
        "batao",
        "bataiye",
        "विस्तार",
        "परिभाषा",
        "इतिहास",
        "अंतर",
        "difference",
        "essay",
        "निबंध",
        "why ",
        "what ",
        "who ",
        "how ",
        "when ",
        "where ",
        "कौन",
        "कब",
        "कहाँ",
        "कहां",
        "किसने",
        "कितना",
        "क्यों",
        "क्या होता",
        "क्या है",
        "कैसे",
        "कर सकती हो",
        "कर सकते हो",
    )

    private val LIGHT_CHAT_EXACT_OR_TOKEN = listOf(
        "hi",
        "hello",
        "hey",
        "hii",
        "namaste",
        "नमस्ते",
        "प्रणाम",
        "हेलो",
        "हाय",
        "दक्ष",
        "माया",
        "जार्विस",
        "नोवा",
        "अल्ट्रॉन",
        "रुद्र",
        "daksh",
        "maya",
        "jarvis",
        "nova",
        "ultron",
        "rudra",
        "कैसे हो",
        "कैसी हो",
        "क्या हाल",
        "kaise ho",
        "kya haal",
        "thanks",
        "thank you",
        "shukriya",
        "धन्यवाद",
        "शुक्रिया",
        "good morning",
        "good night",
        "good evening",
        "ok",
        "okay",
        "theek hai",
        "ठीक है",
        "बढ़िया",
        "अच्छा",
        "bye",
        "बाय",
    )
}
