package com.daksh.assistant.agent

import android.content.Context
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.memory.TaskLogEntry
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.voice.FillerVoiceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class DakshTaskLoop(
    context: Context,
    private val brain: GeminiBrainClient,
    private val voice: FillerVoiceEngine,
    private val memoryStore: TaskMemoryStore = TaskMemoryStore(context),
) {

    enum class TaskStatus {
        IDLE,
        THINKING,
        ACTING,
        NEED_USER_INPUT,
        COMPLETED,
        BLOCKED_SENSITIVE,
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isCancelled = AtomicBoolean(false)
    private val isPausedForSteer = AtomicBoolean(false)
    private val pendingSteeringInstructions = ConcurrentLinkedQueue<String>()

    private val _taskStatus = MutableStateFlow(TaskStatus.IDLE)
    val taskStatus: StateFlow<TaskStatus> = _taskStatus.asStateFlow()

    @Volatile
    private var pendingUserInputDeferred: CompletableDeferred<String?>? = null
    private var activeJob: Job? = null
    private var activeTaskId: Long = -1L
    private var currentStepNumber: Int = 0
    private var lastApiCallAtMs: Long = 0L
    private var lastSpokenNarration: String = ""
    private var currentReportToAgentTimeline: Boolean = true

    fun isRunning(): Boolean = activeJob?.isActive == true

    fun isWaitingForUserInput(): Boolean =
        (_taskStatus.value == TaskStatus.NEED_USER_INPUT ||
            _taskStatus.value == TaskStatus.BLOCKED_SENSITIVE) &&
            pendingUserInputDeferred?.isActive == true

    fun setPausedForSteer(paused: Boolean) {
        isPausedForSteer.set(paused)
    }

    fun steerGoal(instruction: String) {
        val cleaned = instruction.trim()
        if (cleaned.isEmpty() || !isRunning()) return
        pendingSteeringInstructions.add(cleaned)
    }

    fun submitUserInput(answer: String) {
        val cleaned = answer.trim()
        val deferred = pendingUserInputDeferred
        pendingUserInputDeferred = null
        if (deferred != null && deferred.isActive) {
            deferred.complete(cleaned.takeIf { it.isNotEmpty() })
        }
    }

    fun cancelUserInput() {
        val deferred = pendingUserInputDeferred
        pendingUserInputDeferred = null
        if (deferred != null && deferred.isActive) {
            deferred.complete(null)
        }
    }

    fun start(
        goal: String,
        initialTargetApp: String = "",
        initialDynamicSay: String = "",
        strictHighQuota: Boolean = false,
        reportToAgentTimeline: Boolean = true,
        startTimelineAtStep: Int = 1,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)? = null,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)? = null,
    ) {
        val cleanedGoal = goal.trim()
        if (cleanedGoal.isEmpty()) return

        stopTask()
        isCancelled.set(false)
        isPausedForSteer.set(false)
        pendingSteeringInstructions.clear()
        currentStepNumber = 0
        lastApiCallAtMs = 0L
        lastSpokenNarration = ""
        currentReportToAgentTimeline = reportToAgentTimeline

        if (reportToAgentTimeline) {
            if (startTimelineAtStep <= 1) {
                AgentTimelineStore.startSession(cleanedGoal, "Flash-3.5")
            }
            AgentTimelineStore.registerActiveController(
                onStop = { stopTask() },
                onReply = { answer -> submitUserInput(answer) },
            )
        }

        val taskId = memoryStore.startTask(cleanedGoal)
        activeTaskId = taskId
        setStatus(TaskStatus.THINKING)
        publishLatestTask(taskId)

        activeJob = scope.launch {
            runLoop(
                taskId = taskId,
                goal = cleanedGoal,
                initialTargetApp = initialTargetApp.trim(),
                initialDynamicSay = initialDynamicSay.trim(),
                strictHighQuota = strictHighQuota,
                reportToAgentTimeline = reportToAgentTimeline,
                startTimelineAtStep = startTimelineAtStep.coerceAtLeast(1),
                onHudUpdate = onHudUpdate,
                onNeedUserInput = onNeedUserInput,
                onTaskFinished = onTaskFinished,
            )
        }
    }

    fun stopTask() {
        isCancelled.set(true)
        isPausedForSteer.set(false)
        pendingSteeringInstructions.clear()
        pendingUserInputDeferred?.cancel()
        pendingUserInputDeferred = null

        val jobToCancel = activeJob
        activeJob = null
        jobToCancel?.cancel()

        val idToStop = activeTaskId
        val wasActive = jobToCancel != null || idToStop > 0L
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
        setStatus(TaskStatus.IDLE)
        if (wasActive && currentReportToAgentTimeline) {
            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
        }
    }

    private suspend fun runLoop(
        taskId: Long,
        goal: String,
        initialTargetApp: String,
        initialDynamicSay: String,
        strictHighQuota: Boolean,
        reportToAgentTimeline: Boolean,
        startTimelineAtStep: Int,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ) {
        val history = mutableListOf<String>()
        var activeGoal = goal
        var consecutiveFailures = 0
        var lastFailedActionSig = ""
        var sameActionFailCount = 0
        var taskEscalationLevel = 0
        var lastModelTag = ""
        var lastErrorNote = ""
        var lastCopiedText = ""

        var nextTimelineStep = startTimelineAtStep

        try {
            // Smart Mic Rule: Keep mic OFF while opening apps, clicking, loading, or scrolling
            voice.stopListening()

            val inlineQuery = LocalCommandParser.extractSearchQueryForAppTask(goal, initialTargetApp)
            val isChromeLaunch = initialTargetApp.equals("chrome", ignoreCase = true) ||
                initialTargetApp.equals("browser", ignoreCase = true)
            val displayApp = LocalCommandParser.getDisplayNameForApp(initialTargetApp)

            val title = UserPrefs.getUserTitle(appContext)
            val initialPersona = PersonaRegistry.getActivePersona(appContext)
            if (initialTargetApp.isNotEmpty()) {
                setStatus(TaskStatus.ACTING)
                val openStepNo = nextTimelineStep++
                if (isChromeLaunch && !inlineQuery.isNullOrBlank()) {
                    val narration = initialDynamicSay.ifBlank { "$title, Chrome खोल दिया, अब $inlineQuery सर्च कर रहा हूँ।" }
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.RUNNING, "Flash-3.5", narration)
                    }
                    val launchMsg = IntentActionRouter.execute(
                        context = appContext,
                        action = DakshAction(
                            replyHi = narration,
                            action = GeminiBrainClient.ACTION_CHROME,
                            target = inlineQuery,
                            needsConfirm = false,
                        ),
                        userPrompt = goal,
                    )
                    history.add("OPEN_CHROME('$inlineQuery') -> $launchMsg")
                    updateMemory(taskId, 0, "Chrome: $inlineQuery", TaskMemoryStore.STATUS_ACTING)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.COMPLETED, "Flash-3.5", narration)
                    }
                    postHud(onHudUpdate, narration)
                    speakStepNarration(narration)
                    delay(initialPersona.appLaunchSettleMs)
                } else {
                    val preNarration = initialDynamicSay.ifBlank { "जी $title, $displayApp खोल रहा हूँ।" }
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.RUNNING, "Flash-3.5", preNarration)
                    }
                    val launchMsg = IntentActionRouter.execute(
                        context = appContext,
                        action = DakshAction(
                            replyHi = preNarration,
                            action = GeminiBrainClient.ACTION_APP_TASK,
                            target = initialTargetApp,
                            needsConfirm = false,
                        ),
                        userPrompt = goal,
                    )
                    val launchFailed = launchMsg.contains("इंस्टॉल नहीं") ||
                        launchMsg.contains("खुल नहीं सका") ||
                        launchMsg.contains("साफ़ नहीं मिला")
                    if (launchFailed) {
                        updateMemory(taskId, 0, launchMsg, TaskMemoryStore.STATUS_STOPPED)
                        activeTaskId = -1L
                        setStatus(TaskStatus.IDLE)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.BLOCKED, "Flash-3.5", launchMsg)
                            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
                        }
                        postHud(onHudUpdate, launchMsg)
                        voice.speakAndAwait(launchMsg)
                        notifyFinished(onTaskFinished, false)
                        return
                    }
                    val openNarration = initialDynamicSay.ifBlank {
                        if (!inlineQuery.isNullOrBlank()) {
                            "$title, $displayApp खोल दिया, अब $inlineQuery सर्च कर रहा हूँ।"
                        } else {
                            "$title, $displayApp खोल दिया, अब स्क्रीन देख रहा हूँ।"
                        }
                    }
                    history.add("OPEN_APP('$displayApp') -> $launchMsg")
                    updateMemory(taskId, 0, "OPEN_APP $displayApp", TaskMemoryStore.STATUS_ACTING)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.COMPLETED, "Flash-3.5", openNarration)
                    }
                    postHud(onHudUpdate, openNarration)
                    speakStepNarration(openNarration)
                    delay(initialPersona.appLaunchSettleMs)
                }
            } else if (initialDynamicSay.isNotBlank()) {
                if (reportToAgentTimeline && startTimelineAtStep <= 1) {
                    val introStep = nextTimelineStep++
                    AgentTimelineStore.upsertStep(introStep, AgentStepStatus.COMPLETED, "Flash-3.5", initialDynamicSay)
                }
                postHud(onHudUpdate, initialDynamicSay)
                speakStepNarration(initialDynamicSay)
            }

            val initialService = DakshAccessibilityService.instance
            if (initialService == null) {
                val msg = "$title, ऑटो क्लिकिंग के लिए Settings में Accessibility Service चालू करें।"
                updateMemory(taskId, 0, "Waiting for AccessibilityService", TaskMemoryStore.STATUS_PAUSED_CONFIRM)
                activeTaskId = -1L
                setStatus(TaskStatus.IDLE)
                if (reportToAgentTimeline) {
                    AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = "Flash-3.5")
                }
                postHud(onHudUpdate, msg)
                voice.speakAndAwait(msg)
                notifyFinished(onTaskFinished, false)
                return
            }

            // Fast first-step in-app search for shopping/browse tasks (e.g. "Meesho खोलो और ब्लैक हुडी सर्च करो")
            if (!isChromeLaunch && !inlineQuery.isNullOrBlank() && !isCancelled.get()) {
                val searchOk = performInAppSearchAwait(initialService, inlineQuery)
                if (searchOk) {
                    val searchedMsg = "$displayApp खोल दिया, $inlineQuery सर्च कर दिया $title।"
                    val searchStep = nextTimelineStep++
                    history.add("IN_APP_SEARCH('$inlineQuery') -> OK")
                    updateMemory(taskId, 0, "Search '$inlineQuery'", TaskMemoryStore.STATUS_ACTING)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(searchStep, AgentStepStatus.COMPLETED, "Flash-3.5", searchedMsg)
                    }
                    postHud(onHudUpdate, searchedMsg)
                    speakStepNarration(searchedMsg)
                    delay(initialPersona.appLaunchSettleMs)
                    if (!brain.hasApiKey()) {
                        updateMemory(taskId, 1, "Search completed offline", TaskMemoryStore.STATUS_COMPLETED)
                        activeTaskId = -1L
                        setStatus(TaskStatus.COMPLETED)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = null)
                        }
                        voice.speakAndAwait(searchedMsg)
                        notifyFinished(onTaskFinished, true)
                        return
                    }
                }
            }

            if (!brain.hasApiKey()) {
                if (isChromeLaunch && !inlineQuery.isNullOrBlank()) {
                    val doneMsg = "$title, Chrome खोल दिया, $inlineQuery सर्च कर दिया।"
                    updateMemory(taskId, 1, "Chrome search opened", TaskMemoryStore.STATUS_COMPLETED)
                    activeTaskId = -1L
                    setStatus(TaskStatus.COMPLETED)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = doneMsg, modelBadge = "Flash-3.5")
                    }
                    postHud(onHudUpdate, doneMsg)
                    voice.speakAndAwait(doneMsg)
                    notifyFinished(onTaskFinished, true)
                    return
                }
                val noKeyMsg = "$title, ऐप खोल दिया है। आगे के स्मार्ट स्टेप्स के लिए Settings में Gemini API Key सेव करें।"
                updateMemory(taskId, 0, "API key required for screen loop", TaskMemoryStore.STATUS_STOPPED)
                activeTaskId = -1L
                setStatus(TaskStatus.IDLE)
                if (reportToAgentTimeline) {
                    AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = noKeyMsg, modelBadge = "Flash-3.5")
                }
                postHud(onHudUpdate, noKeyMsg)
                voice.speakAndAwait(noKeyMsg)
                notifyFinished(onTaskFinished, false)
                return
            }

            for (step in 1..MAX_STEPS) {
                waitWhilePausedForSteer()
                if (isCancelled.get() || !scope.isActive) {
                    markStopped(taskId, step - 1, "Cancelled")
                    return
                }
                currentStepNumber = step
                val timelineStepNo = nextTimelineStep
                // Keep microphone OFF during screen reading, AI thinking, clicking, loading, and scrolling
                voice.stopListening()

                val service = DakshAccessibilityService.instance
                if (service == null) {
                    val msg = "$title, Accessibility Service बंद हो गई है। कृपया दोबारा चालू करें।"
                    updateMemory(taskId, step, "AccessibilityService lost", TaskMemoryStore.STATUS_PAUSED_CONFIRM)
                    activeTaskId = -1L
                    setStatus(TaskStatus.IDLE)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = lastModelTag.ifBlank { "Flash-3.5" })
                    }
                    postHud(onHudUpdate, msg)
                    voice.speakAndAwait(msg)
                    notifyFinished(onTaskFinished, false)
                    return
                }

                while (true) {
                    val steer = pendingSteeringInstructions.poll() ?: break
                    activeGoal = "$goal | User steering: $steer"
                    history.add("USER STEERING -> $steer")
                    updateMemory(taskId, step, "STEER: ${steer.take(32)}", TaskMemoryStore.STATUS_THINKING)
                    consecutiveFailures = 0
                }

                setStatus(TaskStatus.THINKING)
                updateMemory(taskId, step, "THINKING", TaskMemoryStore.STATUS_THINKING)
                val expectedBadge = badgeForEscalation(taskEscalationLevel)
                if (reportToAgentTimeline) {
                    AgentTimelineStore.upsertStep(
                        stepNumber = timelineStepNo,
                        status = AgentStepStatus.RUNNING,
                        modelBadge = expectedBadge,
                        narration = "स्क्रीन पढ़कर अगला कदम तय कर रहा हूँ...",
                    )
                }

                val screenDump = service.dumpScreenElements()

                val elapsed = System.currentTimeMillis() - lastApiCallAtMs
                if (lastApiCallAtMs > 0L && elapsed < MIN_API_SPACING_MS) {
                    delay(MIN_API_SPACING_MS - elapsed)
                }

                waitWhilePausedForSteer()
                if (isCancelled.get()) {
                    markStopped(taskId, step, "Cancelled before API call")
                    return
                }

                val persona = PersonaRegistry.getActivePersona(appContext)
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
                    systemInstructionText = buildTaskSystemInstruction(persona),
                    userText = stepPrompt,
                    escalationLevel = taskEscalationLevel,
                    strictHighQuota = strictHighQuota,
                    onModelUsed = { tag -> lastModelTag = tag },
                    onStatus = { status ->
                        if (status == GeminiBrainClient.STATUS_RETRYING) {
                            onHudUpdate("नेट धीमा है, फिर से प्रयास...")
                        }
                    },
                    onResult = { raw ->
                        rawJsonResponse = raw
                    },
                )

                waitWhilePausedForSteer()
                if (isCancelled.get()) {
                    markStopped(taskId, step, "Cancelled after API call")
                    return
                }

                val stepBadge = lastModelTag.ifBlank { expectedBadge }
                val decision = parseStepDecision(rawJsonResponse)
                if (decision == null) {
                    consecutiveFailures += 1
                    taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                    lastErrorNote = "Previous model response was empty or invalid JSON."
                    updateMemory(taskId, step, formatWithModelTag("Invalid step JSON (retry)", lastModelTag), TaskMemoryStore.STATUS_THINKING)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(
                            stepNumber = timelineStepNo,
                            status = AgentStepStatus.RUNNING,
                            modelBadge = badgeForEscalation(taskEscalationLevel),
                            narration = "जवाब साफ़ नहीं मिला, बेहतर मॉडल से दोबारा कोशिश कर रहा हूँ...",
                        )
                    }
                    if (consecutiveFailures >= MAX_SAME_ACTION_FAILURES) {
                        val failMsg = "$title, आगे का कदम तय नहीं हो सका। कृपया दोबारा कोशिश करें।"
                        updateMemory(taskId, step, formatWithModelTag("Failed after retries", lastModelTag), TaskMemoryStore.STATUS_STOPPED)
                        activeTaskId = -1L
                        setStatus(TaskStatus.IDLE)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.BLOCKED, stepBadge, failMsg)
                            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
                        }
                        postHud(onHudUpdate, failMsg)
                        voice.speakAndAwait(failMsg)
                        notifyFinished(onTaskFinished, false)
                        return
                    }
                    delay(RETRY_WAIT_MS)
                    continue
                }

                val hudSay = decision.say.ifBlank { "कदम $timelineStepNo चल रहा है..." }
                postHud(onHudUpdate, hudSay)
                if (reportToAgentTimeline) {
                    AgentTimelineStore.upsertStep(
                        stepNumber = timelineStepNo,
                        status = AgentStepStatus.RUNNING,
                        modelBadge = stepBadge,
                        narration = hudSay,
                    )
                }

                // Hard in-screen safety lock before executing any step
                if (decision.action == ACTION_BLOCKED || isDecisionSensitive(decision)) {
                    val resumed = triggerBlockedSensitive(
                        taskId = taskId,
                        step = step,
                        timelineStepNo = timelineStepNo,
                        modelBadge = stepBadge,
                        history = history,
                        reportToAgentTimeline = reportToAgentTimeline,
                        onHudUpdate = onHudUpdate,
                        onNeedUserInput = onNeedUserInput,
                        onTaskFinished = onTaskFinished,
                    )
                    if (resumed != null) {
                        activeGoal = "$goal | User confirmed after manual step: $resumed"
                        consecutiveFailures = 0
                        lastFailedActionSig = ""
                        sameActionFailCount = 0
                        nextTimelineStep += 1
                        delay(450L)
                        continue
                    }
                    return
                }

                var shouldAdvanceTimelineStep = true
                when (decision.action) {
                    ACTION_DONE -> {
                        val doneSummary = decision.say.ifBlank { "जी $title, आपका काम पूरा हो गया है।" }
                        updateMemory(taskId, step, "DONE", TaskMemoryStore.STATUS_COMPLETED)
                        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, doneSummary)
                        activeTaskId = -1L
                        setStatus(TaskStatus.COMPLETED)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, doneSummary)
                            AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = null)
                        }
                        postHud(onHudUpdate, doneSummary)
                        voice.speakAndAwait(doneSummary)
                        notifyFinished(onTaskFinished, true)
                        return
                    }

                    ACTION_ASK_USER -> {
                        val question = decision.say.ifBlank { "$title, आगे कौन-सा विकल्प चुनूँ?" }
                        setStatus(TaskStatus.NEED_USER_INPUT)
                        updateMemory(taskId, step, "ASK_USER: ${question.take(40)}", TaskMemoryStore.STATUS_NEED_USER_INPUT)
                        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, question)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.setWaitingForUser(
                                stepNumber = timelineStepNo,
                                question = question,
                                modelBadge = stepBadge,
                                blockedSensitive = false,
                            )
                        }
                        postHud(onHudUpdate, question)

                        // Smart Mic Rule: Wait until TTS COMPLETES speaking before turning ON mic!
                        voice.speakAndAwait(question)

                        if (isCancelled.get() || !scope.isActive) {
                            markStopped(taskId, step, "Cancelled during question")
                            return
                        }

                        if (onNeedUserInput == null && !reportToAgentTimeline) {
                            activeTaskId = -1L
                            notifyFinished(onTaskFinished, false)
                            return
                        }

                        val deferred = CompletableDeferred<String?>()
                        pendingUserInputDeferred = deferred
                        if (onNeedUserInput != null) {
                            withContext(Dispatchers.Main) {
                                if (!isCancelled.get()) {
                                    onNeedUserInput(question)
                                } else if (deferred.isActive) {
                                    deferred.complete(null)
                                }
                            }
                        }

                        val userReply = try {
                            withTimeoutOrNull(USER_INPUT_TIMEOUT_MS) { deferred.await() }
                        } finally {
                            pendingUserInputDeferred = null
                        }

                        if (isCancelled.get() || userReply.isNullOrBlank()) {
                            markStopped(taskId, step, "User ended input")
                            notifyFinished(onTaskFinished, false)
                            return
                        }

                        // Turn mic OFF cleanly, record user's choice, and resume loop!
                        voice.stopListening()
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.resumeAfterUserInput(
                                stepNumber = timelineStepNo,
                                userAnswer = userReply,
                                modelBadge = stepBadge,
                            )
                        }
                        consecutiveFailures = 0
                        lastFailedActionSig = ""
                        sameActionFailCount = 0
                        activeGoal = "$goal | Latest user choice: $userReply"
                        history.add("ASK_USER('$question') -> USER CHOICE: '$userReply'")
                        setStatus(TaskStatus.THINKING)
                        updateMemory(taskId, step, "CHOICE: ${userReply.take(32)}", TaskMemoryStore.STATUS_THINKING)
                        nextTimelineStep += 1
                        delay(450L)
                        continue
                    }

                    ACTION_CLICK -> {
                        setStatus(TaskStatus.ACTING)
                        val actionSig = "CLICK:${decision.target.trim().lowercase()}"
                        val resolvedIdx = resolveTargetIndex(service, decision.target)
                        if (resolvedIdx == null) {
                            // Layer 2: Gemma 4 Smart Button Picker fallback on compact clickable node list
                            val (compactDump, compactNodes) = service.dumpClickableNodesCompact()
                            var pickerBadge = stepBadge
                            val pickedIndex = if (compactDump.isNotBlank() && compactNodes.isNotEmpty()) {
                                withTimeoutOrNull(4500L) {
                                    brain.pickClickableNodeIndex(
                                        goal = "$activeGoal | click target: ${decision.target}",
                                        compactNodes = compactDump,
                                        escalationLevel = taskEscalationLevel,
                                        strictHighQuota = strictHighQuota,
                                        onModelUsed = { tag -> pickerBadge = tag },
                                    )
                                }
                            } else {
                                null
                            }
                            val pickedNode = pickedIndex?.let { compactNodes.getOrNull(it) }
                            if (pickedNode != null) {
                                speakStepNarration(decision.say)
                                val smartResult = service.clickDirectNodeSafe(pickedNode)
                                if (smartResult == DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE) {
                                    val resumed = triggerBlockedSensitive(
                                        taskId, step, timelineStepNo, pickerBadge, history,
                                        reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
                                    )
                                    if (resumed != null) {
                                        activeGoal = "$goal | User confirmed after manual step: $resumed"
                                        consecutiveFailures = 0
                                        lastFailedActionSig = ""
                                        sameActionFailCount = 0
                                        nextTimelineStep += 1
                                        delay(450L)
                                        continue
                                    }
                                    return
                                }
                                if (smartResult == DakshAccessibilityService.RESULT_CLICKED) {
                                    consecutiveFailures = 0
                                    lastFailedActionSig = ""
                                    sameActionFailCount = 0
                                    taskEscalationLevel = 0
                                    history.add("CLICK_SMART[$pickedIndex '${decision.target}'] -> OK")
                                    updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "SMART CLICK [$pickedIndex]" }, pickerBadge), TaskMemoryStore.STATUS_ACTING)
                                    if (reportToAgentTimeline) {
                                        AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, pickerBadge, hudSay)
                                    }
                                } else {
                                    consecutiveFailures += 1
                                    taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                                    if (lastFailedActionSig == actionSig) {
                                        sameActionFailCount += 1
                                    } else {
                                        lastFailedActionSig = actionSig
                                        sameActionFailCount = 1
                                    }
                                    lastErrorNote = "Smart click[$pickedIndex] failed ($smartResult)."
                                    history.add("CLICK_SMART[$pickedIndex] -> $smartResult")
                                    updateMemory(taskId, step, "SMART CLICK FAILED", TaskMemoryStore.STATUS_ACTING)
                                    shouldAdvanceTimelineStep = false
                                    attemptAlternateRecovery(service, sameActionFailCount)
                                }
                            } else {
                                consecutiveFailures += 1
                                taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                                if (lastFailedActionSig == actionSig) {
                                    sameActionFailCount += 1
                                } else {
                                    lastFailedActionSig = actionSig
                                    sameActionFailCount = 1
                                }
                                lastErrorNote = "Target '${decision.target}' was not found on screen."
                                history.add("CLICK('${decision.target}') -> NOT_FOUND")
                                updateMemory(taskId, step, formatWithModelTag("Target not found", stepBadge), TaskMemoryStore.STATUS_ACTING)
                                shouldAdvanceTimelineStep = false
                                attemptAlternateRecovery(service, sameActionFailCount)
                            }
                        } else {
                            if (service.isSensitiveNodeAt(resolvedIdx)) {
                                val resumed = triggerBlockedSensitive(
                                    taskId, step, timelineStepNo, stepBadge, history,
                                    reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
                                )
                                if (resumed != null) {
                                    activeGoal = "$goal | User confirmed after manual step: $resumed"
                                    consecutiveFailures = 0
                                    lastFailedActionSig = ""
                                    sameActionFailCount = 0
                                    nextTimelineStep += 1
                                    delay(450L)
                                    continue
                                }
                                return
                            }
                            speakStepNarration(decision.say)
                            val clickResult = service.clickNodeSafe(resolvedIdx)
                            if (clickResult == DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE) {
                                val resumed = triggerBlockedSensitive(
                                    taskId, step, timelineStepNo, stepBadge, history,
                                    reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
                                )
                                if (resumed != null) {
                                    activeGoal = "$goal | User confirmed after manual step: $resumed"
                                    consecutiveFailures = 0
                                    lastFailedActionSig = ""
                                    sameActionFailCount = 0
                                    nextTimelineStep += 1
                                    delay(450L)
                                    continue
                                }
                                return
                            }
                            if (clickResult == DakshAccessibilityService.RESULT_CLICKED) {
                                consecutiveFailures = 0
                                lastFailedActionSig = ""
                                sameActionFailCount = 0
                                taskEscalationLevel = 0
                                history.add("CLICK[$resolvedIdx '${decision.target}'] -> OK")
                                updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "CLICK [$resolvedIdx]" }, stepBadge), TaskMemoryStore.STATUS_ACTING)
                                if (reportToAgentTimeline) {
                                    AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, hudSay)
                                }
                            } else {
                                consecutiveFailures += 1
                                taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                                if (lastFailedActionSig == actionSig) {
                                    sameActionFailCount += 1
                                } else {
                                    lastFailedActionSig = actionSig
                                    sameActionFailCount = 1
                                }
                                lastErrorNote = "CLICK[$resolvedIdx] failed ($clickResult); tried alternate move."
                                history.add("CLICK[$resolvedIdx] -> $clickResult")
                                updateMemory(taskId, step, "CLICK [$resolvedIdx] FAILED", TaskMemoryStore.STATUS_ACTING)
                                shouldAdvanceTimelineStep = false
                                attemptAlternateRecovery(service, sameActionFailCount)
                            }
                        }
                    }

                    ACTION_TYPE -> {
                        setStatus(TaskStatus.ACTING)
                        val actionSig = "TYPE:${decision.target.trim().lowercase()}:${decision.text.trim().lowercase().take(24)}"
                        val resolvedIdx = resolveTargetIndex(service, decision.target)
                        if (resolvedIdx == null) {
                            consecutiveFailures += 1
                            taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                            if (lastFailedActionSig == actionSig) {
                                sameActionFailCount += 1
                            } else {
                                lastFailedActionSig = actionSig
                                sameActionFailCount = 1
                            }
                            lastErrorNote = "Editable field '${decision.target}' not found on screen."
                            history.add("TYPE('${decision.target}') -> NOT_FOUND")
                            updateMemory(taskId, step, formatWithModelTag("Input field not found", stepBadge), TaskMemoryStore.STATUS_ACTING)
                            shouldAdvanceTimelineStep = false
                            attemptAlternateRecovery(service, sameActionFailCount)
                        } else {
                            if (service.isSensitiveNodeAt(resolvedIdx)) {
                                val resumed = triggerBlockedSensitive(
                                    taskId, step, timelineStepNo, stepBadge, history,
                                    reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
                                )
                                if (resumed != null) {
                                    activeGoal = "$goal | User confirmed after manual step: $resumed"
                                    consecutiveFailures = 0
                                    lastFailedActionSig = ""
                                    sameActionFailCount = 0
                                    nextTimelineStep += 1
                                    delay(450L)
                                    continue
                                }
                                return
                            }
                            speakStepNarration(decision.say)
                            val shouldSubmit = service.isSearchField(resolvedIdx) ||
                                looksLikeSearchIntent(activeGoal, decision.say)
                            val ok = service.typeText(resolvedIdx, decision.text, submit = shouldSubmit)
                            if (ok) {
                                if (shouldSubmit) {
                                    delay(450L)
                                    withContext(Dispatchers.Main) {
                                        service.tryClickSubmitSearchOnScreen()
                                    }
                                }
                                consecutiveFailures = 0
                                lastFailedActionSig = ""
                                sameActionFailCount = 0
                                taskEscalationLevel = 0
                                history.add("TYPE[$resolvedIdx, '${decision.text.take(24)}'] -> OK")
                                updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "TYPE '${decision.text.take(24)}'" }, stepBadge), TaskMemoryStore.STATUS_ACTING)
                                if (reportToAgentTimeline) {
                                    AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, hudSay)
                                }
                            } else {
                                consecutiveFailures += 1
                                taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                                if (lastFailedActionSig == actionSig) {
                                    sameActionFailCount += 1
                                } else {
                                    lastFailedActionSig = actionSig
                                    sameActionFailCount = 1
                                }
                                lastErrorNote = "TYPE[$resolvedIdx] failed; waiting and retrying."
                                history.add("TYPE[$resolvedIdx] -> FAILED")
                                updateMemory(taskId, step, "TYPE FAILED", TaskMemoryStore.STATUS_ACTING)
                                shouldAdvanceTimelineStep = false
                                attemptAlternateRecovery(service, sameActionFailCount)
                            }
                        }
                    }

                    ACTION_SCROLL -> {
                        setStatus(TaskStatus.ACTING)
                        val dir = if (decision.target.contains("up", ignoreCase = true) ||
                            decision.target.contains("ऊपर")
                        ) {
                            "UP"
                        } else {
                            "DOWN"
                        }
                        val actionSig = "SCROLL:$dir"
                        speakStepNarration(decision.say)
                        val ok = service.scroll(dir)
                        if (ok) {
                            consecutiveFailures = 0
                            lastFailedActionSig = ""
                            sameActionFailCount = 0
                            taskEscalationLevel = 0
                            if (reportToAgentTimeline) {
                                AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, hudSay)
                            }
                        } else {
                            consecutiveFailures += 1
                            taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                            if (lastFailedActionSig == actionSig) {
                                sameActionFailCount += 1
                            } else {
                                lastFailedActionSig = actionSig
                                sameActionFailCount = 1
                            }
                            shouldAdvanceTimelineStep = false
                        }
                        history.add("SCROLL_$dir -> ${if (ok) "OK" else "FAILED"}")
                        updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "SCROLL_$dir" }, stepBadge), TaskMemoryStore.STATUS_ACTING)
                        if (!ok) {
                            lastErrorNote = "SCROLL_$dir failed."
                            delay(RETRY_WAIT_MS)
                        }
                    }

                    ACTION_BACK -> {
                        setStatus(TaskStatus.ACTING)
                        val actionSig = "BACK"
                        speakStepNarration(decision.say)
                        val ok = service.performGlobal("BACK")
                        if (ok) {
                            consecutiveFailures = 0
                            lastFailedActionSig = ""
                            sameActionFailCount = 0
                            taskEscalationLevel = 0
                            if (reportToAgentTimeline) {
                                AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, hudSay)
                            }
                        } else {
                            consecutiveFailures += 1
                            taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                            if (lastFailedActionSig == actionSig) {
                                sameActionFailCount += 1
                            } else {
                                lastFailedActionSig = actionSig
                                sameActionFailCount = 1
                            }
                            shouldAdvanceTimelineStep = false
                        }
                        history.add("BACK -> ${if (ok) "OK" else "FAILED"}")
                        updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "BACK" }, stepBadge), TaskMemoryStore.STATUS_ACTING)
                    }

                    ACTION_OPEN_APP, ACTION_SWITCH_APP -> {
                        setStatus(TaskStatus.ACTING)
                        val appToOpen = decision.target.ifBlank { decision.text }
                        val switchNarration = decision.say.ifBlank { "$title, अब $appToOpen खोल रहा हूँ।" }
                        postHud(onHudUpdate, switchNarration)
                        speakStepNarration(switchNarration)
                        val msg = IntentActionRouter.execute(
                            context = appContext,
                            action = DakshAction(
                                replyHi = hudSay,
                                action = LocalCommandParser.ACTION_OPEN_APP,
                                target = appToOpen,
                                needsConfirm = false,
                            ),
                            userPrompt = goal,
                        )
                        consecutiveFailures = 0
                        lastFailedActionSig = ""
                        sameActionFailCount = 0
                        history.add("SWITCH_APP('$appToOpen') -> $msg")
                        updateMemory(taskId, step, formatWithModelTag(switchNarration, stepBadge), TaskMemoryStore.STATUS_ACTING)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, switchNarration)
                        }
                        delay(persona.appLaunchSettleMs)
                    }

                    ACTION_COPY_TEXT -> {
                        setStatus(TaskStatus.ACTING)
                        val candidateFromTarget = resolveTargetIndex(service, decision.target)
                            ?.let { service.getNodeTextAt(it) }
                        val textToCopy = when {
                            decision.text.isNotBlank() &&
                                !decision.text.equals("SCREEN", ignoreCase = true) &&
                                !decision.text.equals("LAST_REPLY", ignoreCase = true) -> decision.text
                            !candidateFromTarget.isNullOrBlank() -> candidateFromTarget
                            else -> service.getLatestAssistantTextOnScreen().orEmpty()
                        }.trim()

                        val copiedOk = textToCopy.isNotEmpty() && withContext(Dispatchers.Main) {
                            service.copyToClipboard(textToCopy, label = "DAKSH")
                        }
                        if (copiedOk) {
                            lastCopiedText = textToCopy
                            consecutiveFailures = 0
                            lastFailedActionSig = ""
                            sameActionFailCount = 0
                            taskEscalationLevel = 0
                            val sayCopy = decision.say.ifBlank { "$title, टेक्स्ट कॉपी कर लिया है।" }
                            postHud(onHudUpdate, sayCopy)
                            speakStepNarration(sayCopy)
                            history.add("COPY_TEXT -> OK (${textToCopy.length} chars)")
                            updateMemory(taskId, step, formatWithModelTag(sayCopy, stepBadge), TaskMemoryStore.STATUS_ACTING)
                            if (reportToAgentTimeline) {
                                AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, sayCopy)
                            }
                        } else {
                            consecutiveFailures += 1
                            lastErrorNote = "No visible text could be copied from screen."
                            history.add("COPY_TEXT -> FAILED")
                            updateMemory(taskId, step, formatWithModelTag("Copy failed", stepBadge), TaskMemoryStore.STATUS_ACTING)
                            shouldAdvanceTimelineStep = false
                            delay(RETRY_WAIT_MS)
                        }
                    }

                    ACTION_PASTE_CLIPBOARD -> {
                        setStatus(TaskStatus.ACTING)
                        val actionSig = "PASTE:${decision.target.trim().lowercase()}"
                        val resolvedIdx = resolveTargetIndex(service, decision.target)
                            ?: service.findBestEditableNodeIndex()
                        if (resolvedIdx == null) {
                            consecutiveFailures += 1
                            taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                            if (lastFailedActionSig == actionSig) {
                                sameActionFailCount += 1
                            } else {
                                lastFailedActionSig = actionSig
                                sameActionFailCount = 1
                            }
                            lastErrorNote = "No editable field found to paste clipboard text."
                            history.add("PASTE_CLIPBOARD -> NOT_FOUND")
                            updateMemory(taskId, step, formatWithModelTag("Paste field not found", stepBadge), TaskMemoryStore.STATUS_ACTING)
                            shouldAdvanceTimelineStep = false
                            attemptAlternateRecovery(service, sameActionFailCount)
                        } else {
                            if (service.isSensitiveNodeAt(resolvedIdx)) {
                                val resumed = triggerBlockedSensitive(
                                    taskId, step, timelineStepNo, stepBadge, history,
                                    reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
                                )
                                if (resumed != null) {
                                    activeGoal = "$goal | User confirmed after manual step: $resumed"
                                    consecutiveFailures = 0
                                    lastFailedActionSig = ""
                                    sameActionFailCount = 0
                                    nextTimelineStep += 1
                                    delay(450L)
                                    continue
                                }
                                return
                            }
                            val fallbackClip = decision.text.ifBlank { lastCopiedText }
                            val pastedOk = withContext(Dispatchers.Main) {
                                service.pasteClipboardIntoNode(resolvedIdx, fallbackText = fallbackClip)
                            }
                            if (pastedOk) {
                                consecutiveFailures = 0
                                lastFailedActionSig = ""
                                sameActionFailCount = 0
                                taskEscalationLevel = 0
                                val sayPaste = decision.say.ifBlank { "$title, कॉपी किया हुआ प्रॉम्प्ट पेस्ट कर दिया।" }
                                postHud(onHudUpdate, sayPaste)
                                speakStepNarration(sayPaste)
                                history.add("PASTE_CLIPBOARD[$resolvedIdx] -> OK")
                                updateMemory(taskId, step, formatWithModelTag(sayPaste, stepBadge), TaskMemoryStore.STATUS_ACTING)
                                if (reportToAgentTimeline) {
                                    AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, sayPaste)
                                }
                            } else {
                                consecutiveFailures += 1
                                taskEscalationLevel = (taskEscalationLevel + 1).coerceAtMost(2)
                                if (lastFailedActionSig == actionSig) {
                                    sameActionFailCount += 1
                                } else {
                                    lastFailedActionSig = actionSig
                                    sameActionFailCount = 1
                                }
                                lastErrorNote = "PASTE_CLIPBOARD[$resolvedIdx] failed."
                                history.add("PASTE_CLIPBOARD[$resolvedIdx] -> FAILED")
                                updateMemory(taskId, step, formatWithModelTag("Paste failed", stepBadge), TaskMemoryStore.STATUS_ACTING)
                                shouldAdvanceTimelineStep = false
                                attemptAlternateRecovery(service, sameActionFailCount)
                            }
                        }
                    }
                }

                if (sameActionFailCount >= MAX_SAME_ACTION_FAILURES) {
                    val failMsg = "$title, यही एक्शन लगातार 3 बार पूरा नहीं हुआ। कृपया स्क्रीन देख लें।"
                    updateMemory(taskId, step, "Stopped: same action failed 3x", TaskMemoryStore.STATUS_STOPPED)
                    activeTaskId = -1L
                    setStatus(TaskStatus.IDLE)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.BLOCKED, stepBadge, failMsg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
                    }
                    postHud(onHudUpdate, failMsg)
                    voice.speakAndAwait(failMsg)
                    notifyFinished(onTaskFinished, false)
                    return
                }

                if (shouldAdvanceTimelineStep) {
                    nextTimelineStep += 1
                }
                delay(persona.taskPollDelayMs)
            }

            val limitMsg = "$title, मैंने $MAX_STEPS कदम पूरे कर लिए हैं। आगे कुछ और करना हो तो बताइए।"
            updateMemory(taskId, MAX_STEPS, "Finished 60 steps", TaskMemoryStore.STATUS_STOPPED)
            activeTaskId = -1L
            setStatus(TaskStatus.IDLE)
            if (reportToAgentTimeline) {
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = limitMsg, modelBadge = lastModelTag.ifBlank { "Flash-3.5" })
            }
            postHud(onHudUpdate, limitMsg)
            voice.speakAndAwait(limitMsg)
            notifyFinished(onTaskFinished, false)
        } catch (_: CancellationException) {
            markStopped(taskId, currentStepNumber, "Cancelled")
        } catch (e: Exception) {
            val errMsg = "${UserPrefs.getUserTitle(appContext)}, टास्क लूप में त्रुटि आई: ${e.localizedMessage ?: "error"}"
            updateMemory(taskId, currentStepNumber, "Error: ${e.localizedMessage.orEmpty()}", TaskMemoryStore.STATUS_STOPPED)
            activeTaskId = -1L
            setStatus(TaskStatus.IDLE)
            if (reportToAgentTimeline) {
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = errMsg, modelBadge = lastModelTag.ifBlank { "Flash-3.5" })
            }
            postHud(onHudUpdate, errMsg)
            voice.speakAndAwait(errMsg)
            notifyFinished(onTaskFinished, false)
        }
    }

    private suspend fun triggerBlockedSensitive(
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        modelBadge: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): String? {
        setStatus(TaskStatus.BLOCKED_SENSITIVE)
        updateMemory(
            taskId,
            step,
            "BLOCKED_SENSITIVE",
            TaskMemoryStore.STATUS_BLOCKED_SENSITIVE,
        )
        val stopMsg = sensitiveStopMessage(appContext)
        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, stopMsg)
        if (reportToAgentTimeline) {
            AgentTimelineStore.setWaitingForUser(
                stepNumber = timelineStepNo,
                question = stopMsg,
                modelBadge = modelBadge,
                blockedSensitive = true,
            )
        }
        postHud(onHudUpdate, stopMsg)
        voice.speakAndAwait(stopMsg)

        if (isCancelled.get() || !scope.isActive) {
            markStopped(taskId, step, "Cancelled during sensitive check")
            return null
        }

        if (onNeedUserInput != null || reportToAgentTimeline) {
            val deferred = CompletableDeferred<String?>()
            pendingUserInputDeferred = deferred
            if (onNeedUserInput != null) {
                withContext(Dispatchers.Main) {
                    if (!isCancelled.get()) {
                        onNeedUserInput(stopMsg)
                    } else if (deferred.isActive) {
                        deferred.complete(null)
                    }
                }
            }
            val reply = try {
                withTimeoutOrNull(USER_INPUT_TIMEOUT_MS) { deferred.await() }
            } finally {
                pendingUserInputDeferred = null
            }
            if (!isCancelled.get() && !reply.isNullOrBlank()) {
                voice.stopListening()
                if (reportToAgentTimeline) {
                    AgentTimelineStore.resumeAfterUserInput(timelineStepNo, reply, modelBadge)
                }
                history.add("BLOCKED_SENSITIVE -> USER CONFIRMED: '$reply'")
                setStatus(TaskStatus.THINKING)
                updateMemory(taskId, step, "USER CONFIRMED", TaskMemoryStore.STATUS_THINKING)
                return reply
            }
        }

        activeTaskId = -1L
        setStatus(TaskStatus.BLOCKED_SENSITIVE)
        if (reportToAgentTimeline) {
            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
        }
        notifyFinished(onTaskFinished, false)
        return null
    }

    private suspend fun performInAppSearchAwait(
        service: DakshAccessibilityService,
        query: String,
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            try {
                service.searchInCurrentApp(query) { ok ->
                    if (deferred.isActive) {
                        deferred.complete(ok)
                    }
                }
            } catch (_: Exception) {
                if (deferred.isActive) deferred.complete(false)
            }
        }
        return withTimeoutOrNull(2600L) { deferred.await() } == true
    }

    private suspend fun waitWhilePausedForSteer() {
        while (isPausedForSteer.get() && !isCancelled.get() && scope.isActive) {
            delay(120L)
        }
    }

    private fun speakStepNarration(say: String) {
        val cleaned = say.trim()
        if (cleaned.isEmpty() || cleaned == lastSpokenNarration) return
        lastSpokenNarration = cleaned
        voice.speakNarration(cleaned)
    }

    private fun resolveTargetIndex(service: DakshAccessibilityService, target: String): Int? {
        val cleaned = target.trim()
        if (cleaned.isEmpty()) return null
        return service.findIndexedNodeByTarget(cleaned)
    }

    private fun isDecisionSensitive(decision: StepDecision): Boolean {
        if (decision.action != ACTION_CLICK && decision.action != ACTION_TYPE) return false
        return DakshAccessibilityService.isSensitiveActionText(decision.target) ||
            DakshAccessibilityService.isSensitiveActionText(decision.text)
    }

    private fun looksLikeSearchIntent(goal: String, say: String): Boolean {
        val combined = "$goal $say".lowercase()
        return combined.contains("search") ||
            combined.contains("सर्च") ||
            combined.contains("ढूंढ") ||
            combined.contains("खोज")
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
        val recentHistory = history.takeLast(4).joinToString(" | ").ifBlank { "none" }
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

    private fun buildTaskSystemInstruction(persona: PersonaConfig): String {
        val userTitle = UserPrefs.getUserTitle(appContext)
        return "You are ${persona.hindiName} (${persona.codeName}), an interactive Hindi/Hinglish Android UI assistant named दक्ष (Daksh) created by अक्षय कुमार (Akshay Kumar). " +
            "Personality: ${persona.styleBadge} (${persona.styleSubtitle}). Speed profile: ${persona.replyPaceHint} Address user as \"$userTitle\". " +
            "Execute the user's goal step by step on the visible screen. " +
            "Whenever the screen shows user choices (e.g. clothing size S/M/L/XL, color, variant, price options, website/result choice, or missing form info), DO NOT guess — return action=\"ask_user\" and ask naturally in 1 short Hindi sentence in \"say\" (example: \"$userTitle, यहाँ कीमत ₹499 है। कौन-सा साइज चुनूँ?\"). " +
            "CROSS-APP CLIPBOARD WORKFLOWS: You can act like a human across multiple apps using copy_text, paste_clipboard, and switch_app. " +
            "Example: Open Gemini app -> find chat or open New Chat -> type user prompt -> wait for reply -> use copy_text (text=\"SCREEN\" to auto-copy the latest generated reply, or exact text) -> ask_user \"$userTitle, प्रॉम्प्ट कॉपी कर लिया है, अब Google AI Studio (या कहाँ) में पेस्ट करूँ?\" -> switch_app (target=\"Google AI Studio\" or target app) -> select project/input -> paste_clipboard! " +
            "CRITICAL SAFETY LOCK (STRICTLY ONLY THESE THREE): NEVER type/paste into or click Password/Login fields (isPassword / password / पासवर्ड), Money/Payment/UPI actions (\"UPI PIN\", \"MPIN\", \"Bank PIN\", \"Pay Now\", \"Send Money\", \"Transfer\", \"पैसे भेजें\", \"पेमेंट करें\"), or Delete/Reset/Uninstall actions on personal media/critical data (\"Delete photo\", \"Delete video\", \"Move to Trash\", \"Delete permanently\", \"हटाएं\", \"डिलीट करें\", \"Factory Reset\", \"Uninstall\"). If encountered, immediately return action=\"blocked\" with say=\"${sensitiveStopMessage(appContext)}\". All normal actions (opening/switching apps, copying/pasting text, sending messages, searching, scrolling, clicking products/websites) are ALLOWED. " +
            "DYNAMIC LIVE NARRATION: For every single step, generate a fresh, natural, conversational 1-line Hindi status in \"say\" describing what you are specifically doing right now on this screen in ${persona.hindiName}'s personality (NEVER repeat canned/robotic templates). " +
            "For \"target\", pass the numeric element index (e.g. \"5\") or exact visible label, \"DOWN\"/\"UP\" for scroll, or app name for switch_app/open_app. " +
            "Respond ONLY in raw JSON with no markdown fences matching this exact schema: " +
            "{\"action\":\"click|type|scroll|back|open_app|switch_app|copy_text|paste_clipboard|ask_user|done|blocked\",\"target\":\"...\",\"text\":\"...\",\"say\":\"fresh 1-line Hindi narration\"}"
    }

    internal fun parseStepDecision(rawText: String?): StepDecision? {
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
            val rawAction = obj.optString("action", "")
                .ifBlank { obj.optString("op", "") }
                .trim()
                .lowercase()
            val rawTarget = obj.optString("target", "").trim()
            val legacyIndex = if (obj.has("index")) obj.optInt("index", 0) else 0
            val text = obj.optString("text", "").trim()
            val say = obj.optString("say", "")
                .ifBlank { obj.optString("thought_hi", "") }
                .trim()

            val (normalizedAction, normalizedTarget) = when (rawAction) {
                "click" -> ACTION_CLICK to (rawTarget.ifBlank { if (legacyIndex > 0) legacyIndex.toString() else "" })
                "type" -> ACTION_TYPE to (rawTarget.ifBlank { if (legacyIndex > 0) legacyIndex.toString() else "" })
                "scroll" -> ACTION_SCROLL to (rawTarget.ifBlank { "DOWN" })
                "scroll_down" -> ACTION_SCROLL to "DOWN"
                "scroll_up" -> ACTION_SCROLL to "UP"
                "back" -> ACTION_BACK to ""
                "open_app" -> ACTION_OPEN_APP to rawTarget
                "switch_app" -> ACTION_SWITCH_APP to rawTarget.ifBlank { text }
                "copy_text", "copy" -> ACTION_COPY_TEXT to (rawTarget.ifBlank { if (legacyIndex > 0) legacyIndex.toString() else "" })
                "paste_clipboard", "paste" -> ACTION_PASTE_CLIPBOARD to (rawTarget.ifBlank { if (legacyIndex > 0) legacyIndex.toString() else "" })
                "ask_user" -> ACTION_ASK_USER to rawTarget
                "done" -> ACTION_DONE to rawTarget
                "blocked" -> ACTION_BLOCKED to rawTarget
                else -> return null
            }

            StepDecision(
                action = normalizedAction,
                target = normalizedTarget,
                text = text,
                say = say,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun setStatus(status: TaskStatus) {
        _taskStatus.value = status
        _activeTaskStatus.value = status
    }

    private fun formatWithModelTag(actionText: String, modelTag: String): String {
        val tag = modelTag.trim()
        return if (tag.isNotEmpty() && !actionText.contains(tag)) {
            "$actionText · $tag"
        } else {
            actionText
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
        setStatus(TaskStatus.IDLE)
        if (currentReportToAgentTimeline) {
            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
        }
    }

    private fun badgeForEscalation(level: Int): String = when {
        level <= 0 -> "Flash-3.5"
        level == 1 -> "Flash-3.1"
        else -> "Flash-3.8"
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

    private suspend fun notifyFinished(
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
        completedCleanly: Boolean,
    ) {
        if (onTaskFinished == null) return
        withContext(Dispatchers.Main) {
            onTaskFinished(completedCleanly)
        }
    }

    internal data class StepDecision(
        val action: String,
        val target: String,
        val text: String,
        val say: String,
    )

    companion object {
        private const val MAX_STEPS = 60
        private const val MAX_SAME_ACTION_FAILURES = 3
        private const val MIN_API_SPACING_MS = 450L
        private const val RETRY_WAIT_MS = 1800L
        private const val INITIAL_APP_SETTLE_MS = 450L
        private const val STEP_UI_SETTLE_MS = 250L
        private const val USER_INPUT_TIMEOUT_MS = 300_000L

        private const val ACTION_CLICK = "click"
        private const val ACTION_TYPE = "type"
        private const val ACTION_SCROLL = "scroll"
        private const val ACTION_BACK = "back"
        private const val ACTION_OPEN_APP = "open_app"
        private const val ACTION_SWITCH_APP = "switch_app"
        private const val ACTION_COPY_TEXT = "copy_text"
        private const val ACTION_PASTE_CLIPBOARD = "paste_clipboard"
        private const val ACTION_ASK_USER = "ask_user"
        private const val ACTION_DONE = "done"
        private const val ACTION_BLOCKED = "blocked"

        fun sensitiveStopMessage(context: Context? = null): String =
            "${UserPrefs.getUserTitle(context)}, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।"

        private val _latestTaskUpdate = MutableStateFlow<TaskLogEntry?>(null)
        val latestTaskUpdate: StateFlow<TaskLogEntry?> = _latestTaskUpdate.asStateFlow()

        private val _activeTaskStatus = MutableStateFlow(TaskStatus.IDLE)
        val activeTaskStatus: StateFlow<TaskStatus> = _activeTaskStatus.asStateFlow()
    }
}
