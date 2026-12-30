package com.daksh.assistant.agent

import com.daksh.assistant.brain.SmartModelRouter
import com.daksh.assistant.data.GeminiModels
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

data class ThinkingStatusState(
    val isActive: Boolean = false,
    val trail: List<String> = emptyList(),
    val activeModelId: String = GeminiModels.FLASH_LITE,
    val activeModelLabel: String = SmartModelRouter.displayModelName(GeminiModels.FLASH_LITE),
    val lastResponseModelLabel: String = SmartModelRouter.displayModelName(GeminiModels.FLASH_LITE),
    val currentAppOrTool: String = "",
    val stepIndex: Int = 0,
    val maxSteps: Int = 12,
) {
    val compactTrailText: String
        get() = trail.takeLast(4).joinToString(" → ")
}

/**
 * Shared live store for:
 * - Compact Thinking / Progress pill trail across Chat, Home, Agent tab, and Floating Bubble.
 * - Exact active model display name (`Gemini 3.8 Flash`, `Gemini 3.5 Flash-Lite`, etc.) on every response.
 */
object ThinkingStatusStore {

    private const val MAX_TRAIL_ITEMS = 6
    private const val MAX_MODEL_CACHE_ENTRIES = 120

    private val _state = MutableStateFlow(ThinkingStatusState())
    val state: StateFlow<ThinkingStatusState> = _state.asStateFlow()

    // Lightweight in-memory lookup so every response bubble displays the exact model used without altering Room schema.
    private val modelByMessageTextKey = ConcurrentHashMap<String, String>()

    fun begin(
        initialStepHi: String = "समझ रहा हूँ...",
        maxSteps: Int = 12,
    ) {
        val clean = initialStepHi.trim().ifBlank { "समझ रहा हूँ..." }
        _state.update { current ->
            current.copy(
                isActive = true,
                trail = listOf(clean),
                currentAppOrTool = "",
                stepIndex = 0,
                maxSteps = maxSteps.coerceIn(1, 20),
            )
        }
    }

    fun pushStep(
        stepHi: String,
        toolOrApp: String? = null,
        stepIndex: Int? = null,
    ) {
        val clean = stepHi.replace(Regex("\\s+"), " ").trim().take(48)
        if (clean.isEmpty()) return
        _state.update { current ->
            val nextTrail = current.trail.toMutableList()
            if (nextTrail.lastOrNull() != clean) {
                nextTrail.add(clean)
                while (nextTrail.size > MAX_TRAIL_ITEMS) {
                    nextTrail.removeAt(0)
                }
            }
            current.copy(
                isActive = true,
                trail = nextTrail,
                currentAppOrTool = toolOrApp?.trim()?.takeIf { it.isNotEmpty() } ?: current.currentAppOrTool,
                stepIndex = stepIndex ?: current.stepIndex,
            )
        }
    }

    fun recordModelUsed(rawModelId: String) {
        val cleanedId = rawModelId.trim()
        if (cleanedId.isEmpty()) return
        val display = formatModelDisplayName(cleanedId)
        _state.update { current ->
            current.copy(
                activeModelId = cleanedId,
                activeModelLabel = display,
                lastResponseModelLabel = display,
            )
        }
    }

    fun bindModelToReplyText(replyText: String, rawModelId: String? = null) {
        val key = replySignature(replyText)
        if (key.isEmpty()) return
        val label = if (!rawModelId.isNullOrBlank()) {
            formatModelDisplayName(rawModelId).also { recordModelUsed(rawModelId) }
        } else {
            _state.value.lastResponseModelLabel
        }
        if (modelByMessageTextKey.size > MAX_MODEL_CACHE_ENTRIES) {
            val iter = modelByMessageTextKey.keys.iterator()
            repeat(20) {
                if (iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
        }
        modelByMessageTextKey[key] = label
    }

    fun getModelLabelForReply(replyText: String): String {
        val key = replySignature(replyText)
        return modelByMessageTextKey[key]
            ?: _state.value.lastResponseModelLabel.ifBlank { "Gemini 3.5 Flash-Lite" }
    }

    fun finish(finalStepHi: String? = null) {
        _state.update { current ->
            val updatedTrail = if (!finalStepHi.isNullOrBlank()) {
                val clean = finalStepHi.replace(Regex("\\s+"), " ").trim().take(48)
                (current.trail + clean).distinct().takeLast(MAX_TRAIL_ITEMS)
            } else {
                current.trail
            }
            current.copy(
                isActive = false,
                trail = updatedTrail,
            )
        }
    }

    fun clear() {
        _state.update { current ->
            current.copy(
                isActive = false,
                trail = emptyList(),
                currentAppOrTool = "",
                stepIndex = 0,
            )
        }
    }

    fun formatModelDisplayName(rawModelId: String): String =
        SmartModelRouter.displayModelName(rawModelId)

    private fun replySignature(text: String): String {
        val normalized = text.replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return ""
        return "${normalized.length}:${normalized.take(64)}"
    }
}
