package com.daksh.assistant.data

object GeminiModels {
    const val DEFAULT = "gemini-3.5-flash-lite"

    val supported: List<String> = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-4-hydrogen",
        "gemma-4",
    )
}

sealed interface ConnectionResult {
    val latencyMs: Long
    val httpCode: Int?

    data class Success(
        val reply: String,
        override val httpCode: Int,
        val model: String,
        override val latencyMs: Long,
    ) : ConnectionResult

    data class Failure(
        val message: String,
        override val httpCode: Int? = null,
        val model: String,
        override val latencyMs: Long,
    ) : ConnectionResult
}
