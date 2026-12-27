package com.daksh.assistant.agent

import com.daksh.assistant.data.UserPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

enum class AgentRunStatus(val badgeText: String) {
    READY("READY"),
    RUNNING("RUNNING"),
    WAITING_FOR_YOU("WAITING FOR YOU"),
    DONE("DONE"),
}

enum class AgentStepStatus(val hindiLabel: String) {
    RUNNING("चल रहा है"),
    COMPLETED("पूरा हुआ"),
    NEED_USER_INPUT("आपकी राय चाहिए"),
    BLOCKED("रोका गया"),
}

data class AgentTimelineStep(
    val id: Long,
    val stepNumber: Int,
    val status: AgentStepStatus,
    val modelBadge: String,
    val narration: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class AgentTimelineUiState(
    val taskPrompt: String = "",
    val activeGoal: String = "",
    val runStatus: AgentRunStatus = AgentRunStatus.READY,
    val steps: List<AgentTimelineStep> = emptyList(),
    val pendingQuestion: String? = null,
    val isBlockedSensitive: Boolean = false,
    val activeModelBadge: String = "Flash-3.5",
)

/**
 * Shared thread-safe live timeline store for the dedicated "एजेंट" tab.
 * Synchronizes steps across FloatingDakshService, DakshTaskLoop, and DakshViewModel.
 */
object AgentTimelineStore {

    private val stepIdGenerator = AtomicLong(1L)
    private val _state = MutableStateFlow(AgentTimelineUiState())
    val state: StateFlow<AgentTimelineUiState> = _state.asStateFlow()

    @Volatile
    private var activeStopHandler: (() -> Unit)? = null

    @Volatile
    private var activeReplyHandler: ((String) -> Unit)? = null

    fun setTaskPrompt(prompt: String) {
        _state.update { current ->
            val nextStatus = if (current.runStatus == AgentRunStatus.DONE && prompt.trim() != current.activeGoal) {
                AgentRunStatus.READY
            } else {
                current.runStatus
            }
            current.copy(
                taskPrompt = prompt,
                runStatus = nextStatus,
            )
        }
    }

    fun registerActiveController(
        onStop: () -> Unit,
        onReply: ((String) -> Unit)? = null,
    ) {
        activeStopHandler = onStop
        activeReplyHandler = onReply
    }

    fun updateReplyHandler(onReply: ((String) -> Unit)?) {
        activeReplyHandler = onReply
    }

    fun clearActiveController() {
        activeStopHandler = null
        activeReplyHandler = null
    }

    fun requestStop() {
        val stopHandler = activeStopHandler
        activeStopHandler = null
        activeReplyHandler = null
        stopHandler?.invoke()
        finishSession(completedCleanly = false, finalMessage = null)
    }

    fun submitReply(answer: String): Boolean {
        val cleaned = answer.trim()
        if (cleaned.isEmpty()) return false
        val handler = activeReplyHandler ?: return false
        handler.invoke(cleaned)
        return true
    }

    fun startSession(
        goal: String,
        defaultModelBadge: String = "Flash-3.5",
    ) {
        val cleanedGoal = goal.trim()
        _state.update { current ->
            current.copy(
                taskPrompt = cleanedGoal.ifBlank { current.taskPrompt },
                activeGoal = cleanedGoal,
                runStatus = AgentRunStatus.RUNNING,
                steps = emptyList(),
                pendingQuestion = null,
                isBlockedSensitive = false,
                activeModelBadge = defaultModelBadge,
            )
        }
    }

    fun upsertStep(
        stepNumber: Int,
        status: AgentStepStatus,
        modelBadge: String,
        narration: String,
    ) {
        val safeStep = stepNumber.coerceAtLeast(1)
        val cleanBadge = modelBadge.trim().ifBlank { "Flash-3.5" }
        val cleanNarration = narration.trim().ifBlank { "कदम $safeStep चल रहा है..." }
        _state.update { current ->
            val updatedList = current.steps.toMutableList()
            val existingIdx = updatedList.indexOfLast { it.stepNumber == safeStep }
            if (existingIdx >= 0) {
                val existing = updatedList[existingIdx]
                updatedList[existingIdx] = existing.copy(
                    status = status,
                    modelBadge = cleanBadge,
                    narration = cleanNarration,
                    timestampMs = System.currentTimeMillis(),
                )
            } else {
                updatedList.add(
                    AgentTimelineStep(
                        id = stepIdGenerator.getAndIncrement(),
                        stepNumber = safeStep,
                        status = status,
                        modelBadge = cleanBadge,
                        narration = cleanNarration,
                    ),
                )
            }
            current.copy(
                steps = updatedList,
                activeModelBadge = cleanBadge,
            )
        }
    }

    fun setWaitingForUser(
        stepNumber: Int,
        question: String,
        modelBadge: String,
        blockedSensitive: Boolean,
    ) {
        val cleanQuestion = question.trim().ifBlank {
            if (blockedSensitive) {
                DakshTaskLoop.sensitiveStopMessage()
            } else {
                "${UserPrefs.getUserTitle()}, आगे के लिए आपका जवाब चाहिए।"
            }
        }
        val cleanBadge = modelBadge.trim().ifBlank { "Flash-3.5" }
        val stepStatus = if (blockedSensitive) {
            AgentStepStatus.BLOCKED
        } else {
            AgentStepStatus.NEED_USER_INPUT
        }
        upsertStep(
            stepNumber = stepNumber.coerceAtLeast(1),
            status = stepStatus,
            modelBadge = cleanBadge,
            narration = cleanQuestion,
        )
        _state.update { current ->
            current.copy(
                runStatus = AgentRunStatus.WAITING_FOR_YOU,
                pendingQuestion = cleanQuestion,
                isBlockedSensitive = blockedSensitive,
                activeModelBadge = cleanBadge,
            )
        }
    }

    fun resumeAfterUserInput(
        stepNumber: Int,
        userAnswer: String,
        modelBadge: String? = null,
    ) {
        val safeStep = stepNumber.coerceAtLeast(1)
        val cleaned = userAnswer.trim()
        _state.update { current ->
            val updatedList = current.steps.toMutableList()
            val idx = updatedList.indexOfLast { it.stepNumber == safeStep }
            if (idx >= 0) {
                val existing = updatedList[idx]
                updatedList[idx] = existing.copy(
                    status = AgentStepStatus.COMPLETED,
                    modelBadge = modelBadge?.takeIf { it.isNotBlank() } ?: existing.modelBadge,
                    narration = if (cleaned.isNotEmpty()) {
                        "${existing.narration}\nजवाब: $cleaned"
                    } else {
                        existing.narration
                    },
                    timestampMs = System.currentTimeMillis(),
                )
            }
            current.copy(
                runStatus = AgentRunStatus.RUNNING,
                steps = updatedList,
                pendingQuestion = null,
                isBlockedSensitive = false,
            )
        }
    }

    fun finishSession(
        completedCleanly: Boolean,
        finalMessage: String? = null,
        modelBadge: String? = null,
    ) {
        val cleanMsg = finalMessage?.trim()?.takeIf { it.isNotEmpty() }
        _state.update { current ->
            val updatedList = current.steps.map { step ->
                if (step.status == AgentStepStatus.RUNNING ||
                    (!completedCleanly && step.status == AgentStepStatus.NEED_USER_INPUT)
                ) {
                    step.copy(
                        status = if (completedCleanly) AgentStepStatus.COMPLETED else AgentStepStatus.BLOCKED,
                    )
                } else {
                    step
                }
            }.toMutableList()

            if (cleanMsg != null) {
                val last = updatedList.lastOrNull()
                if (last != null && last.narration == cleanMsg) {
                    updatedList[updatedList.lastIndex] = last.copy(
                        status = if (completedCleanly) AgentStepStatus.COMPLETED else AgentStepStatus.BLOCKED,
                        modelBadge = modelBadge?.takeIf { it.isNotBlank() } ?: last.modelBadge,
                    )
                } else {
                    val nextStepNo = (last?.stepNumber ?: 0) + 1
                    updatedList.add(
                        AgentTimelineStep(
                            id = stepIdGenerator.getAndIncrement(),
                            stepNumber = nextStepNo,
                            status = if (completedCleanly) AgentStepStatus.COMPLETED else AgentStepStatus.BLOCKED,
                            modelBadge = modelBadge?.takeIf { it.isNotBlank() } ?: current.activeModelBadge,
                            narration = cleanMsg,
                        ),
                    )
                }
            }

            val nextRunStatus = if (updatedList.isEmpty() && !completedCleanly) {
                AgentRunStatus.READY
            } else {
                AgentRunStatus.DONE
            }

            current.copy(
                taskPrompt = "",
                runStatus = nextRunStatus,
                steps = updatedList,
                pendingQuestion = null,
                isBlockedSensitive = false,
            )
        }
        clearActiveController()
    }
}
