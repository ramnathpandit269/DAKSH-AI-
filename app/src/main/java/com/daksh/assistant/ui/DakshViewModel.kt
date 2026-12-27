package com.daksh.assistant.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.ConnectionResult
import com.daksh.assistant.data.GeminiApiClient
import com.daksh.assistant.data.GeminiModels
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.notifications.DakshNotificationListener
import com.daksh.assistant.notifications.PersonalNotificationAnnouncer
import com.daksh.assistant.vision.CameraVisionHelper
import com.daksh.assistant.voice.FillerVoiceEngine
import com.example.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ReactorState {
    KEY_REQUIRED,
    READY,
    TESTING,
    CONNECTED,
    ERROR,
}

data class DakshUiState(
    val apiKeyInput: String = "",
    val selectedModel: String = GeminiModels.DEFAULT,
    val isApiKeyVisible: Boolean = false,
    val isEncryptedStorage: Boolean = true,
    val isTesting: Boolean = false,
    val hasSavedKey: Boolean = false,
    val connectionResult: ConnectionResult? = null,
    val statusMessage: String? = null,
    val reactorState: ReactorState = ReactorState.KEY_REQUIRED,
    val brainInput: String = "",
    val brainStatus: String? = null,
    val isAskingBrain: Boolean = false,
    val brainAction: DakshAction? = null,
    val isFillerVoiceEnabled: Boolean = true,
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val isWakeBurst: Boolean = false,
    val cinematicOrbDance: Boolean = true,
    val voiceError: String? = null,
    val ttsError: String? = null,
    val isLiveMode: Boolean = false,
    val orbAmplitude: Float = 0f,
    val selectedVoiceName: String? = null,
)

class DakshViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsManager = SecurePrefsManager(application)
    private val apiClient = GeminiApiClient()
    private val brainClient = GeminiBrainClient(prefsManager)
    private val voiceEngine = FillerVoiceEngine(application)
    private val taskMemoryStore = TaskMemoryStore(application)
    private val taskLoop = DakshTaskLoop(application, brainClient, voiceEngine, taskMemoryStore)

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<DakshUiState> = _uiState.asStateFlow()

    val activePersona: StateFlow<PersonaConfig> = PersonaRegistry.activePersonaFlow
    val personaVoices: StateFlow<Map<String, PersonaVoiceGender>> = PersonaRegistry.voiceMapFlow

    private val _externalAppLaunchEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val externalAppLaunchEvents: SharedFlow<Unit> = _externalAppLaunchEvents.asSharedFlow()

    private var liveLoopRestartJob: Job? = null
    private var wakeBurstJob: Job? = null
    private var consecutiveLiveErrors = 0
    private var keepTtsOnStopUntilMs = 0L

    @Volatile
    private var isAppInForeground = false

    private val notificationAnnouncer = PersonalNotificationAnnouncer(
        context = application,
        scope = viewModelScope,
        voiceEngine = voiceEngine,
        brainClient = brainClient,
        taskMemoryStore = taskMemoryStore,
        isHostBusy = {
            _uiState.value.isAskingBrain ||
                _uiState.value.isListening ||
                _uiState.value.isLiveMode ||
                taskLoop.isRunning()
        },
        onGlowChanged = { active, amp ->
            _uiState.update { it.copy(orbAmplitude = if (active) amp else 0f) }
        },
        onStatusReplyText = { text ->
            _uiState.update {
                it.copy(
                    brainAction = DakshAction(
                        replyHi = text,
                        action = GeminiBrainClient.ACTION_REPLY_ONLY,
                        target = "",
                        needsConfirm = false,
                    ),
                )
            }
        },
    )

    private val personalMessageListener = DakshNotificationListener.PersonalMessageListener { record ->
        if (!FloatingDakshService.isRunning.value && isAppInForeground) {
            notificationAnnouncer.onNewPersonalMessage(record)
        }
    }

    init {
        DakshNotificationListener.addListener(personalMessageListener)
        viewModelScope.launch {
            voiceEngine.isFillerVoiceEnabled.collect { enabled ->
                _uiState.update { it.copy(isFillerVoiceEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            voiceEngine.selectedVoiceName.collect { name ->
                _uiState.update { it.copy(selectedVoiceName = name) }
            }
        }
        viewModelScope.launch {
            FillerVoiceEngine.lastTtsError.collect { err ->
                _uiState.update { it.copy(ttsError = err) }
            }
        }
        viewModelScope.launch {
            PersonaRegistry.cinematicOrbDanceFlow.collect { enabled ->
                _uiState.update {
                    it.copy(
                        cinematicOrbDance = enabled,
                        isWakeBurst = if (enabled) it.isWakeBurst else false,
                    )
                }
            }
        }
        viewModelScope.launch {
            voiceEngine.isSpeaking.collect { speaking ->
                if (speaking) {
                    wakeBurstJob?.cancel()
                    wakeBurstJob = null
                }
                _uiState.update {
                    it.copy(
                        isSpeaking = speaking,
                        isWakeBurst = if (speaking) false else it.isWakeBurst,
                    )
                }
            }
        }
        viewModelScope.launch {
            voiceEngine.amplitude.collect { amp ->
                _uiState.update { state ->
                    if (state.isLiveMode || state.isListening || state.isSpeaking) {
                        FloatingDakshService.updateExternalGlowAmplitude(amp)
                    }
                    state.copy(orbAmplitude = amp)
                }
            }
        }
        viewModelScope.launch {
            voiceEngine.isListening.collect { listening ->
                _uiState.update { state ->
                    state.copy(
                        isListening = listening,
                        brainStatus = when {
                            listening -> getApplication<Application>()
                                .getString(R.string.voice_status_listening)
                            state.isAskingBrain -> state.brainStatus
                            else -> null
                        },
                    )
                }
            }
        }
        viewModelScope.launch {
            DakshTaskLoop.activeTaskStatus.collect { status ->
                when (status) {
                    DakshTaskLoop.TaskStatus.THINKING,
                    DakshTaskLoop.TaskStatus.ACTING,
                    DakshTaskLoop.TaskStatus.NEED_USER_INPUT,
                    -> _uiState.update { it.copy(brainStatus = GeminiBrainClient.STATUS_THINKING) }

                    DakshTaskLoop.TaskStatus.IDLE,
                    DakshTaskLoop.TaskStatus.COMPLETED,
                    DakshTaskLoop.TaskStatus.BLOCKED_SENSITIVE,
                    -> _uiState.update { state ->
                        if (!state.isAskingBrain && !state.isListening) {
                            state.copy(brainStatus = null)
                        } else {
                            state
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            var skippedInitial = false
            CameraVisionHelper.latestResult.collect { visionAction ->
                if (!skippedInitial) {
                    skippedInitial = true
                    return@collect
                }
                if (visionAction != null) {
                    _uiState.update { it.copy(brainAction = visionAction) }
                    if (_uiState.value.isLiveMode) {
                        scheduleNextLiveListen(delayMs = 2600L)
                    }
                }
            }
        }
    }

    private fun loadInitialState(): DakshUiState {
        val savedKey = prefsManager.getApiKey()
        val savedModel = prefsManager.getSelectedModel()
        val hasKey = savedKey.isNotBlank()
        return DakshUiState(
            apiKeyInput = savedKey,
            selectedModel = savedModel,
            isEncryptedStorage = prefsManager.isEncrypted,
            hasSavedKey = hasKey,
            reactorState = if (hasKey) ReactorState.READY else ReactorState.KEY_REQUIRED,
            isFillerVoiceEnabled = voiceEngine.isFillerEnabled(),
            cinematicOrbDance = PersonaRegistry.isCinematicOrbDanceEnabled(getApplication()),
        )
    }

    fun onApiKeyChanged(newValue: String) {
        _uiState.update { state ->
            val trimmedNotEmpty = newValue.isNotBlank()
            val nextReactor = when {
                state.isTesting -> ReactorState.TESTING
                !trimmedNotEmpty -> ReactorState.KEY_REQUIRED
                state.connectionResult is ConnectionResult.Success -> ReactorState.READY
                state.connectionResult is ConnectionResult.Failure -> ReactorState.READY
                else -> ReactorState.READY
            }
            state.copy(
                apiKeyInput = newValue,
                reactorState = nextReactor,
                statusMessage = null,
            )
        }
    }

    fun onToggleApiKeyVisibility() {
        _uiState.update { it.copy(isApiKeyVisible = !it.isApiKeyVisible) }
    }

    fun onModelSelected(model: String) {
        if (model !in GeminiModels.supported) return
        _uiState.update { state ->
            state.copy(
                selectedModel = model,
                statusMessage = null,
            )
        }
    }

    fun onSaveClicked() {
        val current = _uiState.value
        val trimmedKey = current.apiKeyInput.trim()
        prefsManager.saveSettings(apiKey = trimmedKey, model = current.selectedModel)

        val app = getApplication<Application>()
        val message = when {
            trimmedKey.isEmpty() -> app.getString(R.string.key_cleared_message)
            prefsManager.isEncrypted -> app.getString(R.string.settings_saved_encrypted)
            else -> app.getString(R.string.settings_saved_fallback)
        }

        _uiState.update { state ->
            state.copy(
                apiKeyInput = trimmedKey,
                hasSavedKey = trimmedKey.isNotEmpty(),
                statusMessage = message,
                reactorState = when {
                    trimmedKey.isEmpty() -> ReactorState.KEY_REQUIRED
                    state.connectionResult is ConnectionResult.Success -> ReactorState.CONNECTED
                    else -> ReactorState.READY
                },
            )
        }
    }

    fun onClearKeyClicked() {
        prefsManager.clearApiKey()
        val app = getApplication<Application>()
        _uiState.update { state ->
            state.copy(
                apiKeyInput = "",
                hasSavedKey = false,
                isApiKeyVisible = false,
                connectionResult = null,
                statusMessage = app.getString(R.string.key_cleared_message),
                reactorState = ReactorState.KEY_REQUIRED,
            )
        }
    }

    fun onTestConnectionClicked() {
        val current = _uiState.value
        if (current.isTesting) return

        val trimmedKey = current.apiKeyInput.trim()
        if (trimmedKey.isEmpty()) {
            val app = getApplication<Application>()
            _uiState.update { state ->
                state.copy(
                    connectionResult = ConnectionResult.Failure(
                        message = app.getString(R.string.error_empty_key),
                        httpCode = null,
                        model = state.selectedModel,
                        latencyMs = 0L,
                    ),
                    reactorState = ReactorState.ERROR,
                    statusMessage = null,
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isTesting = true,
                statusMessage = null,
                reactorState = ReactorState.TESTING,
            )
        }

        viewModelScope.launch {
            val result = apiClient.testConnection(
                apiKey = trimmedKey,
                model = current.selectedModel,
            )
            _uiState.update { state ->
                state.copy(
                    isTesting = false,
                    connectionResult = result,
                    reactorState = when (result) {
                        is ConnectionResult.Success -> ReactorState.CONNECTED
                        is ConnectionResult.Failure -> ReactorState.ERROR
                    },
                )
            }
        }
    }

    fun onDismissStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun onBrainInputChanged(newValue: String) {
        _uiState.update { it.copy(brainInput = newValue, voiceError = null) }
    }

    fun onToggleFillerVoice(enabled: Boolean) {
        voiceEngine.setFillerVoiceEnabled(enabled)
    }

    fun onToggleLiveMode() {
        if (_uiState.value.isLiveMode) {
            stopLiveMode()
        } else {
            startLiveMode()
        }
    }

    fun startLiveMode() {
        liveLoopRestartJob?.cancel()
        liveLoopRestartJob = null
        consecutiveLiveErrors = 0
        _uiState.update {
            it.copy(
                isLiveMode = true,
                voiceError = null,
                orbAmplitude = 0.2f,
            )
        }
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.2f)
        startLiveListeningTurn()
    }

    fun setAppForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
    }

    fun stopLiveMode() {
        liveLoopRestartJob?.cancel()
        liveLoopRestartJob = null
        wakeBurstJob?.cancel()
        wakeBurstJob = null
        consecutiveLiveErrors = 0
        notificationAnnouncer.cancel()
        if (taskLoop.isRunning()) {
            taskLoop.stopTask()
        }
        voiceEngine.stopAll()
        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
        _uiState.update {
            it.copy(
                isLiveMode = false,
                isAskingBrain = false,
                isListening = false,
                isWakeBurst = false,
                brainStatus = null,
                orbAmplitude = 0f,
            )
        }
    }

    private fun startLiveListeningTurn() {
        if (!_uiState.value.isLiveMode) return
        _uiState.update { it.copy(brainInput = "") }
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.18f)
        voiceEngine.startListening(
            onTranscript = { transcript ->
                consecutiveLiveErrors = 0
                _uiState.update { it.copy(brainInput = transcript, voiceError = null) }
                askBrain(userText = transcript, speakResponses = true, fromLiveLoop = true)
            },
            onError = { errorMsg ->
                if (!_uiState.value.isLiveMode) return@startListening
                consecutiveLiveErrors += 1
                val isFatalError = errorMsg.contains("अनुमति") ||
                    errorMsg.contains("संपर्क टूट") ||
                    errorMsg.contains("उपलब्ध नहीं")
                if (isFatalError || consecutiveLiveErrors >= MAX_LIVE_RETRIES) {
                    stopLiveMode()
                    _uiState.update { it.copy(voiceError = errorMsg) }
                } else {
                    _uiState.update { it.copy(voiceError = null) }
                    scheduleNextLiveListen(delayMs = 750L)
                }
            },
            onAmplitude = { amp ->
                FloatingDakshService.updateExternalGlowAmplitude(amp)
                _uiState.update { it.copy(orbAmplitude = amp) }
            },
            onPartialResult = { partial ->
                _uiState.update { it.copy(brainInput = partial) }
            },
        )
    }

    private fun scheduleNextLiveListen(delayMs: Long) {
        liveLoopRestartJob?.cancel()
        if (!_uiState.value.isLiveMode) return
        liveLoopRestartJob = viewModelScope.launch {
            delay(delayMs)
            if (_uiState.value.isLiveMode && !_uiState.value.isAskingBrain && !taskLoop.isRunning()) {
                startLiveListeningTurn()
            }
        }
    }

    fun onSpeakButtonClicked() {
        if (_uiState.value.isLiveMode) {
            stopLiveMode()
            return
        }
        if (_uiState.value.isListening) {
            voiceEngine.stopAll()
            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            return
        }
        if (_uiState.value.isAskingBrain) {
            voiceEngine.stopAll()
        }
        _uiState.update { it.copy(brainInput = "", voiceError = null) }
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.16f)
        voiceEngine.startListening(
            onTranscript = { transcript ->
                _uiState.update { it.copy(brainInput = transcript, voiceError = null) }
                askBrain(userText = transcript, speakResponses = true, fromLiveLoop = false)
            },
            onError = { errorMsg ->
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                _uiState.update { it.copy(voiceError = errorMsg) }
            },
            onAmplitude = { amp ->
                FloatingDakshService.updateExternalGlowAmplitude(amp)
                _uiState.update { it.copy(orbAmplitude = amp) }
            },
            onPartialResult = { partial ->
                _uiState.update { it.copy(brainInput = partial) }
            },
        )
    }

    fun onMicPermissionDenied() {
        val message = getApplication<Application>().getString(R.string.mic_permission_denied)
        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
        _uiState.update { it.copy(voiceError = message, isLiveMode = false) }
    }

    fun onStopVoice() {
        if (_uiState.value.isLiveMode || notificationAnnouncer.isActive || taskLoop.isRunning()) return
        val preserveTts = voiceEngine.isSpeaking.value || System.currentTimeMillis() < keepTtsOnStopUntilMs
        if (preserveTts) {
            voiceEngine.stopListening()
        } else {
            voiceEngine.stopAll()
            if (!FloatingDakshService.isTaskModeActive.value) {
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            }
        }
    }

    fun onClearTtsError() {
        FillerVoiceEngine.clearTtsError()
    }

    fun onSelectPersona(personaId: String) {
        PersonaRegistry.setActivePersona(getApplication(), personaId)
    }

    fun onSetPersonaVoice(personaId: String, gender: PersonaVoiceGender) {
        PersonaRegistry.setVoiceForPersona(getApplication(), personaId, gender)
    }

    fun onToggleCinematicOrbDance(enabled: Boolean) {
        PersonaRegistry.setCinematicOrbDanceEnabled(getApplication(), enabled)
    }

    private fun triggerWakeBurst(durationMs: Long = WAKE_BURST_DURATION_MS) {
        wakeBurstJob?.cancel()
        wakeBurstJob = null
        if (!_uiState.value.cinematicOrbDance) {
            _uiState.update { it.copy(isWakeBurst = false) }
            return
        }
        _uiState.update { it.copy(isWakeBurst = true) }
        wakeBurstJob = viewModelScope.launch {
            delay(durationMs)
            _uiState.update { it.copy(isWakeBurst = false) }
        }
    }

    fun onAskDakshClicked() {
        askBrain(
            userText = _uiState.value.brainInput.trim(),
            speakResponses = true,
            fromLiveLoop = false,
        )
    }

    private fun askBrain(
        userText: String,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
    ) {
        val current = _uiState.value
        if (current.isAskingBrain) return

        val prompt = userText.trim()
        if (prompt.isNotEmpty()) {
            taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, prompt)
        }

        // PENDING FOLLOW-UP FIRST: handle spoken phone numbers or clarified contact names
        // after "सही नाम या नंबर बता दीजिए" — NEVER route to App Launcher / Play Store!
        val pendingFollowUpResult = IntentActionRouter.tryHandlePendingFollowUp(
            context = getApplication(),
            rawTranscript = prompt,
            onAsyncReply = { asyncReply ->
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                _uiState.update {
                    it.copy(
                        isAskingBrain = false,
                        brainStatus = null,
                        brainAction = DakshAction(
                            replyHi = asyncReply,
                            action = LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
                            target = "",
                            needsConfirm = false,
                        ),
                        voiceError = null,
                    )
                }
                if (speakResponses) {
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(asyncReply) {
                        finishViewModelFollowUp(
                            fromLiveLoop = fromLiveLoop,
                            handOffToFloatingBubble = FloatingDakshService.isRunning.value,
                        )
                    }
                }
            },
        )
        if (pendingFollowUpResult != null) {
            val handOff = FloatingDakshService.isRunning.value && pendingFollowUpResult.awaitingAsyncReply
            if (handOff) {
                liveLoopRestartJob?.cancel()
                liveLoopRestartJob = null
                FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                _uiState.update { it.copy(isLiveMode = false) }
                _externalAppLaunchEvents.tryEmit(Unit)
            }
            _uiState.update {
                it.copy(
                    isAskingBrain = false,
                    brainStatus = if (pendingFollowUpResult.awaitingAsyncReply) GeminiBrainClient.STATUS_THINKING else null,
                    brainAction = DakshAction(
                        replyHi = pendingFollowUpResult.reply,
                        action = LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
                        target = "",
                        needsConfirm = false,
                    ),
                    voiceError = null,
                )
            }
            if (pendingFollowUpResult.awaitingAsyncReply) {
                return
            }
            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, pendingFollowUpResult.reply)
            if (speakResponses) {
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(pendingFollowUpResult.reply) {
                    finishViewModelFollowUp(
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = false,
                    )
                }
            }
            return
        }

        // 0-API FIRST: execute instant device/system/greeting commands BEFORE checking Gemini API key
        val localCmd = LocalCommandParser.parse(prompt)
        if (localCmd != null) {
            if (localCmd.action.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                liveLoopRestartJob?.cancel()
                liveLoopRestartJob = null
                consecutiveLiveErrors = 0
                if (taskLoop.isRunning()) {
                    taskLoop.stopTask()
                }
                _uiState.update {
                    it.copy(
                        isLiveMode = false,
                        isAskingBrain = false,
                        brainStatus = null,
                        brainAction = localCmd.action,
                        voiceError = null,
                    )
                }
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, localCmd.action.replyHi)
                if (speakResponses) {
                    voiceEngine.speakFinal(localCmd.action.replyHi) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                } else {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            if (localCmd.action.action == GeminiBrainClient.ACTION_APP_TASK &&
                !localCmd.action.needsConfirm
            ) {
                launchTaskLoopFromViewModel(
                    goal = prompt.ifBlank { localCmd.action.target },
                    initialTargetApp = localCmd.action.target,
                    actionPreview = localCmd.action,
                    fromLiveLoop = fromLiveLoop,
                )
                return
            }

            val isExternalLaunch = localCmd.shouldMinimize &&
                IntentActionRouter.isExternalLaunchAction(localCmd.action.action)
            val handOffToFloatingBubble = isExternalLaunch &&
                IntentActionRouter.isFollowUpEligibleAction(localCmd.action.action) &&
                FloatingDakshService.isRunning.value

            val execResult = IntentActionRouter.executeWithCallback(
                context = getApplication(),
                action = localCmd.action,
                userPrompt = prompt,
                onAsyncReply = { asyncReply ->
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                    _uiState.update {
                        it.copy(
                            isAskingBrain = false,
                            brainStatus = null,
                            brainAction = localCmd.action.copy(replyHi = asyncReply),
                            voiceError = null,
                        )
                    }
                    if (speakResponses) {
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(asyncReply) {
                            finishViewModelFollowUp(
                                fromLiveLoop = fromLiveLoop,
                                handOffToFloatingBubble = handOffToFloatingBubble,
                            )
                        }
                    } else {
                        finishViewModelFollowUp(
                            fromLiveLoop = fromLiveLoop,
                            handOffToFloatingBubble = handOffToFloatingBubble,
                        )
                    }
                },
                onFallbackToTaskLoop = { fallbackGoal ->
                    launchTaskLoopFromViewModel(
                        goal = fallbackGoal,
                        initialTargetApp = "",
                        actionPreview = localCmd.action,
                        fromLiveLoop = fromLiveLoop,
                    )
                },
            )
            if (isExternalLaunch) {
                if (handOffToFloatingBubble) {
                    liveLoopRestartJob?.cancel()
                    liveLoopRestartJob = null
                    FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                    _uiState.update { it.copy(isLiveMode = false) }
                }
                _externalAppLaunchEvents.tryEmit(Unit)
            }
            _uiState.update {
                it.copy(
                    isAskingBrain = false,
                    brainStatus = if (execResult.awaitingAsyncReply) GeminiBrainClient.STATUS_THINKING else null,
                    brainAction = localCmd.action.copy(replyHi = execResult.reply),
                    voiceError = null,
                )
            }
            if (execResult.awaitingAsyncReply) {
                return
            }
            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
            if (speakResponses) {
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(execResult.reply) {
                    finishViewModelFollowUp(
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = handOffToFloatingBubble,
                    )
                }
            } else {
                finishViewModelFollowUp(
                    fromLiveLoop = fromLiveLoop,
                    handOffToFloatingBubble = handOffToFloatingBubble,
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isAskingBrain = true,
                brainStatus = if (prompt.isNotEmpty()) GeminiBrainClient.STATUS_THINKING else null,
                brainAction = null,
                voiceError = null,
            )
        }
        if (prompt.isNotEmpty()) {
            triggerWakeBurst()
        }

        var streamedSentenceCount = 0
        if (speakResponses && prompt.isNotEmpty()) {
            voiceEngine.beginStreamingSpeech()
        }

        val screenHint = captureExternalScreenHint()
        viewModelScope.launch {
            brainClient.askDaksh(
                userText = prompt,
                screenContextHint = screenHint,
                onStatus = { status ->
                    _uiState.update { it.copy(brainStatus = status) }
                },
                onStreamReply = { partialReply ->
                    _uiState.update {
                        it.copy(
                            brainStatus = null,
                            brainAction = DakshAction(
                                replyHi = partialReply,
                                action = GeminiBrainClient.ACTION_REPLY_ONLY,
                                target = "",
                                needsConfirm = false,
                            ),
                        )
                    }
                },
                onSentenceChunk = { sentence, _ ->
                    if (speakResponses) {
                        streamedSentenceCount += 1
                        wakeBurstJob?.cancel()
                        wakeBurstJob = null
                        _uiState.update { it.copy(isWakeBurst = false) }
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 45000L
                        voiceEngine.speakStreamSentence(sentence)
                    }
                },
                onResult = { action ->
                    val shouldMinimizeForExternalApp = !action.needsConfirm && action.action in EXTERNAL_LAUNCH_ACTIONS

                    if (action.action == GeminiBrainClient.ACTION_APP_TASK && !action.needsConfirm) {
                        val taskGoal = prompt.ifBlank { action.target }
                        launchTaskLoopFromViewModel(
                            goal = taskGoal,
                            initialTargetApp = action.target,
                            actionPreview = action,
                            fromLiveLoop = fromLiveLoop,
                        )
                        return@askDaksh
                    }

                    val handOffToFloatingBubble = shouldMinimizeForExternalApp &&
                        IntentActionRouter.isFollowUpEligibleAction(action.action) &&
                        FloatingDakshService.isRunning.value

                    if (!action.needsConfirm) {
                        val execResult = IntentActionRouter.executeWithCallback(
                            context = getApplication(),
                            action = action,
                            userPrompt = prompt,
                            onAsyncReply = { asyncReply ->
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                _uiState.update {
                                    it.copy(
                                        isAskingBrain = false,
                                        brainStatus = null,
                                        brainAction = action.copy(replyHi = asyncReply),
                                    )
                                }
                                if (speakResponses) {
                                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                                    voiceEngine.speakFinal(asyncReply) {
                                        finishViewModelFollowUp(
                                            fromLiveLoop = fromLiveLoop,
                                            handOffToFloatingBubble = handOffToFloatingBubble,
                                        )
                                    }
                                } else {
                                    finishViewModelFollowUp(
                                        fromLiveLoop = fromLiveLoop,
                                        handOffToFloatingBubble = handOffToFloatingBubble,
                                    )
                                }
                            },
                            onFallbackToTaskLoop = { fallbackGoal ->
                                launchTaskLoopFromViewModel(
                                    goal = fallbackGoal,
                                    initialTargetApp = "",
                                    actionPreview = action,
                                    fromLiveLoop = fromLiveLoop,
                                )
                            },
                        )
                        if (execResult.awaitingAsyncReply) {
                            if (speakResponses) {
                                voiceEngine.stopAll()
                            }
                            if (shouldMinimizeForExternalApp) {
                                if (handOffToFloatingBubble) {
                                    liveLoopRestartJob?.cancel()
                                    liveLoopRestartJob = null
                                    FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                                    _uiState.update { it.copy(isLiveMode = false) }
                                }
                                _externalAppLaunchEvents.tryEmit(Unit)
                            }
                            _uiState.update {
                                it.copy(
                                    isAskingBrain = false,
                                    brainStatus = GeminiBrainClient.STATUS_THINKING,
                                    brainAction = action.copy(replyHi = execResult.reply),
                                )
                            }
                            return@askDaksh
                        }

                        val finalReply = execResult.reply
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                        if (shouldMinimizeForExternalApp) {
                            if (handOffToFloatingBubble) {
                                liveLoopRestartJob?.cancel()
                                liveLoopRestartJob = null
                                FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                                _uiState.update { it.copy(isLiveMode = false) }
                            }
                            _externalAppLaunchEvents.tryEmit(Unit)
                        }
                        _uiState.update {
                            it.copy(
                                isAskingBrain = false,
                                brainStatus = null,
                                brainAction = action.copy(replyHi = finalReply),
                            )
                        }
                        if (speakResponses && action.action != GeminiBrainClient.ACTION_CAMERA_VISION) {
                            if (streamedSentenceCount > 0 && finalReply == action.replyHi) {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 45000L
                                voiceEngine.finishStreamingSpeech {
                                    finishViewModelFollowUp(
                                        fromLiveLoop = fromLiveLoop,
                                        handOffToFloatingBubble = handOffToFloatingBubble,
                                    )
                                }
                            } else {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                                voiceEngine.speakFinal(finalReply) {
                                    finishViewModelFollowUp(
                                        fromLiveLoop = fromLiveLoop,
                                        handOffToFloatingBubble = handOffToFloatingBubble,
                                    )
                                }
                            }
                        } else if (action.action != GeminiBrainClient.ACTION_CAMERA_VISION) {
                            finishViewModelFollowUp(
                                fromLiveLoop = fromLiveLoop,
                                handOffToFloatingBubble = handOffToFloatingBubble,
                            )
                        }
                    } else {
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, action.replyHi)
                        _uiState.update {
                            it.copy(
                                isAskingBrain = false,
                                brainStatus = null,
                                brainAction = action,
                            )
                        }
                        if (speakResponses) {
                            if (streamedSentenceCount > 0) {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 45000L
                                voiceEngine.finishStreamingSpeech {
                                    finishViewModelFollowUp(
                                        fromLiveLoop = fromLiveLoop,
                                        handOffToFloatingBubble = handOffToFloatingBubble,
                                    )
                                }
                            } else {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                                voiceEngine.speakFinal(action.replyHi) {
                                    finishViewModelFollowUp(
                                        fromLiveLoop = fromLiveLoop,
                                        handOffToFloatingBubble = handOffToFloatingBubble,
                                    )
                                }
                            }
                        } else {
                            finishViewModelFollowUp(
                                fromLiveLoop = fromLiveLoop,
                                handOffToFloatingBubble = handOffToFloatingBubble,
                            )
                        }
                    }
                },
            )
        }
    }

    private fun finishViewModelFollowUp(
        fromLiveLoop: Boolean,
        handOffToFloatingBubble: Boolean,
    ) {
        if (handOffToFloatingBubble && FloatingDakshService.isRunning.value) {
            FloatingDakshService.startFollowUpTurn()
        } else if (fromLiveLoop && _uiState.value.isLiveMode) {
            scheduleNextLiveListen(delayMs = 550L)
        } else if (!_uiState.value.isLiveMode) {
            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
        }
    }

    private fun launchTaskLoopFromViewModel(
        goal: String,
        initialTargetApp: String,
        actionPreview: DakshAction,
        fromLiveLoop: Boolean,
    ) {
        val handOffToFloatingBubble = FloatingDakshService.isRunning.value
        if (handOffToFloatingBubble) {
            liveLoopRestartJob?.cancel()
            liveLoopRestartJob = null
            _uiState.update {
                it.copy(
                    isLiveMode = false,
                    isAskingBrain = false,
                    brainStatus = GeminiBrainClient.STATUS_THINKING,
                    brainAction = actionPreview,
                )
            }
            FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.25f)
            if (initialTargetApp.isNotBlank()) {
                _externalAppLaunchEvents.tryEmit(Unit)
            }
            FloatingDakshService.startTaskLoop(
                goal = goal,
                initialTargetApp = initialTargetApp,
            )
            return
        }

        _uiState.update {
            it.copy(
                isAskingBrain = false,
                brainStatus = GeminiBrainClient.STATUS_THINKING,
                brainAction = actionPreview,
            )
        }
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.25f)
        if (initialTargetApp.isNotBlank()) {
            _externalAppLaunchEvents.tryEmit(Unit)
        }
        taskLoop.start(
            goal = goal,
            initialTargetApp = initialTargetApp,
            onHudUpdate = { hudMsg ->
                val stillRunning = taskLoop.isRunning()
                _uiState.update { state ->
                    state.copy(
                        brainStatus = if (stillRunning) GeminiBrainClient.STATUS_THINKING else null,
                        brainAction = actionPreview.copy(replyHi = hudMsg),
                    )
                }
            },
            onNeedUserInput = { question ->
                handleViewModelTaskNeedUserInput(
                    question = question,
                    actionPreview = actionPreview,
                )
            },
            onTaskFinished = { completedCleanly ->
                _uiState.update { it.copy(brainStatus = null) }
                if (fromLiveLoop && _uiState.value.isLiveMode && completedCleanly) {
                    scheduleNextLiveListen(delayMs = 900L)
                } else if (!_uiState.value.isLiveMode) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
            },
        )
    }

    private fun handleViewModelTaskNeedUserInput(
        question: String,
        actionPreview: DakshAction,
    ) {
        if (!taskLoop.isRunning()) return
        _uiState.update {
            it.copy(
                brainStatus = GeminiBrainClient.STATUS_THINKING,
                brainAction = actionPreview.copy(replyHi = question),
                voiceError = null,
            )
        }
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.22f)
        voiceEngine.startListening(
            onTranscript = { transcript ->
                voiceEngine.stopListening()
                if (transcript.isNotBlank()) {
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, transcript)
                }
                val localCmd = LocalCommandParser.parse(transcript)
                if (localCmd?.action?.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
                    taskLoop.stopTask()
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, localCmd.action.replyHi)
                    _uiState.update {
                        it.copy(
                            isLiveMode = false,
                            isAskingBrain = false,
                            brainStatus = null,
                            brainAction = localCmd.action,
                        )
                    }
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(localCmd.action.replyHi) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                    return@startListening
                }
                if (transcript.isNotBlank()) {
                    _uiState.update { it.copy(brainInput = transcript, voiceError = null) }
                    taskLoop.submitUserInput(transcript)
                } else {
                    taskLoop.cancelUserInput()
                }
            },
            onError = { errorMsg ->
                voiceEngine.stopListening()
                _uiState.update { it.copy(voiceError = errorMsg) }
                taskLoop.cancelUserInput()
            },
            onAmplitude = { amp ->
                FloatingDakshService.updateExternalGlowAmplitude(amp)
                _uiState.update { it.copy(orbAmplitude = amp) }
            },
            onPartialResult = { partial ->
                _uiState.update { it.copy(brainInput = partial) }
            },
        )
    }

    private fun captureExternalScreenHint(): String {
        val service = DakshAccessibilityService.instance ?: return ""
        val appPkg = getApplication<Application>().packageName.lowercase()
        val fgPkg = service.getForegroundPackage().lowercase()
        if (fgPkg.isBlank() ||
            fgPkg == appPkg ||
            fgPkg.contains("daksh") ||
            fgPkg.contains("com.example")
        ) {
            return ""
        }
        return service.dumpScreenElements().take(900)
    }

    override fun onCleared() {
        super.onCleared()
        DakshNotificationListener.removeListener(personalMessageListener)
        notificationAnnouncer.cancel()
        liveLoopRestartJob?.cancel()
        taskLoop.stopTask()
        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
        voiceEngine.release()
        taskMemoryStore.close()
    }

    companion object {
        private const val MAX_LIVE_RETRIES = 3
        private const val WAKE_BURST_DURATION_MS = 1000L

        private val EXTERNAL_LAUNCH_ACTIONS = setOf(
            GeminiBrainClient.ACTION_CALL,
            GeminiBrainClient.ACTION_MAPS,
            GeminiBrainClient.ACTION_CHROME,
            GeminiBrainClient.ACTION_APP_TASK,
            GeminiBrainClient.ACTION_CAMERA_VISION,
        )
    }
}
