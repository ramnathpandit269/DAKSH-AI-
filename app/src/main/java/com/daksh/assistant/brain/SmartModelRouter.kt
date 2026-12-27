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
     * Ordered fast model fallback chain for tasks, button picking, query cleaning,
     * and notification auto-reply:
     * 0 (Primary) -> gemini-3.5-flash-lite
     * 1 (Escalate) -> gemini-3.1-flash-lite
     * 2 (Smart Escalate) -> gemini-3.8-flash
     * Backup: gemini-helium (only falls back to Gemma if all 4 Gemini models fail)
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

        if (!isAuto && trimmed in GeminiModels.supported) {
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

        // Immediate fallback across Gemini priority chain first, Gemma only as last resort
        ordered.addAll(FALLBACK_CHAIN_429_503)
        return ordered.toList()
    }

    /**
     * Routes Q&A / chat questions by complexity when AUTO is selected:
     * - Image or heavy math/reasoning/code -> gemini-3.8-flash
     * - All other chat/Q&A -> gemini-3.5-flash-lite (fastest + SSE streaming)
     * Priority fallback chain: 3.5-flash-lite -> 3.1-flash-lite -> 3.8-flash -> gemini-helium
     */
    fun planChatModels(
        savedModel: String,
        userText: String,
        hasImage: Boolean = false,
        forceDetailedChat: Boolean = false,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        val isAuto = trimmed.isEmpty() || trimmed == GeminiModels.AUTO

        if (!isAuto && trimmed in GeminiModels.supported) {
            ordered.add(trimmed)
        } else {
            val primary = classifyChatPrimaryModel(userText, hasImage, forceDetailedChat)
            ordered.add(primary)
        }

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
