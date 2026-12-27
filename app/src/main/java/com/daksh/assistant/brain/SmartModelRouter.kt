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
     * Ordered model fallback chain for task automation, button picking,
     * query cleaning, and notification auto-reply:
     * 0 (Primary) -> gemma-4-26b-a4b-it (thinkingLevel="minimal")
     * 1 (Escalate on invalid JSON / uncertain target / 1 failure) -> gemma-4-31b-it
     * 2 (Final escalate on complex screen) -> gemini-3.8-flash
     */
    fun planTaskModels(
        savedModel: String,
        kind: RouteKind = RouteKind.TASK_STEP,
        escalationLevel: Int = 0,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = trimmed.isEmpty() || trimmed == GeminiModels.AUTO

        if (!isAuto && trimmed in GeminiModels.supported) {
            ordered.add(trimmed)
        } else {
            when {
                escalationLevel <= 0 -> {
                    ordered.add(GeminiModels.GEMMA_26B)
                    ordered.add(GeminiModels.GEMMA_31B)
                    ordered.add(GeminiModels.FLASH_38)
                }
                escalationLevel == 1 -> {
                    ordered.add(GeminiModels.GEMMA_31B)
                    ordered.add(GeminiModels.FLASH_38)
                    ordered.add(GeminiModels.GEMMA_26B)
                }
                else -> {
                    ordered.add(GeminiModels.FLASH_38)
                    ordered.add(GeminiModels.GEMMA_31B)
                    ordered.add(GeminiModels.GEMMA_26B)
                }
            }
        }

        // Silent HTTP 429 / 503 free-tier fallback chain
        ordered.addAll(FALLBACK_CHAIN_429_503)
        return ordered.toList()
    }

    /**
     * Routes Q&A / chat questions by complexity when AUTO is selected:
     * - Image or heavy math/reasoning/code -> gemini-3.8-flash
     * - Very short/light chat (<= 4 words, casual greeting, quick reply) -> gemma-4-26b-a4b-it
     * - Normal detailed Hindi/GK/theory answers -> gemini-3.5-flash-lite (SSE streaming)
     */
    fun planChatModels(
        savedModel: String,
        userText: String,
        hasImage: Boolean = false,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = trimmed.isEmpty() || trimmed == GeminiModels.AUTO

        if (!isAuto && trimmed in GeminiModels.supported) {
            ordered.add(trimmed)
        } else {
            val primary = classifyChatPrimaryModel(userText, hasImage)
            ordered.add(primary)
        }

        // Silent HTTP 429 / 503 fallback chain
        ordered.addAll(FALLBACK_CHAIN_429_503)
        return ordered.toList()
    }

    fun planVisionModels(savedModel: String): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = trimmed.isEmpty() || trimmed == GeminiModels.AUTO
        if (!isAuto && trimmed in GeminiModels.supported) {
            ordered.add(trimmed)
        } else {
            ordered.add(GeminiModels.FLASH_38)
        }
        ordered.addAll(FALLBACK_CHAIN_429_503)
        return ordered.toList()
    }

    internal fun classifyChatPrimaryModel(userText: String, hasImage: Boolean): String {
        if (hasImage) return GeminiModels.FLASH_38

        val cleaned = userText.trim()
        val lower = cleaned.lowercase()

        if (HEAVY_KEYWORDS.any { lower.contains(it) }) {
            return GeminiModels.FLASH_38
        }

        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        val isLightGreeting = LIGHT_CHAT_EXACT_OR_TOKEN.any { token ->
            lower == token || (words.size <= 4 && lower.contains(token))
        }
        val asksDetailedExplanation = DETAIL_QUESTION_KEYWORDS.any { lower.contains(it) }

        if ((words.size <= 4 && !asksDetailedExplanation) || isLightGreeting) {
            return GeminiModels.GEMMA_26B
        }

        return GeminiModels.FLASH_LITE
    }

    fun shortModelTag(model: String): String = when (model.trim()) {
        GeminiModels.GEMMA_26B -> "Gemma-26B"
        GeminiModels.GEMMA_31B -> "Gemma-31B"
        GeminiModels.FLASH_LITE -> "Flash-Lite"
        GeminiModels.FLASH_38 -> "Flash-3.8"
        GeminiModels.AUTO -> "AUTO"
        "gemini-4-hydrogen" -> "Hydrogen-4"
        "gemma-4" -> "Gemma-4"
        else -> model.trim().take(12).ifBlank { "AI" }
    }

    /**
     * Exact silent step-down chain on HTTP 429 / 503:
     * gemma-4-31b-it -> gemma-4-26b-a4b-it -> gemini-3.5-flash-lite
     */
    val FALLBACK_CHAIN_429_503: List<String> = listOf(
        GeminiModels.GEMMA_31B,
        GeminiModels.GEMMA_26B,
        GeminiModels.FLASH_LITE,
    )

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

    private val DETAIL_QUESTION_KEYWORDS = listOf(
        "explain",
        "samjhao",
        "समझाओ",
        "समझाइए",
        "विस्तार",
        "परिभाषा",
        "इतिहास",
        "अंतर",
        "difference",
        "essay",
        "निबंध",
        "why ",
        "क्यों",
        "क्या होता",
        "क्या है",
        "कैसे काम",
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
