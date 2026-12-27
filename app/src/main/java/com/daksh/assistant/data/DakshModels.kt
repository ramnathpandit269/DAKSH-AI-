package com.daksh.assistant.data

object GeminiModels {
    const val AUTO = "AUTO (स्मार्ट फ़्री)"
    const val FLASH_LITE = "gemini-3.5-flash-lite"
    const val FLASH_31 = "gemini-3.1-flash-lite"
    const val FLASH_38 = "gemini-3.8-flash"
    const val HELIUM = "gemini-helium"
    const val GEMMA_26B = "gemma-4-26b-a4b-it"
    const val GEMMA_31B = "gemma-4-31b-it"

    const val DEFAULT = AUTO

    val supported: List<String> = listOf(
        AUTO,
        FLASH_LITE,
        FLASH_31,
        FLASH_38,
        HELIUM,
        GEMMA_26B,
        GEMMA_31B,
        "gemini-4-hydrogen",
        "gemma-4",
    )
}

sealed interface ConnectionResult {
    val latencyMs: Long
    val httpCode: Int?
    val details: String

    data class Success(
        val reply: String,
        override val httpCode: Int,
        val model: String,
        override val latencyMs: Long,
        override val details: String = "",
    ) : ConnectionResult

    data class Failure(
        val message: String,
        override val httpCode: Int? = null,
        val model: String,
        override val latencyMs: Long,
        override val details: String = "",
    ) : ConnectionResult
}
