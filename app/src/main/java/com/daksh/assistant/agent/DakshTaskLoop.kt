package com.daksh.assistant.agent

import android.content.Context
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.memory.TaskLogEntry
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.voice.FillerVoiceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class DakshTaskLoop(
    context: Context,
    private val brain: GeminiBrainClient,
    private val voice: FillerVoiceEngine,
    private val memoryStore: TaskMemoryStore = TaskMemoryStore(context),
) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isCancelled = AtomicBoolean(false)
    private val pendingSteeringInstructions = ConcurrentLinkedQueue<String>()

    private var activeJob: Job? = null
    private var activeTaskId: Long = -1L
    private var currentStepNumber: Int = 0
    private var lastApiCallAtMs: Long = 0L

    fun isRunning(): Boolean = activeJob?.isActive == true

    fun steerGoal(instruction: String) {
        val cleaned = instruction.trim()
        if (cleaned.isEmpty() || !isRunning()) return
        pendingSteeringInstructions.add(cleaned)
    }

    fun start(
        goal: String,
        initialTargetApp: String = "",
        onHudUpdate: (String) -> Unit,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)? = null,
    ) {
        val cleanedGoal = goal.trim()
        if (cleanedGoal.isEmpty()) return

        stopTask()
        isCancelled.set(false)
        pendingSteeringInstructions.clear()
        currentStepNumber = 0
        lastApiCallAtMs = 0L

        val taskId = memoryStore.startTask(cleanedGoal)
        activeTaskId = taskId
        publishLatestTask(taskId)

        activeJob = scope.launch {
            runLoop(
                taskId = taskId,
                goal = cleanedGoal,
                initialTargetApp = initialTargetApp.trim(),
                onHudUpdate = onHudUpdate,
                onTaskFinished = onTaskFinished,
            )
        }
    }

    fun stopTask() {
        isCancelled.set(true)
        pendingSteeringInstructions.clear()
        val jobToCancel = activeJob
        activeJob = null
        jobToCancel?.cancel()

        val idToStop = activeTaskId
        if (idToStop > 0L) {
            memoryStore.updateStep(
                id = idToStop,
                step = currentStepNumber,
                lastAction = "Stopped by user",
                status = TaskMemoryStore.STATUS_STOPPED,
            )
            publishLatestTask(idToStop)
        }
        activeTaskId = -1L
    }

    private suspend fun runLoop(
        taskId: Long,
        goal: String,
        initialTargetApp: String,
        onHudUpdate: (String) -> Unit,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ) {
        val history = mutableListOf<String>()
        var activeGoal = goal
        var consecutiveFailures = 0
        var lastErrorNote = ""

        try {
            // Optional initial app launch if Gemini passed a specific target app
            if (initialTargetApp.isNotEmpty()) {
                val launchMsg = IntentActionRouter.execute(
                    context = appContext,
                    action = DakshAction(
                        replyHi = "जी बॉस, $initialTargetApp खोल रहा हूँ।",
                        action = GeminiBrainClient.ACTION_APP_TASK,
                        target = initialTargetApp,
                        needsConfirm = false,
                    ),
                    userPrompt = goal,
                )
                history.add("OPEN_APP('$initialTargetApp') -> $launchMsg")
                updateMemory(taskId, 0, "OPEN_APP $initialTargetApp", TaskMemoryStore.STATUS_RUNNING)
                postHud(onHudUpdate, launchMsg)
                delay(INITIAL_APP_SETTLE_MS)
            }

            if (DakshAccessibilityService.instance == null) {
                val msg = "बॉस, ऑटो क्लिकिंग के लिए Accessibility Service चालू करें।"
                updateMemory(taskId, 0, "Waiting for AccessibilityService", TaskMemoryStore.STATUS_PAUSED_CONFIRM)
                postHud(onHudUpdate, msg)
                voice.speakFinal(msg) { onTaskFinished?.invoke(false) }
                return
            }

            for (step in 1..MAX_STEPS) {
                if (isCancelled.get() || !scope.isActive) {
                    markStopped(taskId, step - 1, "Cancelled")
                    return
                }
                currentStepNumber = step

                val service = DakshAccessibilityService.instance
                if (service == null) {
                    val msg = "सर, Accessibility Service बंद हो गई है। कृपया दोबारा चालू करें।"
                    updateMemory(taskId, step, "AccessibilityService lost", TaskMemoryStore.STATUS_PAUSED_CONFIRM)
                    postHud(onHudUpdate, msg)
                    voice.speakFinal(msg) { onTaskFinished?.invoke(false) }
                    return
                }

                while (true) {
                    val steer = pendingSteeringInstructions.poll() ?: break
                    activeGoal = "$goal | User steering: $steer"
                    history.add("USER STEERING -> $steer")
                    updateMemory(taskId, step, "STEER: ${steer.take(32)}", TaskMemoryStore.STATUS_RUNNING)
                    consecutiveFailures = 0
                }

                // Step b: Read compact screen elements (max 40 nodes, zero screenshots)
                val screenDump = service.dumpScreenElements()

                // Step c: Enforce minimum 3.5-second spacing between Gemini API calls
                val elapsed = System.currentTimeMillis() - lastApiCallAtMs
                if (lastApiCallAtMs > 0L && elapsed < MIN_API_SPACING_MS) {
                    val waitMs = MIN_API_SPACING_MS - elapsed
                    delay(waitMs)
                }

                if (isCancelled.get()) {
                    markStopped(taskId, step, "Cancelled before API call")
                    return
                }

                // Step d: Ask GeminiBrainClient for next ReAct step JSON
                val stepPrompt = buildStepPrompt(
                    goal = activeGoal,
                    step = step,
                    screenDump = screenDump,
                    history = history,
                    lastError = lastErrorNote,
                )
                lastApiCallAtMs = System.currentTimeMillis()
                lastErrorNote = ""

                var rawJsonResponse: String? = null
                brain.askRawJson(
                    systemInstructionText = REACT_SYSTEM_INSTRUCTION,
                    userText = stepPrompt,
                    onStatus = { status ->
                        if (status == GeminiBrainClient.STATUS_RETRYING) {
                            onHudUpdate("नेट धीमा है, फिर से प्रयास...")
                        }
                    },
                    onResult = { raw ->
                        rawJsonResponse = raw
                    },
                )

                if (isCancelled.get()) {
                    markStopped(taskId, step, "Cancelled after API call")
                    return
                }

                val decision = parseReActStep(rawJsonResponse)
                if (decision == null) {
                    consecutiveFailures += 1
                    lastErrorNote = "Previous model response was empty or invalid JSON."
                    updateMemory(taskId, step, "Invalid step JSON (retry)", TaskMemoryStore.STATUS_RUNNING)
                    if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                        val failMsg = "बॉस, आगे का कदम तय नहीं हो सका। कृपया दोबारा कोशिश करें।"
                        updateMemory(taskId, step, "Failed after retries", TaskMemoryStore.STATUS_STOPPED)
                        postHud(onHudUpdate, failMsg)
                        voice.speakFinal(failMsg) { onTaskFinished?.invoke(false) }
                        return
                    }
                    delay(RETRY_WAIT_MS)
                    continue
                }

                val hudThought = decision.thoughtHi.ifBlank { "कदम $step चल रहा है..." }
                postHud(onHudUpdate, hudThought)

                // Step e: Execute op via AccessibilityService or IntentActionRouter
                when (decision.op) {
                    OP_DONE -> {
                        val doneSummary = decision.thoughtHi.ifBlank { "जी बॉस, आपका काम पूरा हो गया है।" }
                        updateMemory(taskId, step, "DONE", TaskMemoryStore.STATUS_DONE)
                        activeTaskId = -1L
                        postHud(onHudUpdate, doneSummary)
                        voice.speakFinal(doneSummary) { onTaskFinished?.invoke(true) }
                        return
                    }

                    OP_ASK_USER -> {
                        val askMsg = decision.thoughtHi.ifBlank { "बॉस, कृपया आगे क्या करना है बता दीजिए।" }
                        updateMemory(taskId, step, "ASK_USER", TaskMemoryStore.STATUS_PAUSED_CONFIRM)
                        activeTaskId = -1L
                        postHud(onHudUpdate, askMsg)
                        voice.speakFinal(askMsg) { onTaskFinished?.invoke(false) }
                        return
                    }

                    OP_CLICK -> {
                        val clickResult = service.clickNodeSafe(decision.index)
                        if (clickResult == DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE) {
                            updateMemory(
                                taskId,
                                step,
                                "BLOCKED_SENSITIVE idx=${decision.index}",
                                TaskMemoryStore.STATUS_PAUSED_CONFIRM,
                            )
                            activeTaskId = -1L
                            postHud(onHudUpdate, SENSITIVE_STOP_MESSAGE_HI)
                            voice.speakFinal(SENSITIVE_STOP_MESSAGE_HI) { onTaskFinished?.invoke(false) }
                            return
                        }
                        if (clickResult == DakshAccessibilityService.RESULT_CLICKED) {
                            consecutiveFailures = 0
                            history.add("CLICK[${decision.index}] -> OK")
                            updateMemory(taskId, step, "CLICK [${decision.index}]", TaskMemoryStore.STATUS_RUNNING)
                        } else {
                            consecutiveFailures += 1
                            lastErrorNote = "CLICK[${decision.index}] failed ($clickResult); tried alternate move."
                            history.add("CLICK[${decision.index}] -> $clickResult")
                            updateMemory(taskId, step, "CLICK [${decision.index}] FAILED ($clickResult)", TaskMemoryStore.STATUS_RUNNING)
                            attemptAlternateRecovery(service, consecutiveFailures)
                        }
                    }

                    OP_TYPE -> {
                        val ok = service.typeText(decision.index, decision.text)
                        if (ok) {
                            consecutiveFailures = 0
                            history.add("TYPE[${decision.index}, '${decision.text.take(24)}'] -> OK")
                            updateMemory(taskId, step, "TYPE [${decision.index}] '${decision.text.take(30)}'", TaskMemoryStore.STATUS_RUNNING)
                        } else {
                            consecutiveFailures += 1
                            lastErrorNote = "TYPE[${decision.index}] failed; waiting and retrying."
                            history.add("TYPE[${decision.index}] -> FAILED")
                            updateMemory(taskId, step, "TYPE [${decision.index}] FAILED", TaskMemoryStore.STATUS_RUNNING)
                            attemptAlternateRecovery(service, consecutiveFailures)
                        }
                    }

                    OP_SCROLL_DOWN -> {
                        val ok = service.scroll("DOWN")
                        consecutiveFailures = if (ok) 0 else consecutiveFailures + 1
                        history.add("SCROLL_DOWN -> ${if (ok) "OK" else "FAILED"}")
                        updateMemory(taskId, step, "SCROLL_DOWN", TaskMemoryStore.STATUS_RUNNING)
                        if (!ok) {
                            lastErrorNote = "SCROLL_DOWN failed."
                            delay(RETRY_WAIT_MS)
                        }
                    }

                    OP_SCROLL_UP -> {
                        val ok = service.scroll("UP")
                        consecutiveFailures = if (ok) 0 else consecutiveFailures + 1
                        history.add("SCROLL_UP -> ${if (ok) "OK" else "FAILED"}")
                        updateMemory(taskId, step, "SCROLL_UP", TaskMemoryStore.STATUS_RUNNING)
                        if (!ok) {
                            lastErrorNote = "SCROLL_UP failed."
                            delay(RETRY_WAIT_MS)
                        }
                    }

                    OP_BACK -> {
                        val ok = service.performGlobal("BACK")
                        consecutiveFailures = if (ok) 0 else consecutiveFailures + 1
                        history.add("BACK -> ${if (ok) "OK" else "FAILED"}")
                        updateMemory(taskId, step, "BACK", TaskMemoryStore.STATUS_RUNNING)
                    }

                    OP_OPEN_APP -> {
                        val msg = IntentActionRouter.execute(
                            context = appContext,
                            action = DakshAction(
                                replyHi = hudThought,
                                action = GeminiBrainClient.ACTION_APP_TASK,
                                target = decision.text,
                                needsConfirm = false,
                            ),
                            userPrompt = goal,
                        )
                        consecutiveFailures = 0
                        history.add("OPEN_APP('${decision.text}') -> $msg")
                        updateMemory(taskId, step, "OPEN_APP ${decision.text}", TaskMemoryStore.STATUS_RUNNING)
                        delay(INITIAL_APP_SETTLE_MS)
                    }
                }

                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    val failMsg = "बॉस, लगातार कई बार प्रयास करने पर भी यह कदम पूरा नहीं हुआ। कृपया स्क्रीन देख लें।"
                    updateMemory(taskId, step, "Stopped after max failures", TaskMemoryStore.STATUS_STOPPED)
                    activeTaskId = -1L
                    postHud(onHudUpdate, failMsg)
                    voice.speakFinal(failMsg) { onTaskFinished?.invoke(false) }
                    return
                }

                delay(STEP_UI_SETTLE_MS)
            }

            // Reached max 12 steps safely
            val limitMsg = "बॉस, सुरक्षा के लिए $MAX_STEPS कदम के बाद रुक गया हूँ।"
            updateMemory(taskId, MAX_STEPS, "Reached max step limit", TaskMemoryStore.STATUS_STOPPED)
            activeTaskId = -1L
            postHud(onHudUpdate, limitMsg)
            voice.speakFinal(limitMsg) { onTaskFinished?.invoke(false) }
        } catch (_: CancellationException) {
            markStopped(taskId, currentStepNumber, "Cancelled")
        } catch (e: Exception) {
            val errMsg = "सर, टास्क लूप में त्रुटि आई: ${e.localizedMessage ?: "error"}"
            updateMemory(taskId, currentStepNumber, "Error: ${e.localizedMessage.orEmpty()}", TaskMemoryStore.STATUS_STOPPED)
            activeTaskId = -1L
            postHud(onHudUpdate, errMsg)
            voice.speakFinal(errMsg) { onTaskFinished?.invoke(false) }
        }
    }

    private suspend fun attemptAlternateRecovery(
        service: DakshAccessibilityService,
        failureCount: Int,
    ) {
        if (failureCount == 1) {
            service.scroll("DOWN")
        }
        delay(RETRY_WAIT_MS)
    }

    private fun buildStepPrompt(
        goal: String,
        step: Int,
        screenDump: String,
        history: List<String>,
        lastError: String,
    ): String {
        val recentHistory = history.takeLast(3).joinToString(" | ").ifBlank { "none" }
        return buildString {
            appendLine("Goal: $goal")
            appendLine("Step: $step/$MAX_STEPS")
            appendLine("Recent actions: $recentHistory")
            if (lastError.isNotBlank()) {
                appendLine("Last error: $lastError")
            }
            appendLine("Current screen UI elements:")
            append(screenDump)
        }
    }

    internal fun parseReActStep(rawText: String?): ReActStep? {
        if (rawText.isNullOrBlank()) return null
        var cleaned = rawText.trim()
        if (cleaned.startsWith("```")) {
            val nl = cleaned.indexOf('\n')
            cleaned = if (nl != -1) {
                cleaned.substring(nl + 1)
            } else {
                cleaned.removePrefix("```json").removePrefix("```")
            }
            if (cleaned.trimEnd().endsWith("```")) {
                cleaned = cleaned.trimEnd().removeSuffix("```")
            }
        }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start == -1 || end <= start) return null

        return try {
            val obj = JSONObject(cleaned.substring(start, end + 1))
            val op = obj.optString("op", "").trim().uppercase()
            if (op !in ALLOWED_OPS) return null
            ReActStep(
                thoughtHi = obj.optString("thought_hi", "").trim(),
                op = op,
                index = obj.optInt("index", 0),
                text = obj.optString("text", "").trim(),
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun updateMemory(taskId: Long, step: Int, lastAction: String, status: String) {
        memoryStore.updateStep(taskId, step, lastAction, status)
        publishLatestTask(taskId)
    }

    private fun markStopped(taskId: Long, step: Int, reason: String) {
        memoryStore.updateStep(taskId, step, reason, TaskMemoryStore.STATUS_STOPPED)
        publishLatestTask(taskId)
        activeTaskId = -1L
    }

    private fun publishLatestTask(taskId: Long) {
        val latest = memoryStore.getRecentTasks(limit = 5).firstOrNull { it.id == taskId }
            ?: memoryStore.getLastActiveTask()
            ?: memoryStore.getRecentTasks(limit = 1).firstOrNull()
        _latestTaskUpdate.value = latest
    }

    private suspend fun postHud(onHudUpdate: (String) -> Unit, message: String) {
        withContext(Dispatchers.Main) {
            onHudUpdate(message)
        }
    }

    internal data class ReActStep(
        val thoughtHi: String,
        val op: String,
        val index: Int,
        val text: String,
    )

    companion object {
        private const val MAX_STEPS = 12
        private const val MAX_CONSECUTIVE_FAILURES = 3
        private const val MIN_API_SPACING_MS = 3500L
        private const val RETRY_WAIT_MS = 2000L
        private const val INITIAL_APP_SETTLE_MS = 1800L
        private const val STEP_UI_SETTLE_MS = 900L

        private const val OP_CLICK = "CLICK"
        private const val OP_TYPE = "TYPE"
        private const val OP_SCROLL_DOWN = "SCROLL_DOWN"
        private const val OP_SCROLL_UP = "SCROLL_UP"
        private const val OP_BACK = "BACK"
        private const val OP_OPEN_APP = "OPEN_APP"
        private const val OP_DONE = "DONE"
        private const val OP_ASK_USER = "ASK_USER"

        private val ALLOWED_OPS = setOf(
            OP_CLICK,
            OP_TYPE,
            OP_SCROLL_DOWN,
            OP_SCROLL_UP,
            OP_BACK,
            OP_OPEN_APP,
            OP_DONE,
            OP_ASK_USER,
        )

        private const val SENSITIVE_STOP_MESSAGE_HI =
            "बॉस, आगे पेमेंट या ज़रूरी बटन है। आप खुद चेक करके कन्फ़र्म कर दीजिए।"

        private const val REACT_SYSTEM_INSTRUCTION =
            "You are DAKSH (दक्ष), an autonomous Android UI assistant operating step by step. " +
                "Never click payment, UPI, PIN, OTP, or final order confirmation buttons; instead return op='ASK_USER'. " +
                "Respond ONLY in raw JSON with no markdown fences, matching this exact schema: " +
                "{\"thought_hi\":\"short respectful Hindi/Hinglish status calling user बॉस/सर\",\"op\":\"CLICK|TYPE|SCROLL_DOWN|SCROLL_UP|BACK|OPEN_APP|DONE|ASK_USER\",\"index\":0,\"text\":\"\"}"

        private val _latestTaskUpdate = MutableStateFlow<TaskLogEntry?>(null)
        val latestTaskUpdate: StateFlow<TaskLogEntry?> = _latestTaskUpdate.asStateFlow()
    }
}
