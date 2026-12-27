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

        val isTinyTextOnly = kind == RouteKind.QUERY_CLEAN || kind == RouteKind.NOTIFICATION_REPLY
        if (isTinyTextOnly && isAuto) {
            ordered.addAll(GEMMA_BACKUP_TAIL)
            ordered.addAll(AUTO_PRIORITY_CHAIN)
            return ordered.toList()
        }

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
        hasScreenHint: Boolean,
        userText: String,
    ): List<String> {
        val lower = userText.trim().lowercase()
        val needsGemini = hasScreenHint ||
            userText.length > 140 ||
            HEAVY_KEYWORDS.any { lower.contains(it) } ||
            STUDY_OR_SEARCH_KEYWORDS.any { lower.contains(it) }
        if (needsGemini) {
            return planTaskModels(savedModel = savedModel, kind = RouteKind.TASK_STEP, escalationLevel = 0)
        }
        val ordered = LinkedHashSet<String>()
        ordered.addAll(GEMMA_BACKUP_TAIL)
        ordered.addAll(AUTO_PRIORITY_CHAIN)
        return ordered.toList()
    }

    /**
     * Layer 3 chat routing:
     * - Image, coding, study formulas, live search (google_search), or detailed chat ->
     *   strictly Gemini Fast Chain (3.5-flash-lite -> 3.1-flash-lite -> 3.8-flash -> gemini-helium),
     *   NEVER Gemma.
     * - Casual short banter only -> may fall back to Gemma if all 4 Gemini models hit 429.
     */
    fun planChatModels(
        savedModel: String,
        userText: String,
        hasImage: Boolean = false,
        forceDetailedChat: Boolean = false,
        enableGoogleSearch: Boolean = false,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = trimmed.isEmpty() || trimmed == GeminiModels.AUTO
        val lower = userText.trim().lowercase()
        val isHeavyOrStudy = hasImage ||
            enableGoogleSearch ||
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
        if (lower.contains("?") || lower.contains("।?")) return false
        if (DETAIL_QUESTION_KEYWORDS.any { lower.contains(it) }) return false
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size > 3) return false
        return LIGHT_CHAT_EXACT_OR_TOKEN.any { token ->
            lower == token || lower.startsWith("$token ") || lower.endsWith(" $token")
        }
    }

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
     * Exact instant step-down chain on HTTP 429 / error / >5s timeout:
     * gemini-3.5-flash-lite -> gemini-3.1-flash-lite -> gemini-3.8-flash -> gemini-helium
     * (Gemma models are only attempted if all 4 Gemini models fail.)
     */
    val FALLBACK_CHAIN_429_503: List<String> = AUTO_PRIORITY_CHAIN + GEMMA_BACKUP_TAIL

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
