package com.daksh.assistant.agent

import android.content.Context
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.actions.QueryCleaner
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.automation.ScreenHelper
import com.daksh.assistant.automation.VariantMatcher
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.ConnectionLogStore
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.memory.TaskLogEntry
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.system.KeepAwakeController
import com.daksh.assistant.ui.FloatingDakshService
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArraySet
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
    private val callButtonClickedThisTask = AtomicBoolean(false)
    @Volatile
    private var currentCallContactHint: String = ""
    @Volatile
    private var activeTaskKey: String = ""
    private var consecutiveNoChangeCount: Int = 0
    @Volatile
    private var searchSubmittedThisTask: Boolean = false
    @Volatile
    private var searchResultsLoadedThisTask: Boolean = false
    @Volatile
    private var searchSubmitScreenSig: String = ""
    @Volatile
    private var lastCuedStageKey: String = ""
    @Volatile
    private var completedCleanlyThisRun: Boolean = false
    @Volatile
    private var currentAutonomousPlan: AutonomousPlan? = null
    private val antiLoopGuard = ScreenHelper.AntiLoopGuard(
        maxRepeats = ScreenHelper.DEFAULT_MAX_REPEATS,
        maxSteps = MAX_STEPS,
    )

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
        lockedActionType: String = ActiveSessionContext.ACTION_LOCK_NONE,
        reasonOpened: String = "",
        taskKey: String = "",
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)? = null,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)? = null,
    ) {
        val cleanedGoal = goal.trim()
        if (cleanedGoal.isEmpty()) return

        val normalizedKey = taskKey.trim()
        if (normalizedKey.isNotEmpty() && !activeTaskKeys.add(normalizedKey)) {
            return
        }

        stopTask()
        activeTaskKey = normalizedKey
        isTaskCancelled = false
        isCancelled.set(false)
        activeInstances.add(this)
        isPausedForSteer.set(false)
        pendingSteeringInstructions.clear()
        currentStepNumber = 0
        lastApiCallAtMs = 0L
        lastSpokenNarration = ""
        currentReportToAgentTimeline = reportToAgentTimeline
        callButtonClickedThisTask.set(false)
        currentCallContactHint = extractCallContactHint(reasonOpened)
        consecutiveNoChangeCount = 0
        searchSubmittedThisTask = false
        searchResultsLoadedThisTask = false
        searchSubmitScreenSig = ""
        lastCuedStageKey = ""
        completedCleanlyThisRun = false
        voice.resetStepCueCooldown()
        antiLoopGuard.reset()
        val cleanLock = lockedActionType.trim().uppercase()
        val effectiveReason = reasonOpened.trim().ifBlank {
            if (initialTargetApp.isNotBlank()) "Opened for goal: ${cleanedGoal.take(80)}" else ""
        }
        ActiveSessionContext.startSession(
            goal = cleanedGoal,
            lockedAction = cleanLock,
            appOrSite = initialTargetApp.trim(),
            reason = effectiveReason,
        )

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
            KeepAwakeController.setActive(appContext, KeepAwakeController.TOKEN_TASK, true, holdWakeLock = true)
            FloatingDakshService.setKeepScreenOn(true)
            try {
                runLoop(
                    taskId = taskId,
                    goal = cleanedGoal,
                    initialTargetApp = initialTargetApp.trim(),
                    initialDynamicSay = initialDynamicSay.trim(),
                    strictHighQuota = strictHighQuota,
                    reportToAgentTimeline = reportToAgentTimeline,
                    startTimelineAtStep = startTimelineAtStep.coerceAtLeast(1),
                    lockedActionType = cleanLock,
                    onHudUpdate = onHudUpdate,
                    onNeedUserInput = onNeedUserInput,
                    onTaskFinished = onTaskFinished,
                )
            } finally {
                activeInstances.remove(this@DakshTaskLoop)
                val keyToRelease = activeTaskKey
                if (keyToRelease.isNotEmpty()) {
                    activeTaskKeys.remove(keyToRelease)
                    activeTaskKey = ""
                }
                if (completedCleanlyThisRun) {
                    ActiveSessionContext.clearTaskProgressKeepFollowUp()
                } else {
                    ActiveSessionContext.clear()
                }
                KeepAwakeController.setActive(appContext, KeepAwakeController.TOKEN_TASK, false)
                FloatingDakshService.setKeepScreenOn(false)
                ThinkingStatusStore.finish(
                    if (completedCleanlyThisRun) "पूरा हुआ" else "रोक दिया गया",
                )
                currentAutonomousPlan = null
                cleanupAfterLoop(taskId)
            }
        }
    }

    fun stopTask() {
        isCancelled.set(true)
        activeInstances.remove(this)
        val keyToRelease = activeTaskKey
        if (keyToRelease.isNotEmpty()) {
            activeTaskKeys.remove(keyToRelease)
            activeTaskKey = ""
        }
        isPausedForSteer.set(false)
        pendingSteeringInstructions.clear()
        pendingUserInputDeferred?.cancel()
        pendingUserInputDeferred = null

        val jobToCancel = activeJob
        activeJob = null
        jobToCancel?.cancel()
        DakshAccessibilityService.instance?.cancelPendingActions()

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
        KeepAwakeController.setActive(appContext, KeepAwakeController.TOKEN_TASK, false)
        FloatingDakshService.setKeepScreenOn(false)
        FloatingDakshService.forceHideEdgeGlow()
        FloatingDakshService.hideStatusPill()
        if (wasActive && currentReportToAgentTimeline) {
            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
        }
    }

    private class LoopExecutionState(
        val taskId: Long,
        val goal: String,
        val initialTargetApp: String,
        val displayApp: String,
        val title: String,
        val lockedActionType: String,
        val strictHighQuota: Boolean,
        val reportToAgentTimeline: Boolean,
        val history: MutableList<String>,
        val onHudUpdate: (String) -> Unit,
        val onNeedUserInput: ((question: String) -> Unit)?,
        val onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
        var activeGoal: String,
        var nextTimelineStep: Int,
    ) {
        var consecutiveFailures: Int = 0
        var lastFailedActionSig: String = ""
        var sameActionFailCount: Int = 0
        var lastScreenSig: String = ""
        var sameScreenFailCount: Int = 0
        var taskEscalationLevel: Int = 0
        var lastModelTag: String = ""
        var lastErrorNote: String = ""
        var lastFailedTargetLabel: String = ""
        var currentFgPkg: String = ""
        var homeRecoveryAttempts: Int = 0
        var lastCopiedText: String = ""
        var lastClickOrTypeFailed: Boolean = false
        val loopStartMs: Long = System.currentTimeMillis()
        var totalRetryCount: Int = 0
        var verifiedProgressCount: Int = 0
        var autonomousPlan: AutonomousPlan? = null
    }

    private sealed class BrainStepResult {
        data class Parsed(val decision: StepDecision) : BrainStepResult()
        data object Retry : BrainStepResult()
        data object Abort : BrainStepResult()
    }

    private sealed class StepExecResult {
        data class Verify(
            val actionSucceeded: Boolean,
            val actionVerifyMode: Boolean,
            val shouldAdvanceTimelineStep: Boolean,
        ) : StepExecResult()
        data object ContinueLoop : StepExecResult()
        data object StopLoop : StepExecResult()
    }

    private suspend fun runLoop(
        taskId: Long,
        goal: String,
        initialTargetApp: String,
        initialDynamicSay: String,
        strictHighQuota: Boolean,
        reportToAgentTimeline: Boolean,
        startTimelineAtStep: Int,
        lockedActionType: String,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ) {
        val history = mutableListOf<String>()
        val title = UserPrefs.getUserTitle(appContext)
        val displayApp = LocalCommandParser.getDisplayNameForApp(initialTargetApp)
        val state = LoopExecutionState(
            taskId = taskId,
            goal = goal,
            initialTargetApp = initialTargetApp,
            displayApp = displayApp,
            title = title,
            lockedActionType = lockedActionType,
            strictHighQuota = strictHighQuota,
            reportToAgentTimeline = reportToAgentTimeline,
            history = history,
            onHudUpdate = onHudUpdate,
            onNeedUserInput = onNeedUserInput,
            onTaskFinished = onTaskFinished,
            activeGoal = goal,
            nextTimelineStep = startTimelineAtStep,
        )

        try {
            // Smart Mic Rule: Keep mic OFF while opening apps, clicking, loading, or scrolling
            voice.stopListening()

            if (abortUnsafeGoalIfNeeded(taskId, goal, title, state.nextTimelineStep, reportToAgentTimeline, onHudUpdate, onTaskFinished)) {
                return
            }

            val inlineQuery = LocalCommandParser.extractSearchQueryForAppTask(goal, initialTargetApp)
            val isChromeLaunch = initialTargetApp.equals("chrome", ignoreCase = true) ||
                initialTargetApp.equals("browser", ignoreCase = true)
            val knownSiteUrl = if (isChromeLaunch) {
                IntentActionRouter.resolveKnownWebsiteUrl(inlineQuery.orEmpty())
                    ?: IntentActionRouter.resolveKnownWebsiteUrl(goal)
            } else {
                null
            }
            val chromeLaunchTarget = when {
                !isChromeLaunch -> null
                !inlineQuery.isNullOrBlank() -> inlineQuery
                knownSiteUrl != null -> knownSiteUrl
                else -> null
            }

            // Observe -> Inventory -> Plan (LLM chooses ONLY from real APIs with quota & installed apps)
            ThinkingStatusStore.begin(initialStepHi = "समझ रहा हूँ...", maxSteps = MAX_STEPS)
            FloatingDakshService.showStatusPill("समझ रहा हूँ...")
            val liveInventory = CapabilityInventory.collect(appContext)
            val preScreen = runCatching { DakshAccessibilityService.instance?.extractStructuredSnapshot() }.getOrNull()
            ThinkingStatusStore.pushStep("उपलब्ध टूल देख रहा हूँ...")
            val planned = if (brain.hasApiKey()) {
                AutonomousReasoningEngine.planGoal(
                    context = appContext,
                    brain = brain,
                    goal = goal,
                    inventory = liveInventory,
                    screenSnapshot = preScreen,
                    strictHighQuota = strictHighQuota,
                    onModelUsed = { modelId ->
                        state.lastModelTag = com.daksh.assistant.brain.SmartModelRouter.displayModelName(modelId)
                        ThinkingStatusStore.recordModelUsed(modelId)
                    },
                )
            } else {
                null
            }
            if (planned != null) {
                state.autonomousPlan = planned
                currentAutonomousPlan = planned
                ThinkingStatusStore.pushStep(planned.statusPillHi, toolOrApp = planned.chosenToolOrApp)
                FloatingDakshService.showStatusPill(ThinkingStatusStore.state.value.compactTrailText)
                if (reportToAgentTimeline) {
                    val planStep = state.nextTimelineStep++
                    AgentTimelineStore.upsertStep(
                        stepNumber = planStep,
                        status = AgentStepStatus.RUNNING,
                        modelBadge = planned.modelUsed,
                        narration = "${planned.statusPillHi} (${planned.chosenToolOrApp})",
                    )
                }
            }

            val resolvedInitialApp = initialTargetApp.ifBlank {
                if (planned?.chosenType == "installed_app") {
                    planned.targetPackage.ifBlank { planned.chosenToolOrApp }
                } else {
                    ""
                }
            }

            val initialPersona = PersonaRegistry.getActivePersona(appContext)
            if (resolvedInitialApp.isNotEmpty()) {
                ThinkingStatusStore.pushStep("खुल रहा है...", toolOrApp = resolvedInitialApp)
                FloatingDakshService.showStatusPill(ThinkingStatusStore.state.value.compactTrailText)
                val launchOut = launchInitialTargetIfNeeded(
                    taskId = taskId,
                    goal = goal,
                    initialTargetApp = resolvedInitialApp,
                    initialDynamicSay = initialDynamicSay,
                    inlineQuery = inlineQuery ?: planned?.craftedPromptOrQuery?.takeIf { it.isNotBlank() },
                    isChromeLaunch = isChromeLaunch,
                    knownSiteUrl = knownSiteUrl,
                    chromeLaunchTarget = chromeLaunchTarget,
                    displayApp = if (initialTargetApp.isNotEmpty()) displayApp else planned?.chosenToolOrApp.orEmpty().ifBlank { resolvedInitialApp },
                    title = title,
                    initialPersona = initialPersona,
                    lockedActionType = state.lockedActionType,
                    activeGoal = state.activeGoal,
                    nextTimelineStepStart = state.nextTimelineStep,
                    history = history,
                    reportToAgentTimeline = reportToAgentTimeline,
                    onHudUpdate = onHudUpdate,
                    onNeedUserInput = onNeedUserInput,
                    onTaskFinished = onTaskFinished,
                ) ?: return
                state.activeGoal = launchOut.first
                state.nextTimelineStep = launchOut.second
            } else if (initialDynamicSay.isNotBlank()) {
                if (reportToAgentTimeline && startTimelineAtStep <= 1) {
                    val introStep = state.nextTimelineStep++
                    AgentTimelineStore.upsertStep(introStep, AgentStepStatus.COMPLETED, "Flash-3.5", initialDynamicSay)
                }
                postHud(onHudUpdate, initialDynamicSay)
                emitLiveStage("INIT", "अगला कदम तय कर रहा हूँ...", null)
            }

            val initialService = DakshAccessibilityService.instance
            if (initialService == null) {
                val needsReconnect = DakshAccessibilityService.isEnabledInSettings(appContext)
                val reasonLog = if (needsReconnect) "Accessibility री-कनेक्ट चाहिए" else "Accessibility चालू नहीं है"
                val msg = if (needsReconnect) {
                    "$title, Accessibility री-कनेक्ट करें (Settings में OFF → ON करें) ताकि मैं स्क्रीन देख और क्लिक कर सकूँ।"
                } else {
                    "$title, ऑटो क्लिकिंग के लिए Settings में Accessibility Service चालू करें।"
                }
                updateMemory(taskId, 0, reasonLog, TaskMemoryStore.STATUS_STOPPED)
                activeTaskId = -1L
                setStatus(TaskStatus.IDLE)
                FloatingDakshService.hideStatusPill()
                if (reportToAgentTimeline) {
                    AgentTimelineStore.upsertStep(state.nextTimelineStep, AgentStepStatus.BLOCKED, "Accessibility", reasonLog)
                    AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = "Flash-3.5")
                }
                postHud(onHudUpdate, msg)
                voice.speakAndAwait(msg)
                notifyFinished(onTaskFinished, false)
                return
            }

            if (!performInitialInlineSearchAndKeyCheck(
                    initialService = initialService,
                    isChromeLaunch = isChromeLaunch,
                    inlineQuery = inlineQuery,
                    initialPersona = initialPersona,
                    state = state,
                )
            ) {
                return
            }

            for (step in 1..MAX_STEPS) {
                waitWhilePausedForSteer()
                if (isCancelled.get() || isTaskCancelled || !scope.isActive) {
                    markStopped(taskId, step - 1, "Cancelled")
                    return
                }
                if (System.currentTimeMillis() - state.loopStartMs >= MAX_LOOP_DURATION_MS ||
                    state.totalRetryCount >= MAX_RETRY_ATTEMPTS
                ) {
                    val livePkg = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty()
                        .ifBlank { state.currentFgPkg }
                    val capMsg = ScreenHelper.buildExactStopMessageHi(
                        userTitle = title,
                        currentPackage = livePkg,
                        expectedApp = displayApp,
                        lastFailedAction = state.lastFailedTargetLabel,
                        lastErrorNote = state.lastErrorNote,
                        isMaxSteps = true,
                    )
                    stopLoopWithCleanSpeech(
                        taskId = taskId,
                        step = step - 1,
                        reason = "Stopped: loop timeout or retry cap reached",
                        spokenMsg = capMsg,
                        reportToAgentTimeline = reportToAgentTimeline,
                        timelineStepNo = state.nextTimelineStep,
                        stepBadge = state.lastModelTag.ifBlank { "Flash-3.5" },
                        timelineFinalMsg = capMsg,
                        onHudUpdate = onHudUpdate,
                        onTaskFinished = onTaskFinished,
                    )
                    return
                }
                currentStepNumber = step
                val timelineStepNo = state.nextTimelineStep
                voice.stopListening()

                val service = DakshAccessibilityService.instance
                if (service == null) {
                    handleLostAccessibilityService(step, timelineStepNo, state)
                    return
                }

                while (true) {
                    val steer = pendingSteeringInstructions.poll() ?: break
                    state.activeGoal = "$goal | User steering: $steer"
                    history.add("USER STEERING -> $steer")
                    updateMemory(taskId, step, "STEER: ${steer.take(32)}", TaskMemoryStore.STATUS_THINKING)
                    state.consecutiveFailures = 0
                }

                setStatus(TaskStatus.THINKING)
                updateMemory(taskId, step, "THINKING", TaskMemoryStore.STATUS_THINKING)
                val expectedBadge = badgeForEscalation(state.taskEscalationLevel)
                if (reportToAgentTimeline) {
                    AgentTimelineStore.upsertStep(
                        stepNumber = timelineStepNo,
                        status = AgentStepStatus.RUNNING,
                        modelBadge = expectedBadge,
                        narration = "अगला कदम तय कर रहा हूँ...",
                    )
                }

                if (service.isCurrentScreenSensitive()) {
                    val resumed = triggerBlockedSensitive(
                        taskId = taskId,
                        step = step,
                        timelineStepNo = timelineStepNo,
                        modelBadge = expectedBadge,
                        history = history,
                        reportToAgentTimeline = reportToAgentTimeline,
                        onHudUpdate = onHudUpdate,
                        onNeedUserInput = onNeedUserInput,
                        onTaskFinished = onTaskFinished,
                    )
                    if (resumed != null) {
                        state.activeGoal = "$goal | User confirmed after manual step: $resumed"
                        state.consecutiveFailures = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.nextTimelineStep += 1
                        delay(450L)
                        continue
                    }
                    return
                }

                // Hybrid Loop Step 1: Read Accessibility nodes FIRST (0 API calls, 0 screenshots)
                val screenSnapshot = service.extractStructuredSnapshot()
                val screenDump = service.dumpScreenElements()
                val clickableCount = service.countClickableIndexedNodes()
                val fgPkg = service.getForegroundPackage()
                state.currentFgPkg = fgPkg
                ActiveSessionContext.updateAppOrSite(appOrSite = fgPkg)
                ActiveSessionContext.updateScreenSummary(screenDump.lineSequence().take(4).joinToString(" | "))

                detectNonAutomatablePortalReasonHi(fgPkg, screenDump, state.activeGoal)?.let { portalMsg ->
                    stopLoopWithCleanSpeech(
                        taskId = taskId,
                        step = step,
                        reason = "Stopped: manual portal/OTP/captcha detected",
                        spokenMsg = portalMsg,
                        reportToAgentTimeline = reportToAgentTimeline,
                        timelineStepNo = timelineStepNo,
                        stepBadge = expectedBadge,
                        timelineFinalMsg = portalMsg,
                        onHudUpdate = onHudUpdate,
                        onTaskFinished = onTaskFinished,
                    )
                    return
                }

                if (initialTargetApp.isNotBlank() &&
                    ScreenHelper.isLauncherPackage(fgPkg) &&
                    state.homeRecoveryAttempts < 2 &&
                    !isCancelled.get() &&
                    !isTaskCancelled
                ) {
                    state.homeRecoveryAttempts += 1
                    val recovered = tryRecoverLauncherForeground(
                        service = service,
                        initialTargetApp = initialTargetApp,
                        displayApp = displayApp,
                        currentFgPkg = fgPkg,
                        history = history,
                    )
                    if (recovered.first) {
                        continue
                    } else if (recovered.second.isNotBlank()) {
                        state.lastErrorNote = recovered.second
                        state.lastFailedTargetLabel = displayApp.ifBlank { initialTargetApp }
                    }
                }

                val currentScreenSig = if (screenSnapshot.hasMeaningfulText) {
                    screenSnapshot.stateHash
                } else {
                    ScreenHelper.computeScreenHash(fgPkg, screenDump)
                }

                when (val guard = antiLoopGuard.checkScreen(currentScreenSig, step)) {
                    is ScreenHelper.GuardResult.StopLoop,
                    is ScreenHelper.GuardResult.StopMaxSteps,
                    -> {
                        val exactStop = ScreenHelper.buildExactStopMessageHi(
                            userTitle = title,
                            currentPackage = state.currentFgPkg,
                            expectedApp = displayApp,
                            lastFailedAction = state.lastFailedTargetLabel,
                            lastErrorNote = state.lastErrorNote,
                            isMaxSteps = guard is ScreenHelper.GuardResult.StopMaxSteps,
                        )
                        stopLoopWithCleanSpeech(
                            taskId = taskId,
                            step = step,
                            reason = "Stopped: Anti-Loop Guard",
                            spokenMsg = exactStop,
                            reportToAgentTimeline = reportToAgentTimeline,
                            timelineStepNo = timelineStepNo,
                            stepBadge = expectedBadge,
                            timelineFinalMsg = exactStop,
                            onHudUpdate = onHudUpdate,
                            onTaskFinished = onTaskFinished,
                        )
                        return
                    }
                    ScreenHelper.GuardResult.Continue -> Unit
                }

                if (currentScreenSig != state.lastScreenSig) {
                    state.lastScreenSig = currentScreenSig
                    state.sameScreenFailCount = 0
                }
                if (searchSubmittedThisTask &&
                    !searchResultsLoadedThisTask &&
                    currentScreenSig != searchSubmitScreenSig &&
                    clickableCount >= 2
                ) {
                    searchResultsLoadedThisTask = true
                    history.add("SEARCH_RESULTS_LOADED")
                    if (shouldStopAfterSearchLoaded(state.activeGoal, lockedActionType)) {
                        completedCleanlyThisRun = true
                        FloatingDakshService.showTaskCompletedPill()
                        stopLoopWithCleanSpeech(
                            taskId = taskId,
                            step = step,
                            reason = "Search results loaded",
                            spokenMsg = QueryCleaner.SEARCH_FOLLOW_UP_HI,
                            reportToAgentTimeline = reportToAgentTimeline,
                            timelineStepNo = timelineStepNo,
                            stepBadge = expectedBadge,
                            timelineFinalMsg = QueryCleaner.SEARCH_FOLLOW_UP_HI,
                            onHudUpdate = onHudUpdate,
                            onTaskFinished = onTaskFinished,
                            keepCompletedPill = true,
                        )
                        return
                    }
                }

                val directOutcome = tryDirectActionLockFastPath(
                    service = service,
                    lockedActionType = lockedActionType,
                    taskId = taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    title = title,
                    reportToAgentTimeline = reportToAgentTimeline,
                    onHudUpdate = onHudUpdate,
                    onTaskFinished = onTaskFinished,
                )
                if (directOutcome) return

                val brainResult = requestStepDecisionFromBrain(
                    service = service,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    expectedBadge = expectedBadge,
                    screenSnapshot = screenSnapshot,
                    screenDump = screenDump,
                    clickableCount = clickableCount,
                    state = state,
                )
                val decision = when (brainResult) {
                    is BrainStepResult.Parsed -> brainResult.decision
                    BrainStepResult.Retry -> continue
                    BrainStepResult.Abort -> return
                }

                val stepBadge = state.lastModelTag.ifBlank { expectedBadge }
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
                        state.activeGoal = "$goal | User confirmed after manual step: $resumed"
                        state.consecutiveFailures = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.nextTimelineStep += 1
                        delay(450L)
                        continue
                    }
                    return
                }

                val persona = PersonaRegistry.getActivePersona(appContext)
                val execResult = executeStepDecision(
                    service = service,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    hudSay = hudSay,
                    fgPkg = fgPkg,
                    currentScreenSig = currentScreenSig,
                    persona = persona,
                    decision = decision,
                    state = state,
                )
                val verifyExec = when (execResult) {
                    StepExecResult.StopLoop -> return
                    StepExecResult.ContinueLoop -> continue
                    is StepExecResult.Verify -> execResult
                }

                var shouldAdvanceTimelineStep = verifyExec.shouldAdvanceTimelineStep
                val verifyOutcome = if (verifyExec.actionVerifyMode) {
                    verifyPostActionAndRecord(
                        beforePkg = fgPkg,
                        beforeSig = currentScreenSig,
                        decision = decision,
                        actionSucceeded = verifyExec.actionSucceeded,
                        maxWaitMs = ADAPTIVE_CLICK_MAX_WAIT_MS,
                    )
                } else {
                    PostActionVerifyOutcome(
                        verifiedChanged = verifyExec.actionSucceeded,
                        afterPkg = fgPkg,
                        afterSig = currentScreenSig,
                    )
                }

                val afterSnapForCheck = if (verifyExec.actionVerifyMode) {
                    runCatching { DakshAccessibilityService.instance?.extractStructuredSnapshot() }.getOrNull()
                } else {
                    null
                }
                val plannedPkgLower = currentAutonomousPlan?.targetPackage?.trim()?.lowercase().orEmpty()
                val afterPkgLower = afterSnapForCheck?.packageName?.lowercase().orEmpty()
                val driftedFromPlan = plannedPkgLower.isNotBlank() &&
                    afterPkgLower.isNotBlank() &&
                    afterPkgLower != plannedPkgLower &&
                    !afterPkgLower.contains("daksh") &&
                    !afterPkgLower.contains("packageinstaller") &&
                    !afterPkgLower.contains("permissioncontroller")
                val afterTextLower = afterSnapForCheck?.structuredText?.lowercase().orEmpty()
                val sawBlockingUiHint = afterTextLower.contains("try again") ||
                    afterTextLower.contains("something went wrong") ||
                    afterTextLower.contains("no internet") ||
                    afterTextLower.contains("network error") ||
                    afterTextLower.contains("not now") ||
                    afterTextLower.contains("sign in") ||
                    afterTextLower.contains("loading")
                val needsVerifyFailure = verifyExec.actionVerifyMode &&
                    (!verifyExec.actionSucceeded || !verifyOutcome.verifiedChanged)

                if (needsVerifyFailure) {
                    state.lastClickOrTypeFailed = true
                    state.sameScreenFailCount += 1
                    state.totalRetryCount += 1
                    shouldAdvanceTimelineStep = false
                    if (state.lastFailedTargetLabel.isBlank()) {
                        state.lastFailedTargetLabel = decision.target.ifBlank { decision.text }.ifBlank { decision.action }
                    }
                }

                if (verifyExec.actionVerifyMode &&
                    (needsVerifyFailure || driftedFromPlan || sawBlockingUiHint)
                ) {
                    // Live Screen Self-Correction: capture real node tree & ask LLM to adapt
                    val afterSnap = afterSnapForCheck
                    val diagnosis = if (brain.hasApiKey() && afterSnap != null) {
                        ThinkingStatusStore.pushStep("स्क्रीन जांच कर रहा हूँ...", stepIndex = step)
                        FloatingDakshService.showStatusPill(ThinkingStatusStore.state.value.compactTrailText)
                        AutonomousReasoningEngine.verifyAndRecoverStep(
                            brain = brain,
                            goal = state.activeGoal,
                            lastActionDescription = "${decision.action} '${decision.target.ifBlank { decision.text }}'",
                            screenChanged = verifyOutcome.verifiedChanged,
                            beforeSnapshot = screenSnapshot,
                            afterSnapshot = afterSnap,
                            fallbackHint = currentAutonomousPlan?.fallbackIfBlocked.orEmpty(),
                            strictHighQuota = strictHighQuota,
                            onModelUsed = { modelId ->
                                state.lastModelTag = com.daksh.assistant.brain.SmartModelRouter.displayModelName(modelId)
                                ThinkingStatusStore.recordModelUsed(modelId)
                            },
                        )
                    } else {
                        null
                    }
                    if (diagnosis != null) {
                        if (diagnosis.honestStatusHi.isNotBlank()) {
                            ThinkingStatusStore.pushStep(diagnosis.honestStatusHi, stepIndex = step)
                            FloatingDakshService.showStatusPill(ThinkingStatusStore.state.value.compactTrailText)
                        }
                        if (diagnosis.verdict == "DONE" && diagnosis.didLastActionWork) {
                            completedCleanlyThisRun = true
                            val doneMsg = diagnosis.honestStatusHi.ifBlank { "$title, यह काम पूरा हो गया है।" }
                            stopLoopWithCleanSpeech(
                                taskId = taskId,
                                step = step,
                                reason = "Verified DONE by screen check",
                                spokenMsg = doneMsg,
                                reportToAgentTimeline = reportToAgentTimeline,
                                timelineStepNo = timelineStepNo,
                                stepBadge = diagnosis.modelUsed,
                                timelineFinalMsg = doneMsg,
                                onHudUpdate = onHudUpdate,
                                onTaskFinished = onTaskFinished,
                            )
                            return
                        }
                        state.lastErrorNote = buildString {
                            append("VERIFY: ${diagnosis.diagnosis.ifBlank { "no screen change" }}")
                            if (diagnosis.nextHint.isNotBlank()) {
                                append(" | NEXT: ${diagnosis.nextHint}")
                            }
                            if (diagnosis.verdict == "FALLBACK_SWITCH" && !currentAutonomousPlan?.fallbackIfBlocked.isNullOrBlank()) {
                                append(" | SWITCH_TO_FALLBACK: ${currentAutonomousPlan?.fallbackIfBlocked}")
                            }
                        }
                    } else if (needsVerifyFailure && state.lastErrorNote.isBlank()) {
                        state.lastErrorNote = "FAILED: ${decision.action.uppercase()} '${decision.target}' did NOT change the screen (${ScreenHelper.friendlyScreenNameHi(verifyOutcome.afterPkg)}). DO NOT REPEAT it."
                    }
                }
                if (!needsVerifyFailure && verifyExec.actionSucceeded) {
                    if (verifyOutcome.verifiedChanged) {
                        state.verifiedProgressCount += 1
                    }
                    ThinkingStatusStore.pushStep(
                        hudSay.ifBlank { "कदम $step पूरा हुआ" }.take(38),
                        stepIndex = step,
                    )
                    FloatingDakshService.showStatusPill(ThinkingStatusStore.state.value.compactTrailText)
                    if (reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, hudSay)
                    }
                }

                if (state.sameActionFailCount >= MAX_SAME_ACTION_FAILURES ||
                    consecutiveNoChangeCount >= MAX_CONSECUTIVE_NO_CHANGE ||
                    state.totalRetryCount >= MAX_RETRY_ATTEMPTS
                ) {
                    val exactStop = ScreenHelper.buildExactStopMessageHi(
                        userTitle = title,
                        currentPackage = verifyOutcome.afterPkg.ifBlank { state.currentFgPkg },
                        expectedApp = displayApp,
                        lastFailedAction = state.lastFailedTargetLabel,
                        lastErrorNote = state.lastErrorNote,
                    )
                    stopLoopWithCleanSpeech(
                        taskId = taskId,
                        step = step,
                        reason = "Stopped: stuck after $consecutiveNoChangeCount unchanged retries",
                        spokenMsg = exactStop,
                        reportToAgentTimeline = reportToAgentTimeline,
                        timelineStepNo = timelineStepNo,
                        stepBadge = stepBadge,
                        timelineFinalMsg = exactStop,
                        onHudUpdate = onHudUpdate,
                        onTaskFinished = onTaskFinished,
                    )
                    return
                }

                if (shouldAdvanceTimelineStep) {
                    state.nextTimelineStep += 1
                }
            }

            val maxStepsStop = ScreenHelper.buildExactStopMessageHi(
                userTitle = title,
                currentPackage = state.currentFgPkg.ifBlank { DakshAccessibilityService.instance?.getForegroundPackage().orEmpty() },
                expectedApp = displayApp,
                lastFailedAction = state.lastFailedTargetLabel,
                lastErrorNote = state.lastErrorNote,
                isMaxSteps = true,
            )
            stopLoopWithCleanSpeech(
                taskId = taskId,
                step = MAX_STEPS,
                reason = "Stopped: max $MAX_STEPS steps reached",
                spokenMsg = maxStepsStop,
                reportToAgentTimeline = reportToAgentTimeline,
                timelineStepNo = null,
                stepBadge = state.lastModelTag.ifBlank { "Flash-3.5" },
                timelineFinalMsg = maxStepsStop,
                onHudUpdate = onHudUpdate,
                onTaskFinished = onTaskFinished,
            )
        } catch (_: CancellationException) {
            markStopped(taskId, currentStepNumber, "Cancelled")
        } catch (e: Exception) {
            val detail = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "error"}"
            val errMsg = "${UserPrefs.getUserTitle(appContext)}, टास्क लूप में त्रुटि आई: $detail"
            ConnectionLogStore.append("TASK_LOOP FAIL [$detail]")
            memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, errMsg)
            updateMemory(taskId, currentStepNumber, "Error: $detail", TaskMemoryStore.STATUS_STOPPED)
            activeTaskId = -1L
            setStatus(TaskStatus.IDLE)
            if (reportToAgentTimeline) {
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = errMsg, modelBadge = state.lastModelTag.ifBlank { "Flash-3.5" })
            }
            postHud(onHudUpdate, errMsg)
            voice.speakAndAwait(errMsg)
            notifyFinished(onTaskFinished, false)
        } finally {
            FloatingDakshService.forceHideEdgeGlow()
        }
    }

    private suspend fun performInitialInlineSearchAndKeyCheck(
        initialService: DakshAccessibilityService,
        isChromeLaunch: Boolean,
        inlineQuery: String?,
        initialPersona: PersonaConfig,
        state: LoopExecutionState,
    ): Boolean {
        if (!isChromeLaunch && !inlineQuery.isNullOrBlank() && !isCancelled.get()) {
            val cleanedInline = QueryCleaner.clean(inlineQuery).ifBlank { inlineQuery }
            val preSearchFg = initialService.getForegroundPackage()
            val preSearchSnap = initialService.extractStructuredSnapshot()
            emitLiveStage("SEARCH", "सर्च कर रहा हूँ...", null)
            val searchOk = performInAppSearchAwait(initialService, cleanedInline)
            if (searchOk) {
                emitLiveStage("WAIT_LOAD", "सर्च खुल रहा है...", null)
                delay(initialPersona.appLaunchSettleMs.coerceAtLeast(ScreenHelper.POST_ACTION_VERIFY_WAIT_MS))
                val postSvc = DakshAccessibilityService.instance
                val postFg = postSvc?.getForegroundPackage().orEmpty()
                val postSnap = postSvc?.extractStructuredSnapshot()
                val verifiedSearch = postSnap != null &&
                    (postSnap.stateHash != preSearchSnap.stateHash || postFg != preSearchFg) &&
                    !ScreenHelper.isLauncherPackage(postFg)
                if (verifiedSearch) {
                    val searchedMsg = "${state.displayApp} में $cleanedInline सर्च कर दिया ${state.title}।"
                    val searchStep = state.nextTimelineStep++
                    searchSubmittedThisTask = true
                    searchSubmitScreenSig = preSearchSnap.stateHash
                    if ((postSvc?.countClickableIndexedNodes() ?: 0) >= 2) {
                        searchResultsLoadedThisTask = true
                    }
                    state.history.add("IN_APP_SEARCH('$cleanedInline') -> VERIFIED")
                    updateMemory(state.taskId, 0, "Search '$cleanedInline' verified", TaskMemoryStore.STATUS_ACTING)
                    if (state.reportToAgentTimeline) {
                        AgentTimelineStore.upsertStep(searchStep, AgentStepStatus.COMPLETED, "Flash-3.5", searchedMsg)
                    }
                    postHud(state.onHudUpdate, searchedMsg)
                    if (!brain.hasApiKey()) {
                        completedCleanlyThisRun = true
                        val liveFgAfterSearch = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty()
                        if (liveFgAfterSearch.isNotBlank() &&
                            !ScreenHelper.isLauncherPackage(liveFgAfterSearch) &&
                            liveFgAfterSearch != appContext.packageName
                        ) {
                            ActiveSessionContext.setFollowUpApp(
                                state.displayApp.ifBlank { ScreenHelper.friendlyScreenNameHi(liveFgAfterSearch) },
                                liveFgAfterSearch,
                            )
                        }
                        updateMemory(state.taskId, 1, "Search completed offline", TaskMemoryStore.STATUS_COMPLETED)
                        activeTaskId = -1L
                        setStatus(TaskStatus.COMPLETED)
                        FloatingDakshService.showTaskCompletedPill()
                        if (state.reportToAgentTimeline) {
                            AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = null)
                        }
                        voice.speakAndAwait(searchedMsg)
                        notifyFinished(state.onTaskFinished, true)
                        return false
                    }
                } else {
                    state.history.add("IN_APP_SEARCH('$cleanedInline') -> UNVERIFIED(screen unchanged)")
                    state.lastClickOrTypeFailed = true
                    state.lastFailedTargetLabel = cleanedInline
                    state.lastErrorNote = "In-app search for '$cleanedInline' did NOT change screen; inspect screen nodes or screenshot."
                }
            }
        }

        if (!brain.hasApiKey()) {
            if (isChromeLaunch && !inlineQuery.isNullOrBlank() && !ScreenHelper.isLauncherPackage(initialService.getForegroundPackage())) {
                completedCleanlyThisRun = true
                val liveFgChrome = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty()
                if (liveFgChrome.isNotBlank() &&
                    !ScreenHelper.isLauncherPackage(liveFgChrome) &&
                    liveFgChrome != appContext.packageName
                ) {
                    ActiveSessionContext.setFollowUpApp("Chrome", liveFgChrome)
                }
                val doneMsg = "${state.title}, Chrome में $inlineQuery खोल दिया है।"
                updateMemory(state.taskId, 1, "Chrome search opened", TaskMemoryStore.STATUS_COMPLETED)
                activeTaskId = -1L
                setStatus(TaskStatus.COMPLETED)
                FloatingDakshService.showTaskCompletedPill()
                if (state.reportToAgentTimeline) {
                    AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = doneMsg, modelBadge = "Flash-3.5")
                }
                postHud(state.onHudUpdate, doneMsg)
                voice.speakAndAwait(doneMsg)
                notifyFinished(state.onTaskFinished, true)
                return false
            }
            val noKeyMsg = "${state.title}, ऐप खोलने की कोशिश की है। आगे के स्मार्ट स्टेप्स के लिए Settings में Gemini API Key सेव करें।"
            updateMemory(state.taskId, 0, "API key required for screen loop", TaskMemoryStore.STATUS_STOPPED)
            activeTaskId = -1L
            setStatus(TaskStatus.IDLE)
            if (state.reportToAgentTimeline) {
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = noKeyMsg, modelBadge = "Flash-3.5")
            }
            postHud(state.onHudUpdate, noKeyMsg)
            voice.speakAndAwait(noKeyMsg)
            notifyFinished(state.onTaskFinished, false)
            return false
        }
        return true
    }

    private suspend fun handleLostAccessibilityService(
        step: Int,
        timelineStepNo: Int,
        state: LoopExecutionState,
    ) {
        val needsReconnect = DakshAccessibilityService.isEnabledInSettings(appContext)
        val reasonLog = if (needsReconnect) "Accessibility री-कनेक्ट चाहिए" else "Accessibility बंद हो गई है"
        val msg = if (needsReconnect) {
            "${state.title}, Accessibility री-कनेक्ट करें (Settings में OFF → ON करें)।"
        } else {
            "${state.title}, Accessibility Service बंद हो गई है। कृपया दोबारा चालू करें।"
        }
        updateMemory(state.taskId, step, reasonLog, TaskMemoryStore.STATUS_STOPPED)
        activeTaskId = -1L
        setStatus(TaskStatus.IDLE)
        if (state.reportToAgentTimeline) {
            AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.BLOCKED, "Accessibility", reasonLog)
            AgentTimelineStore.finishSession(
                completedCleanly = false,
                finalMessage = msg,
                modelBadge = state.lastModelTag.ifBlank { "Flash-3.5" },
            )
        }
        postHud(state.onHudUpdate, msg)
        voice.speakAndAwait(msg)
        notifyFinished(state.onTaskFinished, false)
    }

    private suspend fun requestStepDecisionFromBrain(
        service: DakshAccessibilityService,
        step: Int,
        timelineStepNo: Int,
        expectedBadge: String,
        screenSnapshot: ScreenHelper.ScreenSnapshot,
        screenDump: String,
        clickableCount: Int,
        state: LoopExecutionState,
    ): BrainStepResult {
        val isAccessibilityStuck = state.lastClickOrTypeFailed ||
            state.sameScreenFailCount >= 1 ||
            consecutiveNoChangeCount >= 1 ||
            state.lastErrorNote.contains("not found", ignoreCase = true) ||
            state.lastErrorNote.contains("did NOT change", ignoreCase = true)
        val needVisionFallback = ScreenHelper.shouldFallbackToScreenshot(
            snapshot = screenSnapshot,
            clickableCount = clickableCount,
            isAccessibilityStuck = isAccessibilityStuck,
        )
        if (needVisionFallback) {
            emitLiveStage("VISION", "पेज चेक कर रहा हूँ...", null)
        } else {
            emitLiveStage(
                stageKey = "READ_UI",
                pillText = "अगला कदम तय कर रहा हूँ...",
                voiceCue = null,
            )
        }
        val fallbackJpeg = if (needVisionFallback) {
            maybeCaptureFallbackScreenshot(service)
        } else {
            null
        }
        state.lastClickOrTypeFailed = false

        val elapsed = System.currentTimeMillis() - lastApiCallAtMs
        if (lastApiCallAtMs > 0L && elapsed < MIN_API_SPACING_MS) {
            delay(MIN_API_SPACING_MS - elapsed)
        }

        waitWhilePausedForSteer()
        if (isCancelled.get() || isTaskCancelled) {
            markStopped(state.taskId, step, "Cancelled before API call")
            return BrainStepResult.Abort
        }

        val persona = PersonaRegistry.getActivePersona(appContext)
        val stepPrompt = buildStepPrompt(
            goal = state.activeGoal,
            step = step,
            lockedActionType = state.lockedActionType,
            screenDump = screenDump,
            lastError = state.lastErrorNote,
            hasVisionScreenshot = (fallbackJpeg != null),
        )
        lastApiCallAtMs = System.currentTimeMillis()
        state.lastErrorNote = ""

        var rawJsonResponse: String? = null
        brain.askRawJson(
            systemInstructionText = buildTaskSystemInstruction(persona, state.lockedActionType),
            userText = stepPrompt,
            escalationLevel = state.taskEscalationLevel,
            strictHighQuota = state.strictHighQuota,
            jpegBytes = fallbackJpeg,
            onModelUsed = { tag -> state.lastModelTag = tag },
            onStatus = { status ->
                if (status == GeminiBrainClient.STATUS_RETRYING) {
                    state.onHudUpdate("नेट थोड़ा धीमा है, फिर से कोशिश कर रहा हूँ...")
                    emitLiveStage("WAIT_LOAD", "फिर से कोशिश कर रहा हूँ...", null)
                }
            },
            onResult = { raw ->
                rawJsonResponse = raw
            },
        )

        waitWhilePausedForSteer()
        if (isCancelled.get()) {
            markStopped(state.taskId, step, "Cancelled after API call")
            return BrainStepResult.Abort
        }

        val stepBadge = state.lastModelTag.ifBlank { expectedBadge }
        val decision = parseStepDecision(rawJsonResponse)
        if (decision != null) {
            return BrainStepResult.Parsed(decision)
        }

        state.consecutiveFailures += 1
        state.sameScreenFailCount += 1
        state.totalRetryCount += 1
        state.lastClickOrTypeFailed = true
        state.taskEscalationLevel = (state.taskEscalationLevel + 1).coerceAtMost(2)
        state.lastErrorNote = "Previous model response was empty or invalid JSON."
        updateMemory(state.taskId, step, formatWithModelTag("Invalid step JSON (retry)", state.lastModelTag), TaskMemoryStore.STATUS_THINKING)
        emitLiveStage("WAIT_LOAD", "फिर से कोशिश कर रहा हूँ...", null)
        if (state.reportToAgentTimeline) {
            AgentTimelineStore.upsertStep(
                stepNumber = timelineStepNo,
                status = AgentStepStatus.RUNNING,
                modelBadge = badgeForEscalation(state.taskEscalationLevel),
                narration = "जवाब साफ़ नहीं मिला, फिर से कोशिश कर रहा हूँ...",
            )
        }
        if (state.consecutiveFailures >= MAX_SAME_ACTION_FAILURES ||
            state.totalRetryCount >= MAX_RETRY_ATTEMPTS ||
            System.currentTimeMillis() - state.loopStartMs >= MAX_LOOP_DURATION_MS
        ) {
            val stopMsg = ScreenHelper.buildExactStopMessageHi(
                userTitle = state.title,
                currentPackage = state.currentFgPkg.ifBlank { service.getForegroundPackage() },
                expectedApp = state.displayApp,
                lastFailedAction = state.lastFailedTargetLabel,
                lastErrorNote = state.lastErrorNote,
                isMaxSteps = true,
            )
            stopLoopWithCleanSpeech(
                taskId = state.taskId,
                step = step,
                reason = formatWithModelTag("Failed after retries", state.lastModelTag),
                spokenMsg = stopMsg,
                reportToAgentTimeline = state.reportToAgentTimeline,
                timelineStepNo = timelineStepNo,
                stepBadge = stepBadge,
                timelineFinalMsg = stopMsg,
                onHudUpdate = state.onHudUpdate,
                onTaskFinished = state.onTaskFinished,
            )
            return BrainStepResult.Abort
        }
        delay(RETRY_WAIT_MS)
        return BrainStepResult.Retry
    }

    private suspend fun executeStepDecision(
        service: DakshAccessibilityService,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        hudSay: String,
        fgPkg: String,
        currentScreenSig: String,
        persona: PersonaConfig,
        decision: StepDecision,
        state: LoopExecutionState,
    ): StepExecResult {
        var shouldAdvanceTimelineStep = true
        var actionSucceeded = true
        var actionVerifyMode = true
        when (decision.action) {
            ACTION_DONE -> {
                val isCallLock = state.lockedActionType == ActiveSessionContext.ACTION_LOCK_VIDEO_CALL ||
                    state.lockedActionType == ActiveSessionContext.ACTION_LOCK_VOICE_CALL
                if (isCallLock && !callButtonClickedThisTask.get() && !service.isInActiveCallScreen()) {
                    val handled = handleUnconfirmedCallDone(
                        taskId = state.taskId,
                        step = step,
                        timelineStepNo = timelineStepNo,
                        stepBadge = stepBadge,
                        lockedActionType = state.lockedActionType,
                        title = state.title,
                        history = state.history,
                        reportToAgentTimeline = state.reportToAgentTimeline,
                        onHudUpdate = state.onHudUpdate,
                        onNeedUserInput = state.onNeedUserInput,
                        onTaskFinished = state.onTaskFinished,
                    )
                    if (handled) return StepExecResult.StopLoop
                    state.consecutiveFailures = 0
                    state.nextTimelineStep += 1
                    delay(400L)
                    return StepExecResult.ContinueLoop
                }
                val liveCheckSvc = DakshAccessibilityService.instance
                if (liveCheckSvc != null) {
                    val goalLower = state.goal.lowercase()
                    val wantsFollow = (goalLower.contains("follow") || goalLower.contains("फॉलो") ||
                        goalLower.contains("subscribe") || goalLower.contains("सब्सक्राइब")) &&
                        !goalLower.contains("unfollow") && !goalLower.contains("अनफॉलो")
                    if (wantsFollow) {
                        liveCheckSvc.extractStructuredSnapshot()
                        val alreadyFollowing = liveCheckSvc.hasExactVisibleLabel(
                            "Following", "Requested", "Subscribed", "फॉलो कर रहे हैं", "सदस्यता ली",
                        )
                        val pendingFollowVisible = liveCheckSvc.hasExactVisibleLabel(
                            "Follow", "फ़ॉलो करें", "Subscribe", "सदस्यता लें",
                        )
                        if (!alreadyFollowing && pendingFollowVisible) {
                            val clickedFollow = liveCheckSvc.clickExactButtonLabel(
                                "Follow", "फ़ॉलो करें", "Subscribe", "सदस्यता लें",
                            )
                            if (clickedFollow) {
                                delay(600L)
                                state.verifiedProgressCount += 1
                                state.lastClickOrTypeFailed = false
                                consecutiveNoChangeCount = 0
                                state.history.add("DONE_GUARD_CLICK_FOLLOW -> VERIFIED")
                            } else {
                                state.lastErrorNote = "Follow/Subscribe button is still visible on screen; click it before DONE."
                                state.nextTimelineStep += 1
                                delay(250L)
                                return StepExecResult.ContinueLoop
                            }
                        }
                    }

                    val wantsSendOrComment = goalLower.contains("send") || goalLower.contains("भेज") ||
                        goalLower.contains("comment") || goalLower.contains("कमेंट") ||
                        goalLower.contains("reply") || goalLower.contains("रिप्लाई") ||
                        goalLower.contains("post") || goalLower.contains("पोस्ट") ||
                        goalLower.contains("message") || goalLower.contains("मैसेज")
                    if (wantsSendOrComment && liveCheckSvc.hasNonEmptyEditableInput()) {
                        val isWa = liveCheckSvc.isWhatsAppOpen()
                        val clickedSend = if (isWa) {
                            liveCheckSvc.clickWhatsAppSendButton()
                        } else {
                            liveCheckSvc.tryClickEnabledSendButton() ||
                                liveCheckSvc.clickExactButtonLabel("Send", "Post", "Reply", "भेजें", "पोस्ट करें")
                        }
                        if (clickedSend) {
                            delay(600L)
                            if (!liveCheckSvc.hasNonEmptyEditableInput()) {
                                state.verifiedProgressCount += 1
                                state.lastClickOrTypeFailed = false
                                consecutiveNoChangeCount = 0
                                state.history.add("DONE_GUARD_CLICK_SEND -> VERIFIED")
                            } else {
                                state.lastErrorNote = "Draft text is still inside input box; tap Send before DONE."
                                state.nextTimelineStep += 1
                                delay(250L)
                                return StepExecResult.ContinueLoop
                            }
                        } else if (state.consecutiveFailures < MAX_SAME_ACTION_FAILURES) {
                            state.consecutiveFailures += 1
                            state.lastErrorNote = "Typed text is still unsent in input box; click Send/Post button before DONE."
                            state.nextTimelineStep += 1
                            delay(250L)
                            return StepExecResult.ContinueLoop
                        }
                    }
                }
                val liveFgNow = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty().ifBlank { state.currentFgPkg }
                val hasVerifiedProgress = state.verifiedProgressCount > 0 ||
                    searchSubmittedThisTask ||
                    callButtonClickedThisTask.get() ||
                    (state.initialTargetApp.isNotBlank() &&
                        !ScreenHelper.isLauncherPackage(liveFgNow) &&
                        liveFgNow != appContext.packageName)
                val invalidDoneOnLauncherOrFailure = !hasVerifiedProgress ||
                    consecutiveNoChangeCount > 0 ||
                    state.lastClickOrTypeFailed ||
                    (state.initialTargetApp.isNotBlank() &&
                        (ScreenHelper.isLauncherPackage(liveFgNow) || liveFgNow == appContext.packageName))
                if (invalidDoneOnLauncherOrFailure) {
                    val exactStop = ScreenHelper.buildExactStopMessageHi(
                        userTitle = state.title,
                        currentPackage = liveFgNow,
                        expectedApp = state.displayApp,
                        lastFailedAction = state.lastFailedTargetLabel,
                        lastErrorNote = state.lastErrorNote,
                    )
                    stopLoopWithCleanSpeech(
                        taskId = state.taskId,
                        step = step,
                        reason = "Stopped: Goal not verified complete on screen",
                        spokenMsg = exactStop,
                        reportToAgentTimeline = state.reportToAgentTimeline,
                        timelineStepNo = timelineStepNo,
                        stepBadge = stepBadge,
                        timelineFinalMsg = exactStop,
                        onHudUpdate = state.onHudUpdate,
                        onTaskFinished = state.onTaskFinished,
                    )
                    return StepExecResult.StopLoop
                }
                val doneSummary = decision.say.ifBlank { "${ScreenHelper.friendlyScreenNameHi(liveFgNow)} पर काम पूरा हो गया।" }
                completedCleanlyThisRun = true
                if (liveFgNow.isNotBlank() &&
                    !ScreenHelper.isLauncherPackage(liveFgNow) &&
                    liveFgNow != appContext.packageName
                ) {
                    ActiveSessionContext.setFollowUpApp(
                        state.displayApp.ifBlank { ScreenHelper.friendlyScreenNameHi(liveFgNow) },
                        liveFgNow,
                    )
                }
                updateMemory(state.taskId, step, "DONE", TaskMemoryStore.STATUS_COMPLETED)
                memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, doneSummary)
                activeTaskId = -1L
                setStatus(TaskStatus.COMPLETED)
                if (state.reportToAgentTimeline) {
                    AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, doneSummary)
                    AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = null)
                }
                postHud(state.onHudUpdate, doneSummary)
                FloatingDakshService.forceHideEdgeGlow()
                FloatingDakshService.showTaskCompletedPill()
                voice.speakAndAwait(doneSummary)
                notifyFinished(state.onTaskFinished, true)
                return StepExecResult.StopLoop
            }

            ACTION_ASK_USER -> {
                val userReply = handleAskUserStep(
                    taskId = state.taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    question = decision.say.ifBlank { "${state.title}, आगे कौन-सा विकल्प चुनूँ?" },
                    history = state.history,
                    reportToAgentTimeline = state.reportToAgentTimeline,
                    onHudUpdate = state.onHudUpdate,
                    onNeedUserInput = state.onNeedUserInput,
                    onTaskFinished = state.onTaskFinished,
                ) ?: return StepExecResult.StopLoop
                state.consecutiveFailures = 0
                state.lastFailedActionSig = ""
                state.sameActionFailCount = 0
                state.activeGoal = "${state.goal} | Latest user choice: $userReply"
                setStatus(TaskStatus.THINKING)
                updateMemory(state.taskId, step, "CHOICE: ${userReply.take(32)}", TaskMemoryStore.STATUS_THINKING)
                state.nextTimelineStep += 1
                delay(450L)
                return StepExecResult.ContinueLoop
            }

            ACTION_CLICK -> {
                val actionSig = "CLICK:${decision.target.trim().lowercase()}"
                if (antiLoopGuard.isDuplicateAction(fgPkg, decision.action, decision.target, currentScreenSig)) {
                    val afterWaitSig = waitForScreenChange(service, currentScreenSig, ScreenHelper.SCREEN_CHANGE_MAX_WAIT_MS)
                    if (afterWaitSig == currentScreenSig) {
                        return failPrecheckOrContinue(
                            service = service,
                            step = step,
                            timelineStepNo = timelineStepNo,
                            stepBadge = stepBadge,
                            targetLabel = decision.target,
                            stopReason = "Stopped: duplicate unchanged screen",
                            errorNote = "BLOCKED DUPLICATE: CLICK '${decision.target}' was just executed within 3s on this exact unchanged screen. Pick a different action (scroll, Search icon, Back, or ASK_USER).",
                            state = state,
                        )
                    }
                }
                if (ActiveSessionContext.hasFailedOnCurrentScreen(decision.action, decision.target, currentScreenSig)) {
                    return failPrecheckOrContinue(
                        service = service,
                        step = step,
                        timelineStepNo = timelineStepNo,
                        stepBadge = stepBadge,
                        targetLabel = decision.target,
                        stopReason = "Stopped: repeated failed click",
                        errorNote = "FAILED: CLICK '${decision.target}' already did NOT change this screen. Pick a different action (scroll, Search icon, Back, or ASK_USER).",
                        state = state,
                    )
                }
                antiLoopGuard.recordExecutedAction(fgPkg, decision.action, decision.target, currentScreenSig)
                val res = handleClickStep(
                    service = service,
                    decision = decision,
                    activeGoal = state.activeGoal,
                    taskId = state.taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    hudSay = hudSay,
                    taskEscalationLevel = state.taskEscalationLevel,
                    strictHighQuota = state.strictHighQuota,
                    history = state.history,
                    reportToAgentTimeline = state.reportToAgentTimeline,
                    onHudUpdate = state.onHudUpdate,
                    onNeedUserInput = state.onNeedUserInput,
                    onTaskFinished = state.onTaskFinished,
                )
                when (res) {
                    is UiActionOutcome.Success -> {
                        actionSucceeded = true
                        state.consecutiveFailures = 0
                        state.sameScreenFailCount = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.taskEscalationLevel = 0
                    }
                    is UiActionOutcome.Failed -> {
                        actionSucceeded = false
                        recordUiActionFailure(actionSig, decision.target.ifBlank { decision.text }, res.errorNote, state)
                        shouldAdvanceTimelineStep = false
                        emitLiveStage("WAIT_LOAD", "विकल्प देख रहा हूँ...", null)
                        attemptAlternateRecovery(service, state.sameActionFailCount, state.initialTargetApp, allowDownScroll = true)
                    }
                    is UiActionOutcome.BlockedResumed -> {
                        state.activeGoal = "${state.goal} | User confirmed after manual step: ${res.reply}"
                        state.consecutiveFailures = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.nextTimelineStep += 1
                        delay(450L)
                        return StepExecResult.ContinueLoop
                    }
                    UiActionOutcome.Stop -> return StepExecResult.StopLoop
                }
            }

            ACTION_TYPE -> {
                val typeTargetKey = "${decision.target.trim().lowercase()}:${decision.text.trim().lowercase().take(24)}"
                val actionSig = "TYPE:$typeTargetKey"
                if (antiLoopGuard.isDuplicateAction(fgPkg, decision.action, typeTargetKey, currentScreenSig)) {
                    val afterWaitSig = waitForScreenChange(service, currentScreenSig, ScreenHelper.SCREEN_CHANGE_MAX_WAIT_MS)
                    if (afterWaitSig == currentScreenSig) {
                        return failPrecheckOrContinue(
                            service = service,
                            step = step,
                            timelineStepNo = timelineStepNo,
                            stepBadge = stepBadge,
                            targetLabel = decision.target,
                            stopReason = "Stopped: duplicate unchanged type",
                            errorNote = "BLOCKED DUPLICATE: TYPE '${decision.target}' was just executed within 3s on this exact unchanged screen. Pick a different action (Send button, scroll, Back, or ASK_USER).",
                            state = state,
                        )
                    }
                }
                if (ActiveSessionContext.hasFailedOnCurrentScreen(decision.action, decision.target, currentScreenSig)) {
                    return failPrecheckOrContinue(
                        service = service,
                        step = step,
                        timelineStepNo = timelineStepNo,
                        stepBadge = stepBadge,
                        targetLabel = decision.target,
                        stopReason = "Stopped: repeated failed type",
                        errorNote = "FAILED: TYPE '${decision.target}' already did NOT change this screen. Pick a different input, Search icon, scroll, Back, or ASK_USER.",
                        state = state,
                    )
                }
                antiLoopGuard.recordExecutedAction(fgPkg, decision.action, typeTargetKey, currentScreenSig)
                val res = handleTypeStep(
                    service = service,
                    decision = decision,
                    activeGoal = state.activeGoal,
                    lockedActionType = state.lockedActionType,
                    taskId = state.taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    hudSay = hudSay,
                    history = state.history,
                    reportToAgentTimeline = state.reportToAgentTimeline,
                    onHudUpdate = state.onHudUpdate,
                    onNeedUserInput = state.onNeedUserInput,
                    onTaskFinished = state.onTaskFinished,
                )
                when (res) {
                    is UiActionOutcome.Success -> {
                        actionSucceeded = true
                        state.consecutiveFailures = 0
                        state.sameScreenFailCount = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.taskEscalationLevel = 0
                    }
                    is UiActionOutcome.Failed -> {
                        actionSucceeded = false
                        recordUiActionFailure(actionSig, decision.target.ifBlank { decision.text }, res.errorNote, state)
                        shouldAdvanceTimelineStep = false
                        emitLiveStage("WAIT_LOAD", "विकल्प देख रहा हूँ...", null)
                        attemptAlternateRecovery(service, state.sameActionFailCount, state.initialTargetApp, allowDownScroll = false)
                    }
                    is UiActionOutcome.BlockedResumed -> {
                        state.activeGoal = "${state.goal} | User confirmed after manual step: ${res.reply}"
                        state.consecutiveFailures = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.nextTimelineStep += 1
                        delay(450L)
                        return StepExecResult.ContinueLoop
                    }
                    UiActionOutcome.Stop -> return StepExecResult.StopLoop
                }
            }

            ACTION_SCROLL, ACTION_BACK -> {
                val isOk = handleScrollOrBackStep(
                    service = service,
                    decision = decision,
                    taskId = state.taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    hudSay = hudSay,
                    history = state.history,
                    reportToAgentTimeline = state.reportToAgentTimeline,
                )
                actionSucceeded = isOk
                if (isOk) {
                    state.consecutiveFailures = 0
                    state.lastFailedActionSig = ""
                    state.sameActionFailCount = 0
                    state.taskEscalationLevel = 0
                } else {
                    val sig = if (decision.action == ACTION_BACK) "BACK" else "SCROLL"
                    recordUiActionFailure(sig, sig, "$sig failed.", state)
                    shouldAdvanceTimelineStep = false
                }
            }

            ACTION_OPEN_APP, ACTION_SWITCH_APP -> {
                val openRes = handleOpenAppStep(
                    decision = decision,
                    persona = persona,
                    taskId = state.taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    activeGoal = state.activeGoal,
                    goal = state.goal,
                    history = state.history,
                    reportToAgentTimeline = state.reportToAgentTimeline,
                    onHudUpdate = state.onHudUpdate,
                    onNeedUserInput = state.onNeedUserInput,
                    onTaskFinished = state.onTaskFinished,
                )
                when (openRes) {
                    is OpenAppStepOutcome.Done -> {
                        actionSucceeded = openRes.launched
                        state.activeGoal = openRes.updatedGoal
                        if (openRes.launched) {
                            state.consecutiveFailures = 0
                            state.sameScreenFailCount = 0
                            state.lastFailedActionSig = ""
                            state.sameActionFailCount = 0
                        } else {
                            state.consecutiveFailures += 1
                            state.sameActionFailCount += 1
                            state.lastClickOrTypeFailed = true
                            state.lastFailedTargetLabel = decision.target.ifBlank { decision.text }
                            state.lastErrorNote = openRes.errorNote
                            shouldAdvanceTimelineStep = false
                        }
                    }
                    is OpenAppStepOutcome.BlockedResumed -> {
                        state.activeGoal = "${state.goal} | User confirmed after manual step: ${openRes.reply}"
                        state.consecutiveFailures = 0
                        state.sameScreenFailCount = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.nextTimelineStep += 1
                        delay(450L)
                        return StepExecResult.ContinueLoop
                    }
                    OpenAppStepOutcome.Stop -> return StepExecResult.StopLoop
                }
            }

            ACTION_COPY_TEXT -> {
                actionVerifyMode = false
                val copyRes = executeCopyTextAction(
                    service = service,
                    decision = decision,
                    taskId = state.taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    title = state.title,
                    history = state.history,
                    reportToAgentTimeline = state.reportToAgentTimeline,
                    onHudUpdate = state.onHudUpdate,
                )
                if (copyRes != null) {
                    state.lastCopiedText = copyRes
                    state.consecutiveFailures = 0
                    state.lastFailedActionSig = ""
                    state.sameActionFailCount = 0
                    state.taskEscalationLevel = 0
                } else {
                    actionSucceeded = false
                    state.consecutiveFailures += 1
                    state.lastErrorNote = "No visible text could be copied from screen."
                    shouldAdvanceTimelineStep = false
                }
            }

            ACTION_PASTE_CLIPBOARD -> {
                val actionSig = "PASTE:${decision.target.trim().lowercase()}"
                val pasteRes = executePasteClipboardAction(
                    service = service,
                    decision = decision,
                    lastCopiedText = state.lastCopiedText,
                    taskId = state.taskId,
                    step = step,
                    timelineStepNo = timelineStepNo,
                    stepBadge = stepBadge,
                    title = state.title,
                    history = state.history,
                    reportToAgentTimeline = state.reportToAgentTimeline,
                    onHudUpdate = state.onHudUpdate,
                )
                when (pasteRes) {
                    ClipboardPasteOutcome.SUCCESS -> {
                        actionSucceeded = true
                        state.consecutiveFailures = 0
                        state.lastFailedActionSig = ""
                        state.sameActionFailCount = 0
                        state.taskEscalationLevel = 0
                    }
                    ClipboardPasteOutcome.SENSITIVE -> {
                        val resumed = triggerBlockedSensitive(
                            state.taskId, step, timelineStepNo, stepBadge, state.history,
                            state.reportToAgentTimeline, state.onHudUpdate, state.onNeedUserInput, state.onTaskFinished,
                        )
                        if (resumed != null) {
                            state.activeGoal = "${state.goal} | User confirmed after manual step: $resumed"
                            state.consecutiveFailures = 0
                            state.lastFailedActionSig = ""
                            state.sameActionFailCount = 0
                            state.nextTimelineStep += 1
                            delay(450L)
                            return StepExecResult.ContinueLoop
                        }
                        return StepExecResult.StopLoop
                    }
                    ClipboardPasteOutcome.NOT_FOUND -> {
                        actionSucceeded = false
                        recordUiActionFailure(actionSig, decision.target.ifBlank { "Paste field" }, "No editable field found to paste clipboard text.", state)
                        shouldAdvanceTimelineStep = false
                        attemptAlternateRecovery(service, state.sameActionFailCount, state.initialTargetApp, allowDownScroll = false)
                    }
                    ClipboardPasteOutcome.FAILED -> {
                        actionSucceeded = false
                        recordUiActionFailure(actionSig, decision.target.ifBlank { "Paste field" }, "PASTE_CLIPBOARD failed.", state)
                        shouldAdvanceTimelineStep = false
                        attemptAlternateRecovery(service, state.sameActionFailCount, state.initialTargetApp, allowDownScroll = false)
                    }
                }
            }

            ACTION_WAIT -> {
                actionVerifyMode = false
                emitLiveStage("WAIT_LOAD", "आगे बढ़ रहा हूँ...", null)
                delay(WAIT_ACTION_DELAY_MS)
                updateMemory(state.taskId, step, "WAIT", TaskMemoryStore.STATUS_ACTING)
            }
        }
        return StepExecResult.Verify(
            actionSucceeded = actionSucceeded,
            actionVerifyMode = actionVerifyMode,
            shouldAdvanceTimelineStep = shouldAdvanceTimelineStep,
        )
    }

    private fun recordUiActionFailure(
        actionSig: String,
        targetLabel: String,
        errorNote: String,
        state: LoopExecutionState,
    ) {
        state.consecutiveFailures += 1
        state.sameScreenFailCount += 1
        state.totalRetryCount += 1
        state.lastClickOrTypeFailed = true
        state.lastFailedTargetLabel = targetLabel
        state.taskEscalationLevel = (state.taskEscalationLevel + 1).coerceAtMost(2)
        if (state.lastFailedActionSig == actionSig) {
            state.sameActionFailCount += 1
        } else {
            state.lastFailedActionSig = actionSig
            state.sameActionFailCount = 1
        }
        state.lastErrorNote = errorNote
    }

    private suspend fun failPrecheckOrContinue(
        service: DakshAccessibilityService,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        targetLabel: String,
        stopReason: String,
        errorNote: String,
        state: LoopExecutionState,
    ): StepExecResult {
        state.lastErrorNote = errorNote
        state.sameActionFailCount += 1
        state.consecutiveFailures += 1
        state.totalRetryCount += 1
        consecutiveNoChangeCount += 1
        state.lastClickOrTypeFailed = true
        state.lastFailedTargetLabel = targetLabel
        if (state.sameActionFailCount >= MAX_SAME_ACTION_FAILURES ||
            consecutiveNoChangeCount >= MAX_CONSECUTIVE_NO_CHANGE ||
            state.totalRetryCount >= MAX_RETRY_ATTEMPTS
        ) {
            val exactStop = ScreenHelper.buildExactStopMessageHi(
                userTitle = state.title,
                currentPackage = state.currentFgPkg.ifBlank { service.getForegroundPackage() },
                expectedApp = state.displayApp,
                lastFailedAction = state.lastFailedTargetLabel,
                lastErrorNote = state.lastErrorNote,
            )
            stopLoopWithCleanSpeech(
                taskId = state.taskId,
                step = step,
                reason = stopReason,
                spokenMsg = exactStop,
                reportToAgentTimeline = state.reportToAgentTimeline,
                timelineStepNo = timelineStepNo,
                stepBadge = stepBadge,
                timelineFinalMsg = exactStop,
                onHudUpdate = state.onHudUpdate,
                onTaskFinished = state.onTaskFinished,
            )
            return StepExecResult.StopLoop
        }
        return StepExecResult.ContinueLoop
    }

    private suspend fun launchInitialTargetIfNeeded(
        taskId: Long,
        goal: String,
        initialTargetApp: String,
        initialDynamicSay: String,
        inlineQuery: String?,
        isChromeLaunch: Boolean,
        knownSiteUrl: String?,
        chromeLaunchTarget: String?,
        displayApp: String,
        title: String,
        initialPersona: PersonaConfig,
        lockedActionType: String = ActiveSessionContext.ACTION_LOCK_NONE,
        activeGoal: String,
        nextTimelineStepStart: Int,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): Pair<String, Int>? {
        var updatedGoal = activeGoal
        var nextTimelineStep = nextTimelineStepStart
        setStatus(TaskStatus.ACTING)
        val openStepNo = nextTimelineStep++
        if (isChromeLaunch && !chromeLaunchTarget.isNullOrBlank()) {
            val isDirectSite = knownSiteUrl != null ||
                IntentActionRouter.resolveKnownWebsiteUrl(chromeLaunchTarget) != null
            val preNarration = initialDynamicSay.ifBlank {
                if (isDirectSite) {
                    "$title, Chrome में वेबसाइट खोल रहा हूँ..."
                } else {
                    "$title, Chrome में $chromeLaunchTarget खोल रहा हूँ..."
                }
            }
            if (reportToAgentTimeline) {
                AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.RUNNING, "Flash-3.5", preNarration)
            }
            emitLiveStage("OPEN_CHROME", "Chrome खोल रहा हूँ...", null)
            val launchMsg = IntentActionRouter.execute(
                context = appContext,
                action = DakshAction(
                    replyHi = preNarration,
                    action = GeminiBrainClient.ACTION_CHROME,
                    target = chromeLaunchTarget,
                    needsConfirm = false,
                ),
                userPrompt = goal,
            )
            emitLiveStage("WAIT_LOAD", "पेज खुल रहा है...", null)
            delay(ScreenHelper.POST_ACTION_VERIFY_WAIT_MS)
            val launchService = DakshAccessibilityService.instance
            if (launchService != null) {
                waitForScreenChange(launchService, "", ADAPTIVE_LAUNCH_MAX_WAIT_MS)
            }
            var verifiedFg = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty()
            if (DakshAccessibilityService.instance != null &&
                (verifiedFg.isBlank() || ScreenHelper.isLauncherPackage(verifiedFg) || verifiedFg == appContext.packageName)
            ) {
                delay(450L)
                verifiedFg = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty()
                if (verifiedFg.isBlank() || ScreenHelper.isLauncherPackage(verifiedFg) || verifiedFg == appContext.packageName) {
                    val stopMsg = ScreenHelper.buildExactStopMessageHi(
                        userTitle = title,
                        currentPackage = verifiedFg,
                        expectedApp = "Chrome",
                        lastFailedAction = chromeLaunchTarget,
                    )
                    stopLoopWithCleanSpeech(
                        taskId = taskId,
                        step = 0,
                        reason = "Stopped: Chrome did not reach foreground",
                        spokenMsg = stopMsg,
                        reportToAgentTimeline = reportToAgentTimeline,
                        timelineStepNo = openStepNo,
                        stepBadge = "Flash-3.5",
                        timelineFinalMsg = stopMsg,
                        onHudUpdate = onHudUpdate,
                        onTaskFinished = onTaskFinished,
                    )
                    return null
                }
            }
            val verifiedNarration = if (isDirectSite) {
                "$title, Chrome में वेबसाइट खुल गई है।"
            } else {
                "$title, Chrome में $chromeLaunchTarget खुल गया है।"
            }
            history.add("OPEN_CHROME('$chromeLaunchTarget') -> $launchMsg")
            updateMemory(taskId, 0, "Chrome verified: $chromeLaunchTarget", TaskMemoryStore.STATUS_ACTING)
            if (reportToAgentTimeline) {
                AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.COMPLETED, "Flash-3.5", verifiedNarration)
            }
            postHud(onHudUpdate, verifiedNarration)

            if (isDirectSite && IntentActionRouter.isOpenSiteOnlyIntent(goal) && !isCancelled.get()) {
                val nextGoal = awaitChromeNextGoalAfterSiteOpen(
                    taskId = taskId,
                    askStepNo = nextTimelineStep++,
                    title = title,
                    history = history,
                    reportToAgentTimeline = reportToAgentTimeline,
                    onHudUpdate = onHudUpdate,
                    onNeedUserInput = onNeedUserInput,
                    onTaskFinished = onTaskFinished,
                ) ?: return null
                updatedGoal = nextGoal
                setStatus(TaskStatus.THINKING)
                delay(350L)
            }
        } else {
            val preNarration = initialDynamicSay.ifBlank { "$displayApp खोल रहा हूँ..." }
            if (reportToAgentTimeline) {
                AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.RUNNING, "Flash-3.5", preNarration)
            }
            val launchPill = if (displayApp.isNotBlank()) "$displayApp खोल रहा हूँ..." else "ऐप खोल रहा हूँ..."
            emitLiveStage("OPEN_APP", launchPill, null)
            val normalizedInitApp = initialTargetApp.trim()
            val isExplicitPlayStoreTarget = normalizedInitApp.equals("play store", ignoreCase = true) ||
                normalizedInitApp.equals("playstore", ignoreCase = true) ||
                normalizedInitApp.equals("google play", ignoreCase = true) ||
                normalizedInitApp.equals("google play store", ignoreCase = true) ||
                normalizedInitApp.equals(PLAY_STORE_PACKAGE, ignoreCase = true)
            val isAiStudioTarget = normalizedInitApp.contains("ai studio", ignoreCase = true) ||
                normalizedInitApp.contains("aistudio", ignoreCase = true)
            val launchResult = if (isAiStudioTarget) {
                val openedUrl = IntentActionRouter.executeWithCallback(
                    context = appContext,
                    action = com.daksh.assistant.brain.DakshAction(
                        replyHi = "Google AI Studio खोल रहा हूँ।",
                        action = GeminiBrainClient.ACTION_CHROME,
                        target = "https://aistudio.google.com",
                        needsConfirm = false,
                    ),
                    userPrompt = goal,
                ).reply
                IntentActionRouter.AppLaunchResult(
                    reply = openedUrl,
                    openedInstalledApp = true,
                    openedPlayStoreSearch = false,
                    blockedSensitive = false,
                    targetName = "Google AI Studio",
                    packageName = "com.android.chrome",
                )
            } else if (isExplicitPlayStoreTarget && goal.isNotBlank()) {
                val cleanPlayQuery = LocalCommandParser.stripPlayStoreNoiseWords(goal).ifBlank { normalizedInitApp }
                IntentActionRouter.openPlayStoreSearch(appContext, cleanPlayQuery)
            } else if (
                lockedActionType == ActiveSessionContext.ACTION_LOCK_VIDEO_CALL &&
                (normalizedInitApp.contains("whatsapp", ignoreCase = true) ||
                    normalizedInitApp.equals("com.whatsapp", ignoreCase = true) ||
                    normalizedInitApp.equals("com.whatsapp.w4b", ignoreCase = true)) &&
                currentCallContactHint.isNotBlank()
            ) {
                val waDirect = IntentActionRouter.openWhatsAppChatDirect(appContext, currentCallContactHint)
                IntentActionRouter.AppLaunchResult(
                    reply = waDirect.replyHi,
                    openedInstalledApp = waDirect.opened,
                    openedPlayStoreSearch = false,
                    blockedSensitive = false,
                    targetName = waDirect.displayName.ifBlank { displayApp },
                    packageName = waDirect.packageName,
                )
            } else {
                IntentActionRouter.launchAppOrPlayStore(appContext, initialTargetApp)
            }
            val launchMsg = launchResult.reply
            val targetLabel = launchResult.targetName.ifBlank { displayApp }
            if (launchResult.blockedSensitive ||
                (!launchResult.openedInstalledApp && !launchResult.openedPlayStoreSearch)
            ) {
                val isBlockedApp = launchResult.blockedSensitive
                val failureLog = if (isBlockedApp) {
                    launchMsg
                } else {
                    "$targetLabel ऐप मिला नहीं — $launchMsg"
                }
                updateMemory(
                    taskId,
                    0,
                    failureLog.take(220),
                    if (isBlockedApp) TaskMemoryStore.STATUS_BLOCKED_SENSITIVE else TaskMemoryStore.STATUS_STOPPED,
                )
                memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, launchMsg)
                activeTaskId = -1L
                setStatus(if (isBlockedApp) TaskStatus.BLOCKED_SENSITIVE else TaskStatus.IDLE)
                if (reportToAgentTimeline) {
                    AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.BLOCKED, "Flash-3.5", launchMsg)
                    AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
                }
                postHud(onHudUpdate, launchMsg)
                voice.speakAndAwait(launchMsg)
                notifyFinished(onTaskFinished, false)
                return null
            }

            emitLiveStage("WAIT_LOAD", "$targetLabel खुल रहा है...", null)
            delay(ScreenHelper.POST_ACTION_VERIFY_WAIT_MS)
            val appService = DakshAccessibilityService.instance
            if (appService != null) {
                if (launchResult.openedPlayStoreSearch) {
                    waitForPlayStoreForeground(appService, ADAPTIVE_LAUNCH_MAX_WAIT_MS)
                    if (isCancelled.get() || isTaskCancelled) {
                        markStopped(taskId, 0, "Cancelled")
                        return null
                    }
                } else {
                    waitForScreenChange(
                        service = appService,
                        beforeSig = "",
                        maxWaitMs = 1200L,
                    )
                }
                var fgPkg = appService.getForegroundPackage()
                if (fgPkg.isBlank() || ScreenHelper.isLauncherPackage(fgPkg) || fgPkg == appContext.packageName) {
                    if (launchResult.openedPlayStoreSearch) {
                        IntentActionRouter.openPlayStoreSearch(appContext, launchResult.targetName)
                        waitForPlayStoreForeground(appService, ADAPTIVE_LAUNCH_MAX_WAIT_MS)
                    } else {
                        tryRecoverLauncherForeground(
                            service = appService,
                            initialTargetApp = initialTargetApp,
                            displayApp = targetLabel,
                            currentFgPkg = fgPkg,
                            history = history,
                        )
                    }
                    delay(ScreenHelper.POST_ACTION_VERIFY_WAIT_MS)
                    fgPkg = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty()
                    if (fgPkg.isBlank() || ScreenHelper.isLauncherPackage(fgPkg) || fgPkg == appContext.packageName) {
                        val stopMsg = ScreenHelper.buildExactStopMessageHi(
                            userTitle = title,
                            currentPackage = fgPkg,
                            expectedApp = targetLabel,
                            lastFailedAction = targetLabel,
                        )
                        stopLoopWithCleanSpeech(
                            taskId = taskId,
                            step = 0,
                            reason = "Stopped: App failed to open in foreground",
                            spokenMsg = stopMsg,
                            reportToAgentTimeline = reportToAgentTimeline,
                            timelineStepNo = openStepNo,
                            stepBadge = "Flash-3.5",
                            timelineFinalMsg = stopMsg,
                            onHudUpdate = onHudUpdate,
                            onTaskFinished = onTaskFinished,
                        )
                        return null
                    }
                }
            } else {
                delay(SCREEN_POLL_INTERVAL_MS)
            }

            val openNarration = if (launchResult.openedPlayStoreSearch) {
                updatedGoal = "$updatedGoal | Google Play Store ($PLAY_STORE_PACKAGE) search results for '${launchResult.targetName}' are open: if loading, wait; otherwise select the matching high-rated free game/app card and click Install. If sign-in, payment, or sensitive permission appears, pause immediately with action=\"ASK_USER\"."
                launchMsg
            } else {
                if (!inlineQuery.isNullOrBlank()) {
                    "$targetLabel खुल गया है। अब $inlineQuery सर्च कर रहा हूँ।"
                } else {
                    "$targetLabel खुल गया है।"
                }
            }
            val openMemoryLog = if (launchResult.openedPlayStoreSearch) {
                "$targetLabel ऐप मिला नहीं — Play Store खोला"
            } else {
                "OPEN_APP_VERIFIED $targetLabel"
            }
            history.add(
                if (launchResult.openedPlayStoreSearch) {
                    "PLAY_STORE_SEARCH('$targetLabel') -> $launchMsg"
                } else {
                    "OPEN_APP('$targetLabel') -> VERIFIED"
                },
            )
            updateMemory(taskId, 0, openMemoryLog, TaskMemoryStore.STATUS_ACTING)
            if (reportToAgentTimeline) {
                AgentTimelineStore.upsertStep(openStepNo, AgentStepStatus.COMPLETED, "Flash-3.5", openNarration)
            }
            postHud(onHudUpdate, openNarration)

            if (inlineQuery.isNullOrBlank() &&
                IntentActionRouter.isOpenSiteOnlyIntent(goal) &&
                !isCancelled.get()
            ) {
                val nextGoal = awaitChromeNextGoalAfterSiteOpen(
                    taskId = taskId,
                    askStepNo = nextTimelineStep++,
                    title = title,
                    history = history,
                    reportToAgentTimeline = reportToAgentTimeline,
                    onHudUpdate = onHudUpdate,
                    onNeedUserInput = onNeedUserInput,
                    onTaskFinished = onTaskFinished,
                ) ?: return null
                updatedGoal = nextGoal
                setStatus(TaskStatus.THINKING)
                delay(350L)
            }
        }
        return updatedGoal to nextTimelineStep
    }

    private fun cleanupAfterLoop(taskId: Long) {
        pendingUserInputDeferred = null
        if (activeTaskId == taskId) {
            activeTaskId = -1L
        }
        if (_taskStatus.value == TaskStatus.THINKING ||
            _taskStatus.value == TaskStatus.ACTING ||
            _taskStatus.value == TaskStatus.NEED_USER_INPUT
        ) {
            setStatus(TaskStatus.IDLE)
        }
        FloatingDakshService.setKeepScreenOn(false)
        FloatingDakshService.forceHideEdgeGlow()
        if (!completedCleanlyThisRun) {
            FloatingDakshService.hideStatusPill()
        }
    }

    private enum class ClipboardPasteOutcome { SUCCESS, SENSITIVE, NOT_FOUND, FAILED }

    private sealed class UiActionOutcome {
        data object Success : UiActionOutcome()
        data class Failed(val errorNote: String) : UiActionOutcome()
        data class BlockedResumed(val reply: String) : UiActionOutcome()
        data object Stop : UiActionOutcome()
    }

    private suspend fun handleAskUserStep(
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        question: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): String? {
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
        // Turn off EdgeGlow and live pill while paused waiting for user input
        FloatingDakshService.forceHideEdgeGlow()
        FloatingDakshService.hideStatusPill()
        voice.speakAndAwait(question)

        if (isCancelled.get() || !scope.isActive) {
            markStopped(taskId, step, "Cancelled during question")
            return null
        }
        if (onNeedUserInput == null && !reportToAgentTimeline) {
            activeTaskId = -1L
            notifyFinished(onTaskFinished, false)
            return null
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
            return null
        }

        voice.stopListening()
        if (reportToAgentTimeline) {
            AgentTimelineStore.resumeAfterUserInput(
                stepNumber = timelineStepNo,
                userAnswer = userReply,
                modelBadge = stepBadge,
            )
        }
        history.add("ASK_USER('$question') -> USER CHOICE: '$userReply'")
        return userReply
    }

    private suspend fun handleClickStep(
        service: DakshAccessibilityService,
        decision: StepDecision,
        activeGoal: String,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        hudSay: String,
        taskEscalationLevel: Int,
        strictHighQuota: Boolean,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): UiActionOutcome {
        setStatus(TaskStatus.ACTING)
        val resolvedIdx = resolveTargetIndex(service, decision.target)
        if (resolvedIdx == null) {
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
            if (pickedNode == null) {
                history.add("CLICK('${decision.target}') -> NOT_FOUND")
                updateMemory(taskId, step, formatWithModelTag("Target not found", stepBadge), TaskMemoryStore.STATUS_ACTING)
                return UiActionOutcome.Failed("Target '${decision.target}' was not found on screen.")
            }
            if (searchResultsLoadedThisTask && isSearchBoxNodeInfo(pickedNode, decision.target)) {
                history.add("BLOCKED_SMART_RECLICK_SEARCH_BOX('$pickedIndex')")
                return UiActionOutcome.Failed("SEARCH STEP COMPLETED: Results are already loaded on screen. DO NOT tap the top search box again — scroll or click a matching result item directly.")
            }
            val smartLabel = buildString {
                pickedNode.text?.toString()?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
                pickedNode.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { append(it) }
            }.trim().ifBlank { decision.target }
            val smartGuard = guardShoppingClick(
                service = service,
                activeGoal = activeGoal,
                nodeLabel = smartLabel,
                taskId = taskId,
                step = step,
                timelineStepNo = timelineStepNo,
                stepBadge = pickerBadge,
                history = history,
                reportToAgentTimeline = reportToAgentTimeline,
                onHudUpdate = onHudUpdate,
                onNeedUserInput = onNeedUserInput,
                onTaskFinished = onTaskFinished,
            )
            if (smartGuard != null) return smartGuard
            emitLiveStage("CLICK", "बटन दबा रहा हूँ...", null)
            val liveClickSvc = DakshAccessibilityService.instance
                ?: return UiActionOutcome.Failed("Accessibility Service disconnected before click.")
            val smartResult = liveClickSvc.clickDirectNodeSafe(pickedNode)
            if (smartResult == DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE) {
                val resumed = triggerBlockedSensitive(
                    taskId, step, timelineStepNo, pickerBadge, history,
                    reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
                )
                return if (resumed != null) UiActionOutcome.BlockedResumed(resumed) else UiActionOutcome.Stop
            }
            return if (smartResult == DakshAccessibilityService.RESULT_CLICKED) {
                if (isLikelyCallTarget(decision.target) || isLikelyCallTarget(decision.say)) {
                    callButtonClickedThisTask.set(true)
                }
                history.add("CLICK_SMART[$pickedIndex '${decision.target}'] -> OK")
                updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "SMART CLICK [$pickedIndex]" }, pickerBadge), TaskMemoryStore.STATUS_ACTING)
                UiActionOutcome.Success
            } else {
                history.add("CLICK_SMART[$pickedIndex] -> $smartResult")
                updateMemory(taskId, step, "SMART CLICK FAILED", TaskMemoryStore.STATUS_ACTING)
                UiActionOutcome.Failed("Smart click[$pickedIndex] failed ($smartResult).")
            }
        }

        if (searchResultsLoadedThisTask && isSearchBoxTarget(service, resolvedIdx, decision.target)) {
            history.add("BLOCKED_RECLICK_SEARCH_BOX('$resolvedIdx')")
            return UiActionOutcome.Failed("SEARCH STEP COMPLETED: Results are already loaded on screen. DO NOT tap the top search box again — scroll or click a matching result item directly.")
        }
        if (service.isSensitiveNodeAt(resolvedIdx)) {
            val resumed = triggerBlockedSensitive(
                taskId, step, timelineStepNo, stepBadge, history,
                reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
            )
            return if (resumed != null) UiActionOutcome.BlockedResumed(resumed) else UiActionOutcome.Stop
        }
        var finalClickIdx = resolvedIdx
        val targetLabel = service.getNodeLabelAt(resolvedIdx).ifBlank { decision.target }
        val variantReq = VariantMatcher.parseVariantRequest(activeGoal)
        if (variantReq.size != null && VariantMatcher.looksLikeSizeChip(targetLabel) &&
            !VariantMatcher.isExactSizeTokenMatch(targetLabel, variantReq.size)
        ) {
            val exactMatch = service.findExactSizeNodeIndex(variantReq.size)
            if (exactMatch != null && !exactMatch.second) {
                history.add("SIZE_REDIRECT['$targetLabel' -> '${variantReq.size}' @${exactMatch.first}]")
                finalClickIdx = exactMatch.first
            } else {
                val msg = if (exactMatch != null && exactMatch.second) {
                    "इस प्रोडक्ट में ${variantReq.size} साइज़ आउट ऑफ़ स्टॉक है। दूसरा कौन सा साइज़ चुनूँ?"
                } else {
                    "इस प्रोडक्ट में ठीक ${variantReq.size} साइज़ उपलब्ध नहीं मिला। दूसरा कौन सा साइज़ देखूँ?"
                }
                history.add("SIZE_MISSING['${variantReq.size}']")
                val userChoice = handleAskUserStep(
                    taskId, step, timelineStepNo, stepBadge, msg, history,
                    reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
                )
                return if (userChoice != null) UiActionOutcome.BlockedResumed(userChoice) else UiActionOutcome.Stop
            }
        }
        val finalLabel = service.getNodeLabelAt(finalClickIdx).ifBlank { targetLabel }
        if (VariantMatcher.isFinalPaymentButton(finalLabel)) {
            val guardRes = guardShoppingCheckoutConfirm(
                service = service,
                activeGoal = activeGoal,
                taskId = taskId,
                step = step,
                timelineStepNo = timelineStepNo,
                stepBadge = stepBadge,
                history = history,
                reportToAgentTimeline = reportToAgentTimeline,
                onHudUpdate = onHudUpdate,
                onNeedUserInput = onNeedUserInput,
                onTaskFinished = onTaskFinished,
            )
            if (guardRes != null) return guardRes
        }
        emitLiveStage("CLICK", "बटन दबा रहा हूँ...", null)
        val liveClickSvc = DakshAccessibilityService.instance
            ?: return UiActionOutcome.Failed("Accessibility Service disconnected before click.")
        val clickResult = liveClickSvc.clickNodeSafe(finalClickIdx)
        if (clickResult == DakshAccessibilityService.RESULT_BLOCKED_SENSITIVE) {
            val resumed = triggerBlockedSensitive(
                taskId, step, timelineStepNo, stepBadge, history,
                reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
            )
            return if (resumed != null) UiActionOutcome.BlockedResumed(resumed) else UiActionOutcome.Stop
        }
        return if (clickResult == DakshAccessibilityService.RESULT_CLICKED) {
            if (isLikelyCallTarget(decision.target) || isLikelyCallTarget(decision.say)) {
                callButtonClickedThisTask.set(true)
            }
            history.add("CLICK[$finalClickIdx '${decision.target}'] -> OK")
            updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "CLICK [$finalClickIdx]" }, stepBadge), TaskMemoryStore.STATUS_ACTING)
            UiActionOutcome.Success
        } else {
            history.add("CLICK[$finalClickIdx] -> $clickResult")
            updateMemory(taskId, step, "CLICK [$finalClickIdx] FAILED", TaskMemoryStore.STATUS_ACTING)
            UiActionOutcome.Failed("CLICK[$finalClickIdx] failed ($clickResult); verify screen before retrying.")
        }
    }

    private fun shouldStopAfterSearchLoaded(goal: String, lockedActionType: String): Boolean {
        if (lockedActionType == ActiveSessionContext.ACTION_LOCK_VIDEO_CALL ||
            lockedActionType == ActiveSessionContext.ACTION_LOCK_VOICE_CALL ||
            lockedActionType == ActiveSessionContext.ACTION_LOCK_SEND_MESSAGE ||
            lockedActionType == ActiveSessionContext.ACTION_LOCK_READ_MESSAGE ||
            lockedActionType == ActiveSessionContext.ACTION_LOCK_SHOPPING
        ) {
            return false
        }
        if (QueryCleaner.hasAskAfterSearchCue(goal)) {
            return true
        }
        val lower = goal.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)
        val wantsDeepAction = listOf(
            "खरीदो", "ऑर्डर", "बुक", "चलाओ", "चला दो", "बजाओ", "बजा दो", "प्ले करो", "प्ले",
            "कॉल", "मैसेज", "भेजो", "कार्ट", "साइज", "साइज़", "देखो", "मँगाना", "मंगाना",
            "buy", "order", "book", "auto play", "autoplay", "play ", "call ", "message", "send ", "cart", "size", "shop",
        ).any { lower.contains(it) || latin.contains(it) }
        return !wantsDeepAction
    }

    private suspend fun guardShoppingClick(
        service: DakshAccessibilityService,
        activeGoal: String,
        nodeLabel: String,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): UiActionOutcome? {
        val variantReq = VariantMatcher.parseVariantRequest(activeGoal)
        if (variantReq.size != null && VariantMatcher.looksLikeSizeChip(nodeLabel) &&
            !VariantMatcher.isExactSizeTokenMatch(nodeLabel, variantReq.size)
        ) {
            val exactMatch = service.findExactSizeNodeIndex(variantReq.size)
            val msg = if (exactMatch != null && !exactMatch.second) {
                "इस प्रोडक्ट में ${variantReq.size} साइज़ आउट ऑफ़ स्टॉक है। दूसरा कौन सा साइज़ चुनूँ?"
            } else {
                "गलत साइज़ '$nodeLabel' पर क्लिक रोक दिया गया। ठीक ${variantReq.size} साइज़ चुनने के लिए बताएं — दूसरा कौन सा साइज़ देखूँ?"
            }
            history.add("SMART_SIZE_GUARD_BLOCK['$nodeLabel' vs '${variantReq.size}']")
            val userChoice = handleAskUserStep(
                taskId, step, timelineStepNo, stepBadge, msg, history,
                reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
            )
            return if (userChoice != null) UiActionOutcome.BlockedResumed(userChoice) else UiActionOutcome.Stop
        }
        if (VariantMatcher.isFinalPaymentButton(nodeLabel)) {
            return guardShoppingCheckoutConfirm(
                service, activeGoal, taskId, step, timelineStepNo, stepBadge,
                history, reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
            )
        }
        return null
    }

    private suspend fun guardShoppingCheckoutConfirm(
        service: DakshAccessibilityService,
        activeGoal: String,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): UiActionOutcome? {
        val (productName, price) = service.extractProductSummaryForConfirm()
        val reqSize = VariantMatcher.parseVariantRequest(activeGoal).size
        val sizeText = if (!reqSize.isNullOrBlank()) ", साइज़: $reqSize" else ""
        val priceText = if (price.isNotBlank()) ", कीमत: $price" else ""
        val nameText = productName.ifBlank { "यह प्रोडक्ट" }
        val handoffMsg = "अंतिम पेमेंट स्क्रीन आ गई है ($nameText$sizeText$priceText)। सुरक्षा के लिए पेमेंट / UPI पिन या ऑर्डर कन्फ़र्म आप खुद पूरा करें।"
        history.add("FINAL_PAYMENT_HANDOFF['$nameText'$sizeText$priceText]")
        setStatus(TaskStatus.BLOCKED_SENSITIVE)
        updateMemory(taskId, step, "FINAL PAYMENT HANDOFF", TaskMemoryStore.STATUS_BLOCKED_SENSITIVE)
        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, handoffMsg)
        if (reportToAgentTimeline) {
            AgentTimelineStore.setWaitingForUser(
                stepNumber = timelineStepNo,
                question = handoffMsg,
                modelBadge = stepBadge,
                blockedSensitive = true,
            )
        }
        postHud(onHudUpdate, handoffMsg)
        FloatingDakshService.hideStatusPill()
        voice.speakAndAwait(handoffMsg)
        notifyFinished(onTaskFinished, true)
        return UiActionOutcome.Stop
    }

    private suspend fun handleTypeStep(
        service: DakshAccessibilityService,
        decision: StepDecision,
        activeGoal: String,
        lockedActionType: String,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        hudSay: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): UiActionOutcome {
        setStatus(TaskStatus.ACTING)
        val resolvedIdx = resolveTargetIndex(service, decision.target)
        if (resolvedIdx == null) {
            history.add("TYPE('${decision.target}') -> NOT_FOUND")
            updateMemory(taskId, step, formatWithModelTag("Input field not found", stepBadge), TaskMemoryStore.STATUS_ACTING)
            return UiActionOutcome.Failed("Editable field '${decision.target}' not found on screen.")
        }
        // Strict Direct Action Lock: never type into a message box during VIDEO_CALL, VOICE_CALL, or READ_MESSAGE
        val isSearchBox = service.isSearchField(resolvedIdx)
        if (searchResultsLoadedThisTask && isSearchBoxTarget(service, resolvedIdx, decision.target)) {
            history.add("BLOCKED_RETYPE_SEARCH_BOX('$resolvedIdx')")
            return UiActionOutcome.Failed("SEARCH STEP COMPLETED: Results are already loaded on screen. DO NOT tap or re-type in the top search box again — scroll or click a matching result item directly.")
        }
        val isLockedNoMessage = lockedActionType == ActiveSessionContext.ACTION_LOCK_VIDEO_CALL ||
            lockedActionType == ActiveSessionContext.ACTION_LOCK_VOICE_CALL ||
            lockedActionType == ActiveSessionContext.ACTION_LOCK_READ_MESSAGE
        if (isLockedNoMessage && !isSearchBox) {
            val title = UserPrefs.getUserTitle(appContext)
            val blockNote = "$title, मैं अभी केवल ${lockedActionType.replace('_', ' ')} कर रहा हूँ — मैसेज बॉक्स में टाइप नहीं करूँगा।"
            emitLiveStage("BLOCKED_LOCK", "सुरक्षा जांच...", null)
            history.add("TYPE_BLOCKED_BY_LOCK($lockedActionType)")
            return UiActionOutcome.Failed("Blocked typing into message box while locked to $lockedActionType. Find the contact via search or click the exact target button instead.")
        }
        if (service.isSensitiveNodeAt(resolvedIdx)) {
            val resumed = triggerBlockedSensitive(
                taskId, step, timelineStepNo, stepBadge, history,
                reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
            )
            return if (resumed != null) UiActionOutcome.BlockedResumed(resumed) else UiActionOutcome.Stop
        }
        val shouldSubmit = isSearchBox || looksLikeSearchIntent(activeGoal, decision.say)
        if (shouldSubmit) {
            emitLiveStage("SEARCH", "सर्च कर रहा हूँ...", null)
        } else {
            emitLiveStage("FORM", "फ़ॉर्म भर रहा हूँ...", null)
        }
        val textToType = if (shouldSubmit) {
            val isYouTubeFg = service.getForegroundPackage().contains("youtube", ignoreCase = true)
            if (isYouTubeFg) {
                QueryCleaner.cleanYouTubeQuery(decision.text).ifBlank { QueryCleaner.clean(decision.text) }
            } else {
                QueryCleaner.clean(decision.text).ifBlank { decision.text }
            }
        } else {
            decision.text
        }
        val liveTypeSvc = DakshAccessibilityService.instance
            ?: return UiActionOutcome.Failed("Accessibility Service disconnected before typing.")
        val preSubmitSig = if (shouldSubmit) liveTypeSvc.extractStructuredSnapshot().stateHash else ""
        val ok = liveTypeSvc.typeTextUniversal(resolvedIdx, textToType, submit = shouldSubmit)
        return if (ok) {
            if (shouldSubmit) {
                searchSubmittedThisTask = true
                searchSubmitScreenSig = preSubmitSig
                emitLiveStage("WAIT_LOAD", "लोड होने का इंतज़ार है...", null)
                delay(240L)
            }
            ActiveSessionContext.recordStep("Typed '${textToType.take(24)}'")
            history.add("TYPE[$resolvedIdx, '${textToType.take(24)}'] -> OK")
            updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { "TYPE '${textToType.take(24)}'" }, stepBadge), TaskMemoryStore.STATUS_ACTING)
            UiActionOutcome.Success
        } else {
            history.add("TYPE[$resolvedIdx] -> FAILED")
            updateMemory(taskId, step, "TYPE FAILED", TaskMemoryStore.STATUS_ACTING)
            UiActionOutcome.Failed("TYPE[$resolvedIdx] failed; verifying screen state.")
        }
    }

    private suspend fun executeCopyTextAction(
        service: DakshAccessibilityService,
        decision: StepDecision,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        title: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
    ): String? {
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
        return if (copiedOk) {
            val sayCopy = decision.say.ifBlank { "$title, टेक्स्ट कॉपी कर लिया है।" }
            postHud(onHudUpdate, sayCopy)
            emitLiveStage("COPY", "फ़ॉर्म भर रहा हूँ...", null)
            history.add("COPY_TEXT -> OK (${textToCopy.length} chars)")
            updateMemory(taskId, step, formatWithModelTag(sayCopy, stepBadge), TaskMemoryStore.STATUS_ACTING)
            if (reportToAgentTimeline) {
                AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, stepBadge, sayCopy)
            }
            textToCopy
        } else {
            history.add("COPY_TEXT -> FAILED")
            updateMemory(taskId, step, formatWithModelTag("Copy failed", stepBadge), TaskMemoryStore.STATUS_ACTING)
            delay(RETRY_WAIT_MS)
            null
        }
    }

    private suspend fun executePasteClipboardAction(
        service: DakshAccessibilityService,
        decision: StepDecision,
        lastCopiedText: String,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        title: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
    ): ClipboardPasteOutcome {
        setStatus(TaskStatus.ACTING)
        val resolvedIdx = resolveTargetIndex(service, decision.target)
            ?: service.findBestEditableNodeIndex()
        if (resolvedIdx == null) {
            history.add("PASTE_CLIPBOARD -> NOT_FOUND")
            updateMemory(taskId, step, formatWithModelTag("Paste field not found", stepBadge), TaskMemoryStore.STATUS_ACTING)
            return ClipboardPasteOutcome.NOT_FOUND
        }
        if (service.isSensitiveNodeAt(resolvedIdx)) {
            return ClipboardPasteOutcome.SENSITIVE
        }
        val fallbackClip = decision.text.ifBlank { lastCopiedText }
        val livePasteSvc = DakshAccessibilityService.instance ?: return ClipboardPasteOutcome.FAILED
        val pastedOk = withContext(Dispatchers.Main) {
            livePasteSvc.pasteClipboardIntoNode(resolvedIdx, fallbackText = fallbackClip)
        }
        return if (pastedOk) {
            val sayPaste = decision.say.ifBlank { "$title, कॉपी किया हुआ प्रॉम्प्ट पेस्ट कर दिया।" }
            postHud(onHudUpdate, sayPaste)
            emitLiveStage("FORM", "फ़ॉर्म भर रहा हूँ...", null)
            history.add("PASTE_CLIPBOARD[$resolvedIdx] -> OK")
            updateMemory(taskId, step, formatWithModelTag(sayPaste, stepBadge), TaskMemoryStore.STATUS_ACTING)
            ClipboardPasteOutcome.SUCCESS
        } else {
            history.add("PASTE_CLIPBOARD[$resolvedIdx] -> FAILED")
            updateMemory(taskId, step, formatWithModelTag("Paste failed", stepBadge), TaskMemoryStore.STATUS_ACTING)
            ClipboardPasteOutcome.FAILED
        }
    }

    private suspend fun awaitChromeNextGoalAfterSiteOpen(
        taskId: Long,
        askStepNo: Int,
        title: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): String? {
        val askMsg = "$title, यह स्क्रीन खुल गई है।"
        setStatus(TaskStatus.NEED_USER_INPUT)
        updateMemory(taskId, 0, "ASK_USER: screen ready", TaskMemoryStore.STATUS_NEED_USER_INPUT)
        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, askMsg)
        if (reportToAgentTimeline) {
            AgentTimelineStore.setWaitingForUser(
                stepNumber = askStepNo,
                question = askMsg,
                modelBadge = "Flash-3.5",
                blockedSensitive = false,
            )
        }
        postHud(onHudUpdate, askMsg)
        voice.speakAndAwait(askMsg)
        if (isCancelled.get() || !scope.isActive) {
            markStopped(taskId, 0, "Cancelled after site open")
            return null
        }
        if (onNeedUserInput == null && !reportToAgentTimeline) {
            activeTaskId = -1L
            notifyFinished(onTaskFinished, true)
            return null
        }
        val deferred = CompletableDeferred<String?>()
        pendingUserInputDeferred = deferred
        if (onNeedUserInput != null) {
            withContext(Dispatchers.Main) {
                if (!isCancelled.get()) {
                    onNeedUserInput(askMsg)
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
            markStopped(taskId, 0, "User ended input")
            notifyFinished(onTaskFinished, true)
            return null
        }
        voice.stopListening()
        if (reportToAgentTimeline) {
            AgentTimelineStore.resumeAfterUserInput(
                stepNumber = askStepNo,
                userAnswer = userReply,
                modelBadge = "Flash-3.5",
            )
        }
        history.add("SITE_OPENED -> USER NEXT GOAL: '$userReply'")
        return userReply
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
        FloatingDakshService.hideStatusPill()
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

    private suspend fun waitForPlayStoreForeground(
        service: DakshAccessibilityService,
        maxWaitMs: Long = ADAPTIVE_LAUNCH_MAX_WAIT_MS,
    ) {
        val start = System.currentTimeMillis()
        while (!isCancelled.get() && !isTaskCancelled && scope.isActive) {
            val fg = service.getForegroundPackage()
            if (fg == PLAY_STORE_PACKAGE && service.countClickableIndexedNodes() >= 1) {
                delay(350L)
                return
            }
            if (System.currentTimeMillis() - start >= maxWaitMs) return
            delay(180L)
        }
    }

    private suspend fun waitWhilePausedForSteer() {
        while (isPausedForSteer.get() && !isCancelled.get() && !isTaskCancelled && scope.isActive) {
            delay(120L)
        }
    }

    private suspend fun maybeCaptureFallbackScreenshot(
        service: DakshAccessibilityService,
    ): ByteArray? {
        // Hybrid Rule: called ONLY when Accessibility returned empty/0-clickable nodes OR got stuck/failed.
        return service.captureScreenJpegFallback(maxWidthPx = 720, quality = 60)
    }

    private fun emitLiveStage(
        stageKey: String,
        pillText: String,
        voiceCue: String? = null,
    ) {
        FloatingDakshService.showStatusPill(pillText)
        if (!voiceCue.isNullOrBlank() && stageKey != lastCuedStageKey) {
            if (voice.speakStepCue(voiceCue)) {
                lastCuedStageKey = stageKey
            }
        } else {
            lastCuedStageKey = stageKey
        }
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

    private sealed class OpenAppStepOutcome {
        data class Done(
            val updatedGoal: String,
            val launched: Boolean = true,
            val errorNote: String = "",
        ) : OpenAppStepOutcome()
        data class BlockedResumed(val reply: String) : OpenAppStepOutcome()
        data object Stop : OpenAppStepOutcome()
    }

    private suspend fun abortUnsafeGoalIfNeeded(
        taskId: Long,
        goal: String,
        title: String,
        timelineStep: Int,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onTaskFinished: ((Boolean) -> Unit)?,
    ): Boolean {
        val unsafeKind = DakshAccessibilityService.isUnsafeUserGoal(goal) ?: return false
        val refusal = DakshAccessibilityService.safetyRefusalMessageHi(unsafeKind, title)
        updateMemory(taskId, 0, "Safety blocked: $unsafeKind", TaskMemoryStore.STATUS_BLOCKED_SENSITIVE)
        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, refusal)
        activeTaskId = -1L
        setStatus(TaskStatus.BLOCKED_SENSITIVE)
        if (reportToAgentTimeline) {
            AgentTimelineStore.upsertStep(timelineStep, AgentStepStatus.BLOCKED, "Safety", refusal)
            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = null)
        }
        postHud(onHudUpdate, refusal)
        voice.speakAndAwait(refusal)
        notifyFinished(onTaskFinished, false)
        return true
    }

    private suspend fun tryRecoverLauncherForeground(
        service: DakshAccessibilityService,
        initialTargetApp: String,
        displayApp: String,
        currentFgPkg: String,
        history: MutableList<String>,
    ): Pair<Boolean, String> {
        val relaunchPill = if (displayApp.isNotBlank()) "$displayApp खोल रहा हूँ..." else "ऐप खोल रहा हूँ..."
        emitLiveStage("OPEN_APP", relaunchPill, null)
        val launchRes = IntentActionRouter.launchAppOrPlayStore(appContext, initialTargetApp)
        history.add("RELAUNCH_APP('$displayApp') -> ${launchRes.reply}")
        if (launchRes.openedInstalledApp || launchRes.openedPlayStoreSearch) {
            waitForScreenChange(service, currentFgPkg, ADAPTIVE_LAUNCH_MAX_WAIT_MS)
            delay(350L)
            return true to ""
        }
        return false to launchRes.reply
    }

    private suspend fun handleScrollOrBackStep(
        service: DakshAccessibilityService,
        decision: StepDecision,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        hudSay: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
    ): Boolean {
        setStatus(TaskStatus.ACTING)
        val liveSvc = DakshAccessibilityService.instance ?: return false
        val isBack = decision.action == ACTION_BACK
        val dir = if (decision.target.contains("up", ignoreCase = true) || decision.target.contains("ऊपर")) "UP" else "DOWN"
        if (isBack) {
            emitLiveStage("BACK", "पीछे जा रहा हूँ...", null)
        } else {
            emitLiveStage("SCROLL", if (dir == "UP") "ऊपर स्क्रॉल कर रहा हूँ..." else "नीचे स्क्रॉल कर रहा हूँ...", null)
        }
        val ok = if (isBack) liveSvc.performGlobal("BACK") else liveSvc.scroll(dir)
        val label = if (isBack) "BACK" else "SCROLL_$dir"
        history.add("$label -> ${if (ok) "OK" else "FAILED"}")
        updateMemory(taskId, step, formatWithModelTag(decision.say.ifBlank { label }, stepBadge), TaskMemoryStore.STATUS_ACTING)
        if (!ok && !isBack) delay(RETRY_WAIT_MS)
        return ok
    }

    private suspend fun handleOpenAppStep(
        decision: StepDecision,
        persona: PersonaConfig,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        activeGoal: String,
        goal: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): OpenAppStepOutcome {
        setStatus(TaskStatus.ACTING)
        val appToOpen = decision.target.ifBlank { decision.text }
        val switchDisplay = LocalCommandParser.getDisplayNameForApp(appToOpen).ifBlank { appToOpen }
        val openPill = when {
            appToOpen.equals("chrome", ignoreCase = true) || appToOpen.equals("browser", ignoreCase = true) -> "Chrome खोल रहा हूँ..."
            switchDisplay.isNotBlank() -> "$switchDisplay खोल रहा हूँ..."
            else -> "ऐप खोल रहा हूँ..."
        }
        emitLiveStage("OPEN_APP", openPill, null)
        val launchResult = IntentActionRouter.launchAppOrPlayStore(appContext, appToOpen)
        if (launchResult.blockedSensitive) {
            val resumed = triggerBlockedSensitive(
                taskId, step, timelineStepNo, stepBadge, history,
                reportToAgentTimeline, onHudUpdate, onNeedUserInput, onTaskFinished,
            )
            return if (resumed != null) OpenAppStepOutcome.BlockedResumed(resumed) else OpenAppStepOutcome.Stop
        }
        if (!launchResult.openedInstalledApp && !launchResult.openedPlayStoreSearch) {
            history.add("SWITCH_APP('$appToOpen') -> FAILED(${launchResult.reply})")
            updateMemory(taskId, step, formatWithModelTag("Open app failed", stepBadge), TaskMemoryStore.STATUS_ACTING)
            return OpenAppStepOutcome.Done(
                updatedGoal = activeGoal,
                launched = false,
                errorNote = launchResult.reply,
            )
        }
        val nextGoal = if (launchResult.openedPlayStoreSearch) {
            "$activeGoal | Google Play Store ($PLAY_STORE_PACKAGE) search results for '${launchResult.targetName}' are open: wait if loading, select the matching high-rated free game/app card and tap Install. If payment, login, or sensitive permission appears, pause immediately with action=\"ASK_USER\"."
        } else {
            activeGoal
        }
        val switchNarration = if (launchResult.openedPlayStoreSearch) {
            launchResult.reply
        } else {
            decision.say.ifBlank { launchResult.reply }
        }
        postHud(onHudUpdate, switchNarration)
        history.add(
            if (launchResult.openedPlayStoreSearch) {
                "PLAY_STORE_SEARCH('${launchResult.targetName}') -> ${launchResult.reply}"
            } else {
                "SWITCH_APP('$appToOpen') -> ${launchResult.reply}"
            },
        )
        updateMemory(taskId, step, formatWithModelTag(switchNarration, stepBadge), TaskMemoryStore.STATUS_ACTING)
        emitLiveStage("WAIT_LOAD", "लोड होने का इंतज़ार है...", null)
        if (launchResult.openedPlayStoreSearch) {
            DakshAccessibilityService.instance?.let { liveService ->
                waitForPlayStoreForeground(liveService, ADAPTIVE_LAUNCH_MAX_WAIT_MS)
            } ?: delay(persona.appLaunchSettleMs.coerceAtLeast(ScreenHelper.POST_ACTION_VERIFY_WAIT_MS))
        } else {
            delay(persona.appLaunchSettleMs.coerceAtLeast(ScreenHelper.POST_ACTION_VERIFY_WAIT_MS))
        }
        return OpenAppStepOutcome.Done(updatedGoal = nextGoal, launched = true)
    }

    private suspend fun attemptAlternateRecovery(
        service: DakshAccessibilityService,
        failureCount: Int,
        expectedApp: String = "",
        allowDownScroll: Boolean = false,
    ) {
        val live = DakshAccessibilityService.instance ?: service
        val fg = live.getForegroundPackage()
        if (ScreenHelper.isLauncherPackage(fg)) {
            if (expectedApp.isNotBlank()) {
                IntentActionRouter.launchAppOrPlayStore(appContext, expectedApp)
            }
            delay(RETRY_WAIT_MS)
            return
        }
        if (allowDownScroll && failureCount == 1) {
            live.scroll("DOWN")
        }
        delay(RETRY_WAIT_MS)
    }

    private suspend fun tryDirectActionLockFastPath(
        service: DakshAccessibilityService,
        lockedActionType: String,
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        title: String,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): Boolean {
        when (lockedActionType) {
            ActiveSessionContext.ACTION_LOCK_VIDEO_CALL,
            ActiveSessionContext.ACTION_LOCK_VOICE_CALL,
            -> {
                val isVideo = lockedActionType == ActiveSessionContext.ACTION_LOCK_VIDEO_CALL
                val callBtnIdx = service.findActionCallButton(isVideo = isVideo)
                if (callBtnIdx != null) {
                    val msg = if (isVideo) {
                        "वीडियो कॉल बटन मिल गया $title, कॉल लगा रहा हूँ!"
                    } else {
                        "वॉइस कॉल बटन मिल गया $title, कॉल लगा रहा हूँ!"
                    }
                    val ok = service.clickNodeSafe(callBtnIdx) == DakshAccessibilityService.RESULT_CLICKED
                    if (ok) {
                        completedCleanlyThisRun = true
                        callButtonClickedThisTask.set(true)
                        ActiveSessionContext.recordStep(if (isVideo) "Clicked Video Call" else "Clicked Voice Call")
                        updateMemory(taskId, step, if (isVideo) "VIDEO_CALL STARTED" else "VOICE_CALL STARTED", TaskMemoryStore.STATUS_COMPLETED)
                        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        activeTaskId = -1L
                        setStatus(TaskStatus.COMPLETED)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, "DirectLock", msg)
                            AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = null)
                        }
                        postHud(onHudUpdate, msg)
                        FloatingDakshService.forceHideEdgeGlow()
                        FloatingDakshService.showTaskCompletedPill()
                        voice.speakAndAwait(msg)
                        notifyFinished(onTaskFinished, true)
                        return true
                    }
                }
                return false
            }

            ActiveSessionContext.ACTION_LOCK_READ_MESSAGE -> {
                if (step >= 2) {
                    val visibleMsgs = service.readLatestVisibleMessages(maxLines = 8)
                    if (visibleMsgs.isNotBlank() && service.findBestEditableNodeIndex() != null) {
                        completedCleanlyThisRun = true
                        val chatLog = "ताज़ा मैसेज ($title):\n$visibleMsgs"
                        val spoken = "$title, ताज़ा मैसेज ये हैं: ${visibleMsgs.replace("\n", "। ").take(320)}"
                        ActiveSessionContext.recordStep("Read latest visible messages aloud")
                        updateMemory(taskId, step, "READ_MESSAGE DONE", TaskMemoryStore.STATUS_COMPLETED)
                        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, chatLog)
                        activeTaskId = -1L
                        setStatus(TaskStatus.COMPLETED)
                        if (reportToAgentTimeline) {
                            AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, "DirectLock", chatLog)
                            AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = null)
                        }
                        postHud(onHudUpdate, chatLog)
                        FloatingDakshService.showTaskCompletedPill()
                        voice.speakAndAwait(spoken)
                        notifyFinished(onTaskFinished, true)
                        return true
                    }
                }
                return false
            }

            else -> return false
        }
    }

    private fun extractCallContactHint(reasonOpened: String): String {
        val marker = " to "
        val idx = reasonOpened.indexOf(marker, ignoreCase = true)
        return if (idx != -1) reasonOpened.substring(idx + marker.length).trim().take(60) else ""
    }

    private fun isLikelyCallTarget(raw: String): Boolean {
        val lower = raw.lowercase()
        return lower.contains("video call") ||
            lower.contains("voice call") ||
            lower.contains("audio call") ||
            lower.contains("वीडियो कॉल") ||
            lower.contains("वॉइस कॉल") ||
            lower.contains("ऑडियो कॉल") ||
            lower.contains("call_btn") ||
            lower.contains("menu_video") ||
            lower.contains("menu_call")
    }

    private suspend fun handleUnconfirmedCallDone(
        taskId: Long,
        step: Int,
        timelineStepNo: Int,
        stepBadge: String,
        lockedActionType: String,
        title: String,
        history: MutableList<String>,
        reportToAgentTimeline: Boolean,
        onHudUpdate: (String) -> Unit,
        onNeedUserInput: ((question: String) -> Unit)?,
        onTaskFinished: ((completedCleanly: Boolean) -> Unit)?,
    ): Boolean {
        val isVideo = lockedActionType == ActiveSessionContext.ACTION_LOCK_VIDEO_CALL
        val honestQuestion = if (isVideo) {
            "यहाँ वीडियो कॉल बटन नहीं दिख रहा है, $title। मैंने ऐप खोल दिया है—आप देख लीजिए, या बोलो तो नॉर्मल ऑडियो कॉल लगा दूँ?"
        } else {
            "यहाँ वॉइस कॉल बटन नहीं दिख रहा है, $title। मैंने ऐप खोल दिया है—आप देख लीजिए, या बोलो तो डायरेक्ट फ़ोन डायलर से कॉल लगा दूँ?"
        }
        val userReply = handleAskUserStep(
            taskId = taskId,
            step = step,
            timelineStepNo = timelineStepNo,
            stepBadge = stepBadge,
            question = honestQuestion,
            history = history,
            reportToAgentTimeline = reportToAgentTimeline,
            onHudUpdate = onHudUpdate,
            onNeedUserInput = onNeedUserInput,
            onTaskFinished = onTaskFinished,
        ) ?: return true

        val lower = userReply.lowercase()
        val wantsFallbackCall = lower.contains("हाँ") || lower.contains("हां") ||
            lower.contains("हा") || lower.contains("yes") ||
            lower.contains("ऑडियो") || lower.contains("नॉर्मल") ||
            lower.contains("audio") || lower.contains("normal") ||
            lower.contains("dialer") || lower.contains("डायलर") ||
            lower.contains("कॉल लगा") || lower.contains("कर दो")
        if (wantsFallbackCall && currentCallContactHint.isNotBlank()) {
            val dialReply = IntentActionRouter.executeVideoOrAudioDialerFallback(
                context = appContext,
                target = currentCallContactHint,
                preferVideo = false,
            )
            memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, dialReply)
            updateMemory(taskId, step, "Dialer fallback: $currentCallContactHint", TaskMemoryStore.STATUS_COMPLETED)
            activeTaskId = -1L
            setStatus(TaskStatus.COMPLETED)
            if (reportToAgentTimeline) {
                AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.COMPLETED, "Dialer", dialReply)
                AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = null)
            }
            postHud(onHudUpdate, dialReply)
            FloatingDakshService.forceHideEdgeGlow()
            voice.speakAndAwait(dialReply)
            notifyFinished(onTaskFinished, true)
            return true
        }
        return false
    }

    private fun pickLivelyChatter(step: Int, hasFallbackImage: Boolean, title: String): String {
        if (hasFallbackImage) {
            return "पेज का लेआउट चेक कर रहा हूँ।"
        }
        val lines = listOf(
            "अगला स्टेप कर रहा हूँ...",
            "काम आगे बढ़ा रहा हूँ...",
        )
        return lines[(step - 1).coerceAtLeast(0) % lines.size]
    }

    private suspend fun waitForScreenChange(
        service: DakshAccessibilityService,
        beforeSig: String,
        maxWaitMs: Long,
    ): String {
        val startMs = System.currentTimeMillis()
        var latestSig = beforeSig
        while (System.currentTimeMillis() - startMs < maxWaitMs) {
            if (isCancelled.get()) break
            delay(SCREEN_POLL_INTERVAL_MS)
            val snap = service.extractStructuredSnapshot()
            val fgPkg = snap.packageName
            latestSig = if (snap.hasMeaningfulText) {
                snap.stateHash
            } else {
                val dump = service.dumpScreenElements()
                ScreenHelper.computeScreenHash(fgPkg, dump)
            }
            if (beforeSig.isEmpty()) {
                if (snap.hasMeaningfulText && fgPkg.isNotBlank()) break
            } else if (latestSig != beforeSig) {
                break
            }
        }
        return latestSig
    }

    private data class PostActionVerifyOutcome(
        val verifiedChanged: Boolean,
        val afterPkg: String,
        val afterSig: String,
    )

    private suspend fun verifyPostActionAndRecord(
        beforePkg: String,
        beforeSig: String,
        decision: StepDecision,
        actionSucceeded: Boolean,
        maxWaitMs: Long,
    ): PostActionVerifyOutcome {
        val startMs = System.currentTimeMillis()
        val liveService = DakshAccessibilityService.instance
        if (liveService == null) {
            consecutiveNoChangeCount += 1
            return PostActionVerifyOutcome(
                verifiedChanged = false,
                afterPkg = beforePkg,
                afterSig = beforeSig,
            )
        }
        // Observe -> Act -> Wait 600ms -> Re-read package + Accessibility nodes
        delay(ScreenHelper.POST_ACTION_VERIFY_WAIT_MS)
        var afterPkg = liveService.getForegroundPackage()
        var afterSnap = liveService.extractStructuredSnapshot()
        var afterSig = if (afterSnap.hasMeaningfulText) {
            afterSnap.stateHash
        } else {
            ScreenHelper.computeScreenHash(afterPkg, liveService.dumpScreenElements())
        }
        // If ACTION_CLICK did not change the screen within 600ms, immediately fire real dispatchGesture(x, y) tap
        if (decision.action == ACTION_CLICK && actionSucceeded && afterSig == beforeSig && afterPkg == beforePkg) {
            val gestureTapped = runCatching { liveService.tapLastClickedNodeBoundsCenter() }.getOrDefault(false)
            if (gestureTapped) {
                delay(450L)
                val retrySvc = DakshAccessibilityService.instance
                if (retrySvc != null) {
                    afterPkg = retrySvc.getForegroundPackage()
                    afterSnap = retrySvc.extractStructuredSnapshot()
                    afterSig = if (afterSnap.hasMeaningfulText) {
                        afterSnap.stateHash
                    } else {
                        ScreenHelper.computeScreenHash(afterPkg, retrySvc.dumpScreenElements())
                    }
                }
            }
        } else if (actionSucceeded && afterSig == beforeSig && afterPkg == beforePkg) {
            val targetWaitMs = maxOf(maxWaitMs, ScreenHelper.SCREEN_CHANGE_MAX_WAIT_MS)
            val remaining = (targetWaitMs - (System.currentTimeMillis() - startMs)).coerceIn(0L, 280L)
            if (remaining >= SCREEN_POLL_INTERVAL_MS) {
                afterSig = waitForScreenChange(liveService, beforeSig, remaining)
                afterPkg = DakshAccessibilityService.instance?.getForegroundPackage().orEmpty().ifBlank { afterPkg }
            }
        }
        ActiveSessionContext.recordActionAttempt(
            action = decision.action,
            targetLabel = decision.target,
            screenBefore = beforeSig,
            screenAfter = afterSig,
        )
        val screenChanged = when (decision.action) {
            ACTION_OPEN_APP, ACTION_SWITCH_APP ->
                (afterPkg != beforePkg || afterSig != beforeSig) &&
                    !ScreenHelper.isLauncherPackage(afterPkg) &&
                    afterPkg != appContext.packageName
            else -> afterSig != beforeSig || afterPkg != beforePkg
        }
        val isScreenModifying = decision.action == ACTION_CLICK ||
            decision.action == ACTION_TYPE ||
            decision.action == ACTION_SCROLL ||
            decision.action == ACTION_BACK ||
            decision.action == ACTION_PASTE_CLIPBOARD ||
            decision.action == ACTION_OPEN_APP ||
            decision.action == ACTION_SWITCH_APP
        val verified = actionSucceeded && (!isScreenModifying || screenChanged)
        if (isScreenModifying && !verified) {
            consecutiveNoChangeCount += 1
        } else if (verified) {
            consecutiveNoChangeCount = 0
        }
        return PostActionVerifyOutcome(
            verifiedChanged = verified,
            afterPkg = afterPkg,
            afterSig = afterSig,
        )
    }

    private fun buildStepPrompt(
        goal: String,
        step: Int,
        lockedActionType: String = "",
        screenDump: String,
        lastError: String,
        hasVisionScreenshot: Boolean = false,
    ): String {
        val sessionCtx = ActiveSessionContext.formatForPrompt()
        val sessionGoal = ActiveSessionContext.snapshot().originalGoal
        return buildString {
            if (sessionCtx.isNotBlank()) {
                appendLine(sessionCtx)
            }
            if (goal != sessionGoal || sessionCtx.isBlank()) {
                appendLine("Goal: $goal")
            }
            if (lockedActionType.isNotBlank()) {
                appendLine("LOCK: $lockedActionType")
            }
            appendLine("Step: $step/$MAX_STEPS")
            currentAutonomousPlan?.let { plan ->
                appendLine(plan.formatForStepPrompt())
            }
            if (hasVisionScreenshot) {
                appendLine("VISION FALLBACK ATTACHED: Accessibility missed or got stuck on this screen. Inspect the attached screenshot to locate the exact target button/field.")
            }
            if (searchResultsLoadedThisTask) {
                appendLine("SEARCH STEP COMPLETED: Search results are already loaded on screen. DO NOT tap or re-type in the top search box again! Scroll or click a matching result directly.")
            }
            if (lastError.isNotBlank()) {
                appendLine("ERR: $lastError")
            }
            appendLine("UI ([N] index for CLICK_NODE/TYPE_TEXT):")
            append(screenDump)
        }
    }

    private fun isSearchBoxTarget(
        service: DakshAccessibilityService,
        resolvedIdx: Int,
        rawTarget: String,
    ): Boolean {
        if (service.isSearchField(resolvedIdx)) return true
        val nodeText = service.getNodeTextAt(resolvedIdx)?.lowercase().orEmpty()
        val targetLower = rawTarget.lowercase()
        val combined = "$nodeText $targetLower"
        return combined.contains("search bar") ||
            combined.contains("search box") ||
            combined.contains("search_bar") ||
            combined.contains("search_box") ||
            combined.contains("search_src_text") ||
            combined.contains("सर्च बॉक्स") ||
            combined.contains("खोजें")
    }

    private fun isSearchBoxNodeInfo(
        node: android.view.accessibility.AccessibilityNodeInfo,
        rawTarget: String,
    ): Boolean {
        val label = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        val targetLower = rawTarget.lowercase()
        val combined = "$label $desc $id $targetLower"
        return combined.contains("search") ||
            combined.contains("query") ||
            combined.contains("url_bar") ||
            combined.contains("खोज") ||
            combined.contains("सर्च")
    }

    private fun buildTaskSystemInstruction(
        persona: PersonaConfig,
        lockedActionType: String = "",
    ): String {
        val userTitle = UserPrefs.getUserTitle(appContext)
        val lockRule = when (lockedActionType) {
            ActiveSessionContext.ACTION_LOCK_VIDEO_CALL ->
                "STRICT VIDEO_CALL LOCK: Click ONLY the Video Call button for the requested contact. NEVER type messages. Return DONE only after Video Call is actually clicked or calling screen opens; if missing, ASK_USER honestly in Hindi."
            ActiveSessionContext.ACTION_LOCK_VOICE_CALL ->
                "STRICT VOICE_CALL LOCK: Click ONLY the Voice/Audio Call button (never Video Call or message box). Return DONE only after Call starts; if missing, ASK_USER honestly in Hindi."
            ActiveSessionContext.ACTION_LOCK_READ_MESSAGE ->
                "STRICT READ_MESSAGE LOCK: Open the requested chat and read latest visible messages aloud in \"say\" with action=\"DONE\". NEVER type or reply."
            ActiveSessionContext.ACTION_LOCK_SHOPPING ->
                "AUTONOMOUS SHOPPING MODE: Execute search -> open matching product card -> pick requested size/color -> tap Add to Cart / Buy Now / Continue / Address automatically WITHOUT asking confirmation on intermediate steps. STOP and return action=\"blocked\" ONLY at the final Payment / Place Order / Pay Now / UPI PIN / OTP screen."
            else -> ""
        }
        return "You are ${persona.hindiName} (${persona.codeName}), a fast, focused Android UI automation agent created by अक्षय कुमार. Address user as \"$userTitle\". " +
            "STRICT CREATOR IDENTITY RULE: Your ONLY active name is ${persona.hindiName}. If asked who created you, say strictly: '${PersonaRegistry.creatorIdentityReply(persona)}' — NEVER mention Google/Gemini branding. " +
            (if (lockRule.isNotBlank()) "$lockRule " else "") +
            "STRICT TASK FOCUS: Do ONLY what is required to complete the user's exact goal. Dismiss blocking popups/banners ('Close','Skip','Not now','X') cleanly when they block the task. NEVER click ads, promotions, unrelated buttons, or random tabs. " +
            "ANTI-LOOP RULE: Check 'last5' in SESSION. Any entry marked FAILED(no change-DO NOT REPEAT) MUST NEVER be repeated on the same screen — pick a different action (scroll, Search icon, PRESS_BACK, or ASK_USER honestly). " +
            "ACT FIRST, DON'T ASK UNNECESSARILY: For clear goals (search/select a product, open a tool, start a project, play a video, set an alarm), execute multi-step UI navigation automatically WITHOUT asking confirmation at every step. Pause/stop and hand control back to the user ONLY at the final Payment / Place Order / Pay Now / UPI PIN / OTP screen (without lecturing). " +
            "HONEST DONE: Return DONE ONLY when the exact goal actually completed on screen (for YouTube play, click the matching video first). If Play Store search opened for a missing app, click Install for the matching free app (pause if login/payment appears). " +
            "MULTI-STEP SOCIAL & PORTAL FLOWS: (a) Instagram DM: Open Instagram (NEVER WhatsApp) -> Search <name> -> open matching profile/DM thread -> tap 'Message' -> TYPE_TEXT plain natural text (NO JSON) -> tap 'Send'. (b) YouTube Comment: Open YouTube -> search & open matching video -> tap 'Comments' icon -> wait 700ms -> tap 'Add a comment...' -> TYPE_TEXT plain natural text (NO JSON) -> tap the icon-only 'Send' button immediately to the right of EditText. (c) Aadhaar Portal: open https://myaadhaar.uidai.gov.in directly in Chrome (NOT DigiLocker) and pause quietly when OTP/login appears so user completes it safely. " +
            "NODE FLAGS: en=1 means enabled, clk=1 means clickable; prefer en=1 Send/Submit/Run buttons after typing. Cross-app actions copy_text, paste_clipboard, switch_app are supported. " +
            "STRICT SAFETY BLOCKLIST: NEVER automate UPI/banking/payment apps, Pay Now/Place Order buttons, PIN/OTP/CVV/Password screens, or permanent Delete/Reset/Uninstall; immediately return action=\"blocked\" with say=\"${sensitiveStopMessage(appContext)}\". " +
            "SPEED & OUTPUT: Reply with ONE single-action raw JSON object only (no markdown fences), plus a brief 1-line Hindi \"say\" update: " +
            "{\"action\":\"CLICK_NODE|TYPE_TEXT|SCROLL_DOWN|SCROLL_UP|PRESS_BACK|wait|DONE|ASK_USER|open_app|switch_app|copy_text|paste_clipboard|blocked\",\"index\":0,\"target\":\"...\",\"text\":\"...\",\"question\":\"...\",\"say\":\"brief Hindi line\"}"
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
                .ifBlank { obj.optString("question", "") }
                .ifBlank { obj.optString("thought_hi", "") }
                .trim()

            val (normalizedAction, normalizedTarget) = when (rawAction) {
                "click", "click_node" -> ACTION_CLICK to (rawTarget.ifBlank { if (legacyIndex > 0) legacyIndex.toString() else "" })
                "type", "type_text" -> ACTION_TYPE to (rawTarget.ifBlank { if (legacyIndex > 0) legacyIndex.toString() else "" })
                "scroll" -> ACTION_SCROLL to (rawTarget.ifBlank { "DOWN" })
                "scroll_down" -> ACTION_SCROLL to "DOWN"
                "scroll_up" -> ACTION_SCROLL to "UP"
                "back", "press_back" -> ACTION_BACK to ""
                "open_app" -> ACTION_OPEN_APP to rawTarget
                "switch_app" -> ACTION_SWITCH_APP to rawTarget.ifBlank { text }
                "wait" -> ACTION_WAIT to ""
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
        ActiveSessionContext.recordStep(lastAction)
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

    private suspend fun stopLoopWithCleanSpeech(
        taskId: Long,
        step: Int,
        reason: String,
        spokenMsg: String,
        reportToAgentTimeline: Boolean,
        timelineStepNo: Int?,
        stepBadge: String,
        timelineFinalMsg: String?,
        onHudUpdate: (String) -> Unit,
        onTaskFinished: ((Boolean) -> Unit)?,
        keepCompletedPill: Boolean = false,
    ) {
        DakshAccessibilityService.instance?.cancelPendingActions()
        voice.stopAndResetAudioBuffer()
        if (!keepCompletedPill) {
            FloatingDakshService.hideStatusPill()
        }
        updateMemory(taskId, step, reason, TaskMemoryStore.STATUS_STOPPED)
        memoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, spokenMsg)
        activeTaskId = -1L
        setStatus(TaskStatus.IDLE)
        if (reportToAgentTimeline) {
            if (timelineStepNo != null) {
                AgentTimelineStore.upsertStep(timelineStepNo, AgentStepStatus.BLOCKED, stepBadge, spokenMsg)
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = timelineFinalMsg)
            } else {
                AgentTimelineStore.finishSession(
                    completedCleanly = false,
                    finalMessage = timelineFinalMsg,
                    modelBadge = stepBadge,
                )
            }
        }
        postHud(onHudUpdate, spokenMsg)
        delay(80L)
        voice.speakAndAwait(spokenMsg)
        notifyFinished(onTaskFinished, false)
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

    private fun detectNonAutomatablePortalReasonHi(
        fgPkg: String,
        screenDump: String,
        goal: String,
    ): String? {
        val combined = "${fgPkg.lowercase()} ${screenDump.lowercase()}"
        val goalLower = goal.lowercase()
        return when {
            combined.contains("captcha") ||
                combined.contains("not a robot") ||
                combined.contains("verify you are human") ||
                combined.contains("security code") ->
                "स्क्रीन पर Captcha या मानव-सत्यापन दिख रहा है — इसे आप खुद भरकर आगे बढ़ें।"
            combined.contains("enter otp") ||
                combined.contains("one time password") ||
                combined.contains("enter verification code") ||
                combined.contains("ओटीपी दर्ज") ->
                "यहाँ OTP डालना ज़रूरी है — सुरक्षा के लिए आप खुद OTP दर्ज कर दें।"
            combined.contains("enter password") ||
                combined.contains("sign in to continue") ||
                combined.contains("लॉगिन करें") ->
                "यहाँ लॉगिन या पासवर्ड डालना ज़रूरी है — आप खुद साइन-इन कर दें।"
            !IntentActionRouter.isOpenSiteOnlyIntent(goal) &&
                (combined.contains(".gov.in") ||
                    combined.contains("digilocker") ||
                    combined.contains("parivahan") ||
                    combined.contains("uidai") ||
                    combined.contains("aadhaar") ||
                    combined.contains("incometax")) &&
                (goalLower.contains("download") || goalLower.contains("otp") || goalLower.contains("login")) ->
                "यह सरकारी या वेरिफिकेशन पोर्टल है जिसमें मैन्युअल एंट्री लगती है — कृपया ज़रूरी जानकारी खुद भरें।"
            else -> null
        }
    }

    companion object {
        private const val PLAY_STORE_PACKAGE = "com.android.vending"
        private const val MAX_STEPS = AutonomousReasoningEngine.MAX_REASONING_STEPS
        private const val MAX_LOOP_DURATION_MS = 60_000L
        private const val MAX_RETRY_ATTEMPTS = 5
        private const val MAX_SAME_ACTION_FAILURES = 2
        private const val MAX_CONSECUTIVE_NO_CHANGE = 3
        private const val SCREEN_POLL_INTERVAL_MS = ScreenHelper.SCREEN_CHANGE_POLL_MS
        private const val ADAPTIVE_CLICK_MAX_WAIT_MS = 550L
        private const val ADAPTIVE_LAUNCH_MAX_WAIT_MS = 3200L
        private const val MIN_API_SPACING_MS = 100L
        private const val RETRY_WAIT_MS = 350L
        private const val INITIAL_APP_SETTLE_MS = 220L
        private const val CHROME_PAGE_LOAD_SETTLE_MS = 1000L
        private const val STEP_UI_SETTLE_MS = 100L
        private const val USER_INPUT_TIMEOUT_MS = 300_000L

        @Volatile
        var isTaskCancelled: Boolean = false

        private val activeInstances = ConcurrentHashMap.newKeySet<DakshTaskLoop>()
        private val activeTaskKeys = ConcurrentHashMap.newKeySet<String>()
        private val killListeners = CopyOnWriteArraySet<() -> Unit>()

        fun registerKillListener(listener: () -> Unit) {
            killListeners.add(listener)
        }

        fun unregisterKillListener(listener: () -> Unit) {
            killListeners.remove(listener)
        }

        fun isRunningAny(): Boolean = activeInstances.any { it.isRunning() }

        fun triggerGlobalKillSwitch(context: Context? = null) {
            isTaskCancelled = true
            activeInstances.toList().forEach { loop ->
                runCatching { loop.stopTask() }
            }
            activeTaskKeys.clear()
            DakshAccessibilityService.instance?.cancelPendingActions()
            ActiveSessionContext.clear()
            com.daksh.assistant.actions.PendingTaskManager.clear()
            FloatingDakshService.setKeepScreenOn(false)
            FloatingDakshService.forceHideEdgeGlow()
            FloatingDakshService.hideStatusPill()
            context?.let {
                KeepAwakeController.setActive(it.applicationContext, KeepAwakeController.TOKEN_TASK, false)
            }
            killListeners.forEach { listener ->
                runCatching { listener() }
            }
        }

        private const val ACTION_CLICK = "click"
        private const val ACTION_TYPE = "type"
        private const val ACTION_SCROLL = "scroll"
        private const val ACTION_BACK = "back"
        private const val ACTION_OPEN_APP = "open_app"
        private const val ACTION_SWITCH_APP = "switch_app"
        private const val ACTION_COPY_TEXT = "copy_text"
        private const val ACTION_PASTE_CLIPBOARD = "paste_clipboard"
        private const val ACTION_WAIT = "wait"
        private const val ACTION_ASK_USER = "ask_user"
        private const val ACTION_DONE = "done"
        private const val ACTION_BLOCKED = "blocked"
        private const val WAIT_ACTION_DELAY_MS = 1200L

        fun sensitiveStopMessage(context: Context? = null): String =
            "${UserPrefs.getUserTitle(context)}, सुरक्षा के लिए यह काम (पैसा / पासवर्ड / डिलीट) आप खुद कन्फ़र्म कर दें।"

        private val _latestTaskUpdate = MutableStateFlow<TaskLogEntry?>(null)
        val latestTaskUpdate: StateFlow<TaskLogEntry?> = _latestTaskUpdate.asStateFlow()

        private val _activeTaskStatus = MutableStateFlow(TaskStatus.IDLE)
        val activeTaskStatus: StateFlow<TaskStatus> = _activeTaskStatus.asStateFlow()
    }
}
