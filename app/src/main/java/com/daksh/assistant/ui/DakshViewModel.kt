package com.daksh.assistant.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.daksh.assistant.actions.IntentActionRouter
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.actions.PendingTaskManager
import com.daksh.assistant.agent.ActiveSessionContext
import com.daksh.assistant.agent.AgentRunStatus
import com.daksh.assistant.agent.AgentStepStatus
import com.daksh.assistant.agent.AgentTimelineStore
import com.daksh.assistant.agent.AgentTimelineUiState
import com.daksh.assistant.agent.CapabilityInventory
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.agent.ThinkingStatusStore
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.brain.NetworkUtils
import com.daksh.assistant.brain.SmartModelRouter
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.ConnectionLogStore
import com.daksh.assistant.data.ConnectionResult
import com.daksh.assistant.data.DakshTool
import com.daksh.assistant.data.GeminiApiClient
import com.daksh.assistant.data.GeminiModels
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.ToolPreferences
import com.daksh.assistant.data.ToolsConfig
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.data.db.ChatMessage
import com.daksh.assistant.data.db.ChatRepository
import com.daksh.assistant.data.db.ChatSession
import com.daksh.assistant.data.db.DakshDatabase
import com.daksh.assistant.device.DeviceStatsReader
import com.daksh.assistant.media.PhotoPromptFlow
import com.daksh.assistant.media.ReferencePhotoManager
import com.daksh.assistant.memory.AutoMemoryManager
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.memory.WorkflowMemoryStore
import com.daksh.assistant.notifications.NotificationRadarService
import com.daksh.assistant.notifications.NotificationRadarStore
import com.daksh.assistant.notifications.PersonalNotificationAnnouncer
import com.daksh.assistant.notifications.WhatsAppChatCoordinator
import com.daksh.assistant.scheduler.ScheduledAction
import com.daksh.assistant.scheduler.ScheduledActionManager
import com.daksh.assistant.scheduler.ScheduledActionStore
import com.daksh.assistant.skills.SkillRegistry
import com.daksh.assistant.system.KeepAwakeController
import com.daksh.assistant.vision.CameraVisionHelper
import com.daksh.assistant.voice.FillerVoiceEngine
import com.daksh.assistant.voice.GeminiLivePhase
import com.daksh.assistant.voice.GeminiLiveSessionManager
import com.example.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.withContext

enum class ReactorState {
    KEY_REQUIRED,
    READY,
    TESTING,
    CONNECTED,
    ERROR,
}

data class ChatAttachment(
    val displayName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val isImage: Boolean,
)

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
    val userTitleInput: String = UserPrefs.DEFAULT_USER_TITLE,
    val savedUserTitle: String = UserPrefs.DEFAULT_USER_TITLE,
    val whatsappConfirmBeforeSend: Boolean = UserPrefs.DEFAULT_WHATSAPP_CONFIRM,
    val voiceBoostEnabled: Boolean = UserPrefs.DEFAULT_VOICE_BOOST,
    val highAccuracyAudioMode: Boolean = UserPrefs.DEFAULT_HIGH_ACCURACY_AUDIO,
    val livePersonaUiModeEnabled: Boolean = UserPrefs.DEFAULT_LIVE_PERSONA_UI_MODE,
    val liveSessionLoggingEnabled: Boolean = UserPrefs.DEFAULT_LIVE_SESSION_LOGGING,
    val useGeminiLiveAudio: Boolean = UserPrefs.DEFAULT_USE_GEMINI_LIVE_AUDIO,
    val isGeminiLiveConnected: Boolean = false,
    val chatInput: String = "",
    val pendingChatAttachment: ChatAttachment? = null,
    val isChatListening: Boolean = false,
    val toolsConfig: ToolsConfig = ToolsConfig(),
    val usageAccessNeeded: Boolean = false,
    val notificationAccessNeeded: Boolean = false,
    val exactAlarmNeeded: Boolean = false,
)

class DakshViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsManager = SecurePrefsManager(application)
    private val apiClient = GeminiApiClient()
    private val brainClient = GeminiBrainClient(prefsManager)
    private val voiceEngine = FillerVoiceEngine(application)
    private val taskMemoryStore = TaskMemoryStore(application)
    private val taskLoop = DakshTaskLoop(application, brainClient, voiceEngine, taskMemoryStore)
    private val geminiLiveManager: GeminiLiveSessionManager = GeminiLiveSessionManager(
        context = application,
        onAutonomousTaskRequested = ::handleAutonomousTaskFromLive,
        onSessionLog = { role, text ->
            val trimmed = text.trim()
            if (trimmed.isNotEmpty() && _uiState.value.liveSessionLoggingEnabled) {
                taskMemoryStore.logChat(
                    role = if (role == "user") TaskMemoryStore.ROLE_USER else TaskMemoryStore.ROLE_ASSISTANT,
                    text = trimmed.take(220),
                )
            }
        },
        onPersonaSwitched = { newPersona ->
            TaskMemoryStore.activePersonaTag = newPersona.codeName
            val state = _uiState.value
            val activeKey = resolveActiveGeminiKey()
            val app = getApplication<Application>()
            if (state.isLiveMode && state.livePersonaUiModeEnabled && state.useGeminiLiveAudio &&
                activeKey.isNotEmpty() && hasMicPermission(app)
            ) {
                geminiLiveManager.start(
                    apiKey = activeKey,
                    persona = newPersona,
                    preferredModel = state.selectedModel,
                    hasMicPermission = { hasMicPermission(app) },
                )
            }
        },
        onFallbackToRest = { reason ->
            viewModelScope.launch(Dispatchers.Main) {
                val stillLive = _uiState.value.isLiveMode
                _uiState.update {
                    it.copy(
                        isGeminiLiveConnected = false,
                        voiceError = reason,
                        brainStatus = null,
                    )
                }
                if (stillLive) {
                    startLiveListeningTurn()
                }
            }
        },
    )

    private fun handleAutonomousTaskFromLive(goal: String) {
        val preview = DakshAction(
            replyHi = goal,
            action = GeminiBrainClient.ACTION_APP_TASK,
            target = goal,
            needsConfirm = false,
        )
        // Stop WebSocket mic capture cleanly before Accessibility automation takes over
        geminiLiveManager.stop()
        _uiState.update { it.copy(isGeminiLiveConnected = false) }
        launchTaskLoopFromViewModel(
            goal = goal,
            initialTargetApp = "",
            actionPreview = preview,
            fromLiveLoop = false,
        )
    }

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<DakshUiState> = _uiState.asStateFlow()

    val activePersona: StateFlow<PersonaConfig> = PersonaRegistry.activePersonaFlow
    val personaVoices: StateFlow<Map<String, PersonaVoiceGender>> = PersonaRegistry.voiceMapFlow

    val agentTimelineState: StateFlow<AgentTimelineUiState> = AgentTimelineStore.state
    private val _agentInlineReplyInput = MutableStateFlow("")
    val agentInlineReplyInput: StateFlow<String> = _agentInlineReplyInput.asStateFlow()
    private val _isAgentPromptListening = MutableStateFlow(false)
    val isAgentPromptListening: StateFlow<Boolean> = _isAgentPromptListening.asStateFlow()
    private val _isAgentReplyListening = MutableStateFlow(false)
    val isAgentReplyListening: StateFlow<Boolean> = _isAgentReplyListening.asStateFlow()

    private val _externalAppLaunchEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val externalAppLaunchEvents: SharedFlow<Unit> = _externalAppLaunchEvents.asSharedFlow()

    val pendingScheduledActions: StateFlow<List<ScheduledAction>> = ScheduledActionStore.pendingActionsFlow

    // Lazy Room ChatRepository — strictly initialized off Main Thread (Dispatchers.IO) to prevent startup ANR.
    @Volatile
    private var chatRepositoryInstance: ChatRepository? = null
    private var activeMessagesObserverJob: Job? = null
    private val _chatSessions = MutableStateFlow<List<ChatSession>>(emptyList())
    val chatSessions: StateFlow<List<ChatSession>> = _chatSessions.asStateFlow()
    private val _activeChatId = MutableStateFlow<String?>(null)
    val activeChatId: StateFlow<String?> = _activeChatId.asStateFlow()
    private val _activeSessionMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val activeSessionMessages: StateFlow<List<ChatMessage>> = _activeSessionMessages.asStateFlow()
    private val _replayingMessageId = MutableStateFlow<Long?>(null)
    val replayingMessageId: StateFlow<Long?> = _replayingMessageId.asStateFlow()

    private var liveLoopRestartJob: Job? = null
    private var wakeBurstJob: Job? = null
    private var brainAskJob: Job? = null
    private var agentRunnerJob: Job? = null
    private var consecutiveLiveErrors = 0
    private var keepTtsOnStopUntilMs = 0L
    @Volatile
    private var awaitingPhotoPromptDetails = false
    @Volatile
    private var cachedCapabilitySummary: String = ""
    @Volatile
    private var cachedCapabilityAtMs: Long = 0L
    @Volatile
    private var awaitingPhotoPromptSinceMs = 0L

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

    private val radarMessageListener = NotificationRadarService.PersonalMessageListener { record ->
        if (!FloatingDakshService.isRunning.value && isAppInForeground) {
            notificationAnnouncer.onNewPersonalMessage(record)
        }
    }

    @Volatile
    private var isHandlingGlobalKill = false
    private val globalKillListener: () -> Unit = {
        if (!isHandlingGlobalKill) {
            isHandlingGlobalKill = true
            try {
                liveLoopRestartJob?.cancel()
                liveLoopRestartJob = null
                brainAskJob?.cancel()
                brainAskJob = null
                agentRunnerJob?.cancel()
                agentRunnerJob = null
                _isAgentPromptListening.value = false
                _isAgentReplyListening.value = false
                _replayingMessageId.value = null
                _uiState.update {
                    it.copy(
                        isAskingBrain = false,
                        isLiveMode = false,
                        isListening = false,
                        isChatListening = false,
                        isGeminiLiveConnected = false,
                        brainStatus = null,
                    )
                }
                geminiLiveManager.stop()
                voiceEngine.stopAll()
            } finally {
                isHandlingGlobalKill = false
            }
        }
    }

    init {
        NotificationRadarService.addListener(radarMessageListener)
        DakshTaskLoop.registerKillListener(globalKillListener)
        // Warm up EncryptedSharedPreferences & ApiKeyManager off the main thread
        // so Keystore IPC never stalls startup or triggers ANR.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val (savedKey, savedModel) = prefsManager.warmUp()
                com.daksh.assistant.voice.GeminiTtsClient.warmUpIo(getApplication(), prefsManager)
                AutoMemoryManager.warmUpIo(getApplication())
                val encrypted = prefsManager.isEncrypted
                val hasKey = savedKey.isNotBlank()
                ApiKeyManager.init(getApplication(), savedKey)
                _uiState.update { state ->
                    val effectiveKey = if (state.apiKeyInput.isBlank()) savedKey else state.apiKeyInput
                    val effectiveHasKey = effectiveKey.isNotBlank() || ApiKeyManager.hasAnyEnabledKey()
                    state.copy(
                        apiKeyInput = effectiveKey,
                        selectedModel = savedModel,
                        isEncryptedStorage = encrypted,
                        hasSavedKey = effectiveHasKey,
                        reactorState = if (state.isTesting || state.connectionResult != null) {
                            state.reactorState
                        } else if (effectiveHasKey || hasKey) {
                            ReactorState.READY
                        } else {
                            ReactorState.KEY_REQUIRED
                        },
                    )
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val repo = getChatRepositoryIo()
                val initialSession = repo.ensureActiveSession()
                _activeChatId.value = initialSession.chatId
                observeActiveSessionMessages(repo, initialSession.chatId)
                repo.allSessions.collect { list ->
                    _chatSessions.value = list
                }
            }
        }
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
            UserPrefs.userTitleFlow.collect { title ->
                _uiState.update { it.copy(savedUserTitle = title) }
            }
        }
        viewModelScope.launch {
            UserPrefs.whatsappConfirmFlow.collect { enabled ->
                _uiState.update { it.copy(whatsappConfirmBeforeSend = enabled) }
            }
        }
        viewModelScope.launch {
            UserPrefs.voiceBoostFlow.collect { enabled ->
                _uiState.update { it.copy(voiceBoostEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            UserPrefs.highAccuracyAudioFlow.collect { enabled ->
                _uiState.update { it.copy(highAccuracyAudioMode = enabled) }
            }
        }
        ToolPreferences.init(application)
        viewModelScope.launch {
            ToolPreferences.configFlow.collect { cfg ->
                _uiState.update { it.copy(toolsConfig = cfg) }
            }
        }
        viewModelScope.launch {
            voiceEngine.isSpeaking.collect { speaking ->
                if (geminiLiveManager.isRunning()) return@collect
                FloatingDakshService.setExternalSpeaking(speaking)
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
                if (geminiLiveManager.isRunning()) return@collect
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
                if (geminiLiveManager.isRunning()) return@collect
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
            geminiLiveManager.snapshot.collect { snap ->
                if (!geminiLiveManager.isRunning() && snap.phase == GeminiLivePhase.IDLE) return@collect
                val speaking = snap.phase == GeminiLivePhase.SPEAKING
                val listening = snap.phase == GeminiLivePhase.LISTENING
                val thinking = snap.phase == GeminiLivePhase.THINKING || snap.phase == GeminiLivePhase.CONNECTING
                FloatingDakshService.setExternalSpeaking(speaking)
                FloatingDakshService.updateExternalGlowAmplitude(snap.amplitude)
                _uiState.update { state ->
                    state.copy(
                        isGeminiLiveConnected = snap.isConnected,
                        isSpeaking = speaking,
                        isListening = listening,
                        isAskingBrain = thinking,
                        orbAmplitude = snap.amplitude,
                        brainStatus = when (snap.phase) {
                            GeminiLivePhase.CONNECTING -> "Connecting to Gemini Live..."
                            GeminiLivePhase.THINKING -> "thinking..."
                            GeminiLivePhase.LISTENING -> "hearing you"
                            GeminiLivePhase.SPEAKING -> "speaking"
                            GeminiLivePhase.IDLE -> null
                        },
                        brainInput = if (listening && snap.lastCaption.isNotBlank()) snap.lastCaption else state.brainInput,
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
        // Return lightweight defaults immediately so first frame renders before
        // EncryptedSharedPreferences/Keystore IPC runs on Dispatchers.IO in init {}.
        val liveUiMode = UserPrefs.isLivePersonaUiModeEnabled(getApplication())
        val liveLogging = UserPrefs.isLiveSessionLoggingEnabled(getApplication())
        val useGeminiLive = UserPrefs.isUseGeminiLiveAudioEnabled(getApplication())
        TaskMemoryStore.liveModeActive = liveUiMode
        TaskMemoryStore.liveSessionLoggingEnabled = liveLogging
        TaskMemoryStore.activePersonaTag = PersonaRegistry.getActivePersona(getApplication()).codeName
        return DakshUiState(
            apiKeyInput = "",
            selectedModel = GeminiModels.DEFAULT,
            isEncryptedStorage = true,
            hasSavedKey = false,
            reactorState = ReactorState.KEY_REQUIRED,
            isFillerVoiceEnabled = voiceEngine.isFillerEnabled(),
            cinematicOrbDance = PersonaRegistry.isCinematicOrbDanceEnabled(getApplication()),
            userTitleInput = UserPrefs.getUserTitle(getApplication()),
            savedUserTitle = UserPrefs.getUserTitle(getApplication()),
            whatsappConfirmBeforeSend = UserPrefs.isWhatsAppConfirmBeforeSend(getApplication()),
            voiceBoostEnabled = UserPrefs.isVoiceBoostEnabled(getApplication()),
            highAccuracyAudioMode = UserPrefs.isHighAccuracyAudioMode(getApplication()),
            livePersonaUiModeEnabled = liveUiMode,
            liveSessionLoggingEnabled = liveLogging,
            useGeminiLiveAudio = useGeminiLive,
            toolsConfig = ToolPreferences.getConfig(getApplication()),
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
            withContext(Dispatchers.IO) {
                ApiKeyManager.recordExternalTestResult(ApiProvider.GEMINI, trimmedKey, result)
            }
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
        val app = getApplication<Application>()
        val state = _uiState.value
        val activeKey = resolveActiveGeminiKey()
        if (state.livePersonaUiModeEnabled && state.useGeminiLiveAudio && activeKey.isNotEmpty() && hasMicPermission(app)) {
            voiceEngine.stopAll()
            geminiLiveManager.start(
                apiKey = activeKey,
                persona = PersonaRegistry.getActivePersona(app),
                preferredModel = state.selectedModel,
                hasMicPermission = { hasMicPermission(app) },
            )
        } else {
            startLiveListeningTurn()
        }
    }

    private fun resolveActiveGeminiKey(): String {
        val managed = ApiKeyManager.getActiveKey(ApiProvider.GEMINI)?.keyValue?.trim().orEmpty()
        if (managed.isNotEmpty()) return managed
        return prefsManager.getApiKey().trim()
    }

    fun setAppForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
        ScheduledActionManager.isAppForeground = inForeground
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
        geminiLiveManager.stop()
        voiceEngine.stopAll()
        FloatingDakshService.setExternalSpeaking(false)
        FloatingDakshService.forceHideEdgeGlow()
        _uiState.update {
            it.copy(
                isLiveMode = false,
                isAskingBrain = false,
                isListening = false,
                isSpeaking = false,
                isWakeBurst = false,
                isGeminiLiveConnected = false,
                brainStatus = null,
                orbAmplitude = 0f,
            )
        }
    }

    private fun startLiveListeningTurn() {
        if (!_uiState.value.isLiveMode) return
        if (voiceEngine.cancelMicIfMediaPlaying()) {
            return
        }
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
                    scheduleNextLiveListen(delayMs = 220L)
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
        _replayingMessageId.value = null
        if (_uiState.value.isLiveMode) {
            stopLiveMode()
            return
        }
        if (voiceEngine.isRecordingHighAccuracy()) {
            val recorded = voiceEngine.stopHighAccuracyRecording()
            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            if (recorded != null) {
                transcribeAndAskBrain(recorded, directChatMode = false)
            }
            return
        }
        if (_uiState.value.isListening) {
            voiceEngine.stopAll()
            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            return
        }
        if (_uiState.value.isAskingBrain || brainAskJob?.isActive == true) {
            brainAskJob?.cancel()
            brainAskJob = null
            voiceEngine.stopAll()
            _uiState.update { it.copy(isAskingBrain = false, brainStatus = null) }
        }
        _uiState.update { it.copy(brainInput = "", voiceError = null) }
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.16f)
        if (shouldUseHighAccuracyAudioMode()) {
            val started = voiceEngine.startHighAccuracyRecording(
                maxDurationMs = 8000L,
                onAutoStop = { file ->
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    transcribeAndAskBrain(file, directChatMode = false)
                },
                onError = { _ ->
                    // Seamless fallback to tuned local SpeechRecognizer
                    startTunedRecognizerForHome()
                },
                onAmplitude = { amp ->
                    FloatingDakshService.updateExternalGlowAmplitude(amp)
                    _uiState.update { it.copy(orbAmplitude = amp) }
                },
            )
            if (started) {
                _uiState.update { it.copy(brainInput = "सुन रहा हूँ (Gemini ऑडियो)... रोकने के लिए टैप करें") }
                return
            }
        }
        startTunedRecognizerForHome()
    }

    private fun startTunedRecognizerForHome() {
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

    private fun shouldUseHighAccuracyAudioMode(): Boolean {
        val app = getApplication<Application>()
        return UserPrefs.isHighAccuracyAudioMode(app) &&
            NetworkUtils.isOnline(app) &&
            brainClient.hasApiKey()
    }

    private fun transcribeAndAskBrain(audioFile: java.io.File, directChatMode: Boolean) {
        _uiState.update {
            it.copy(
                isChatListening = false,
                brainStatus = "ऑडियो समझा जा रहा है...",
                voiceError = null,
            )
        }
        viewModelScope.launch {
            val transcript = withContext(Dispatchers.IO) {
                brainClient.transcribeAudioWithGemini(audioFile)
            }
            if (!transcript.isNullOrBlank()) {
                val cleaned = transcript.trim()
                if (directChatMode) {
                    _uiState.update { state ->
                        val merged = if (state.chatInput.isBlank()) cleaned else "${state.chatInput.trimEnd()} $cleaned"
                        state.copy(
                            chatInput = merged,
                            brainStatus = null,
                            voiceError = null,
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            brainInput = cleaned,
                            brainStatus = null,
                            voiceError = null,
                        )
                    }
                    askBrain(
                        userText = cleaned,
                        speakResponses = true,
                        fromLiveLoop = false,
                        directChatMode = false,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        brainStatus = null,
                        voiceError = "ऑडियो साफ़ नहीं समझा गया। कृपया दोबारा बोलें।",
                    )
                }
            }
        }
    }

    fun onMicPermissionDenied() {
        val message = getApplication<Application>().getString(
            R.string.mic_permission_denied,
            UserPrefs.getUserTitle(getApplication()),
        )
        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
        _uiState.update { it.copy(voiceError = message, isLiveMode = false) }
    }

    fun onStopVoice() {
        val agentStatus = AgentTimelineStore.state.value.runStatus
        if (_uiState.value.isLiveMode ||
            notificationAnnouncer.isActive ||
            taskLoop.isRunning() ||
            agentStatus == AgentRunStatus.RUNNING ||
            agentStatus == AgentRunStatus.WAITING_FOR_YOU
        ) {
            return
        }
        val preserveTts = voiceEngine.isSpeaking.value || System.currentTimeMillis() < keepTtsOnStopUntilMs
        if (preserveTts) {
            voiceEngine.stopListening()
        } else {
            voiceEngine.stopAll()
            if (!FloatingDakshService.isTaskModeActive.value) {
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            }
        }
        _isAgentPromptListening.value = false
        _isAgentReplyListening.value = false
        _uiState.update { it.copy(isChatListening = false) }
    }

    fun onAgentPromptChanged(newValue: String) {
        AgentTimelineStore.setTaskPrompt(newValue)
        _uiState.update { it.copy(voiceError = null) }
    }

    fun onAgentInlineReplyChanged(newValue: String) {
        _agentInlineReplyInput.value = newValue
    }

    fun onAgentPromptMicClicked() {
        if (_isAgentPromptListening.value) {
            _isAgentPromptListening.value = false
            voiceEngine.stopListening()
            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            return
        }
        if (_uiState.value.isLiveMode) {
            stopLiveMode()
        }
        _isAgentReplyListening.value = false
        val existingPrefix = AgentTimelineStore.state.value.taskPrompt.trimEnd()
        voiceEngine.stopAll()
        _uiState.update { it.copy(voiceError = null) }
        _isAgentPromptListening.value = true
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.16f)
        voiceEngine.startListening(
            onTranscript = { transcript ->
                _isAgentPromptListening.value = false
                voiceEngine.stopListening()
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                val cleaned = transcript.trim()
                if (cleaned.isNotEmpty()) {
                    val merged = if (existingPrefix.isBlank()) cleaned else "$existingPrefix $cleaned"
                    AgentTimelineStore.setTaskPrompt(merged)
                    _uiState.update { it.copy(voiceError = null) }
                }
            },
            onError = { errorMsg ->
                _isAgentPromptListening.value = false
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                _uiState.update { it.copy(voiceError = errorMsg) }
            },
            onAmplitude = { amp ->
                FloatingDakshService.updateExternalGlowAmplitude(amp)
                _uiState.update { it.copy(orbAmplitude = amp) }
            },
            onPartialResult = { partial ->
                val cleanedPartial = partial.trim()
                if (cleanedPartial.isNotEmpty()) {
                    val merged = if (existingPrefix.isBlank()) cleanedPartial else "$existingPrefix $cleanedPartial"
                    AgentTimelineStore.setTaskPrompt(merged)
                }
            },
        )
    }

    fun onAgentInlineReplyMicClicked() {
        if (_isAgentReplyListening.value) {
            _isAgentReplyListening.value = false
            voiceEngine.stopListening()
            return
        }
        _isAgentPromptListening.value = false
        voiceEngine.stopAll()
        _uiState.update { it.copy(voiceError = null) }
        _isAgentReplyListening.value = true
        voiceEngine.startListening(
            onTranscript = { transcript ->
                _isAgentReplyListening.value = false
                voiceEngine.stopListening()
                if (transcript.isNotBlank()) {
                    _agentInlineReplyInput.value = transcript
                    submitAgentInlineReply(transcript)
                }
            },
            onError = { errorMsg ->
                _isAgentReplyListening.value = false
                _uiState.update { it.copy(voiceError = errorMsg) }
            },
            onAmplitude = { amp ->
                FloatingDakshService.updateExternalGlowAmplitude(amp)
                _uiState.update { it.copy(orbAmplitude = amp) }
            },
            onPartialResult = { partial ->
                _agentInlineReplyInput.value = partial
            },
        )
    }

    fun onAgentInlineReplySubmitted() {
        submitAgentInlineReply(_agentInlineReplyInput.value)
    }

    fun onAgentQuickConfirmBlocked() {
        submitAgentInlineReply("हो गया, आगे बढ़ो")
    }

    private fun submitAgentInlineReply(rawAnswer: String) {
        val cleaned = rawAnswer.trim()
        if (cleaned.isEmpty()) return
        _isAgentReplyListening.value = false
        voiceEngine.stopListening()
        _agentInlineReplyInput.value = ""
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, cleaned)

        val localCmd = LocalCommandParser.parseHardwareOrSystemOnly(cleaned)
        if (localCmd?.action?.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
            onAgentStopClicked()
            return
        }

        val handled = AgentTimelineStore.submitReply(cleaned)
        if (!handled && taskLoop.isRunning()) {
            taskLoop.submitUserInput(cleaned)
        }
    }

    fun onAgentStopClicked() {
        isHandlingGlobalKill = true
        try {
            _isAgentPromptListening.value = false
            _isAgentReplyListening.value = false
            _replayingMessageId.value = null
            liveLoopRestartJob?.cancel()
            liveLoopRestartJob = null
            brainAskJob?.cancel()
            brainAskJob = null
            agentRunnerJob?.cancel()
            agentRunnerJob = null
            PendingTaskManager.clear()
            val hadController = AgentTimelineStore.state.value.runStatus == AgentRunStatus.RUNNING ||
                AgentTimelineStore.state.value.runStatus == AgentRunStatus.WAITING_FOR_YOU
            DakshTaskLoop.triggerGlobalKillSwitch(getApplication())
            if (taskLoop.isRunning()) {
                taskLoop.stopTask()
            }
            if (hadController) {
                AgentTimelineStore.requestStop()
            }
            _uiState.update {
                it.copy(
                    isAskingBrain = false,
                    isLiveMode = false,
                    isListening = false,
                    isChatListening = false,
                    brainStatus = null,
                )
            }
            voiceEngine.stopAll()
            FloatingDakshService.forceHideEdgeGlow()
        } finally {
            isHandlingGlobalKill = false
        }
    }

    fun onAgentStartClicked() {
        val prompt = AgentTimelineStore.state.value.taskPrompt.trim()
        if (prompt.isEmpty()) return

        _isAgentPromptListening.value = false
        _isAgentReplyListening.value = false
        if (_uiState.value.isLiveMode) {
            stopLiveMode()
        }
        agentRunnerJob?.cancel()
        agentRunnerJob = null
        PendingTaskManager.clear()
        voiceEngine.stopAll()
        _agentInlineReplyInput.value = ""
        _uiState.update { it.copy(voiceError = null) }

        taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, prompt)
        persistChatToRoom(ChatMessage.ROLE_USER, prompt)
        AgentTimelineStore.startSession(goal = prompt, defaultModelBadge = "Flash-3.5")
        AgentTimelineStore.registerActiveController(
            onStop = { onAgentStopClicked() },
        )

        // Single Strict First-Match-Wins SkillRegistry: System Control -> Time & Routine -> Communication -> Power-User Utility -> Universal App Hands -> Web Knowledge
        val preferSemanticLlm = NetworkUtils.isOnline(getApplication()) && brainClient.hasApiKey()
        val initialRoute = SkillRegistry.route(
            context = getApplication(),
            rawInput = prompt,
            isTaskRunning = taskLoop.isRunning(),
            allowDirectAppActions = true,
            preferSemanticLlm = preferSemanticLlm,
        )
        when (initialRoute) {
            is SkillRegistry.SkillDecision.DismissActiveTask -> {
                isHandlingGlobalKill = true
                try {
                    DakshTaskLoop.triggerGlobalKillSwitch(getApplication())
                } finally {
                    isHandlingGlobalKill = false
                }
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, initialRoute.command.action.replyHi)
                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, initialRoute.command.action.replyHi)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Stop", initialRoute.command.action.replyHi)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 4000L
                voiceEngine.speakFinal(initialRoute.command.action.replyHi) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.DismissFollowUp -> {
                isHandlingGlobalKill = true
                try {
                    ActiveSessionContext.clearFollowUp()
                    DakshTaskLoop.triggerGlobalKillSwitch(getApplication())
                } finally {
                    isHandlingGlobalKill = false
                }
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, initialRoute.command.action.replyHi)
                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, initialRoute.command.action.replyHi)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Done", initialRoute.command.action.replyHi)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 4000L
                voiceEngine.speakFinal(initialRoute.command.action.replyHi) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.RelationConversationTrigger -> {
                ActiveSessionContext.startAwaitingRelation()
                val askPrompt = LocalCommandParser.RELATION_ASK_PROMPT_HI
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, askPrompt)
                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, askPrompt)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.NEED_USER_INPUT, "Relation", askPrompt)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                voiceEngine.speakFinal(askPrompt) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.RelationDetailsProvided -> {
                ActiveSessionContext.activateRelation(
                    relationship = initialRoute.details.relationship,
                    personName = initialRoute.details.personName,
                    tone = initialRoute.details.tone,
                    rawNote = initialRoute.rawPrompt,
                )
                val title = UserPrefs.getUserTitle(getApplication())
                val whoLabel = initialRoute.details.personName.ifBlank { initialRoute.details.relationship }
                val reply = "ठीक है $title, समझ गया। अब मैं $whoLabel से ${initialRoute.details.tone} में बात करूँगा — बोलिए या उन्हें माइक के पास आने दीजिए।"
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, reply)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Relation", reply)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                voiceEngine.speakFinal(reply) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.SameScreenFollowUp -> {
                ActiveSessionContext.refreshFollowUpWindow()
                val execResult = IntentActionRouter.executeWithCallback(
                    context = getApplication(),
                    action = initialRoute.command.action,
                    userPrompt = prompt,
                    onAsyncReply = { asyncReply ->
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                        persistChatToRoom(ChatMessage.ROLE_ASSISTANT, asyncReply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Screen", asyncReply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(asyncReply) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    },
                    onFallbackToTaskLoop = { fallbackGoal ->
                        launchAgentTaskLoop(
                            goal = fallbackGoal,
                            initialTargetApp = "",
                            initialDynamicSay = "",
                            startStep = 1,
                        )
                    },
                )
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, execResult.reply)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Screen", execResult.reply)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(execResult.reply) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.SafetyRefusal -> {
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, initialRoute.replyHi)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, "Safety", initialRoute.replyHi)
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = initialRoute.replyHi, modelBadge = "Safety")
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(initialRoute.replyHi) { FloatingDakshService.forceHideEdgeGlow() }
                return
            }

            is SkillRegistry.SkillDecision.DeviceStat -> {
                val statReply = DeviceStatsReader.read(
                    context = getApplication(),
                    type = initialRoute.statType,
                    userTitle = UserPrefs.getUserTitle(getApplication()),
                )
                _uiState.update { it.copy(usageAccessNeeded = statReply.needsUsagePermission) }
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, statReply.replyHi)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Device", statReply.replyHi)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(statReply.replyHi) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.NotificationRadar -> {
                viewModelScope.launch {
                    val reply = withContext(Dispatchers.IO) {
                        NotificationRadarStore.queryAndFormatHindi(
                            context = getApplication(),
                            query = initialRoute.query,
                            userTitle = UserPrefs.getUserTitle(getApplication()),
                        )
                    }
                    _uiState.update { it.copy(notificationAccessNeeded = reply.needsNotificationAccess) }
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply.replyHi)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Radar", reply.replyHi)
                    AgentTimelineStore.finishSession(completedCleanly = true)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(reply.replyHi) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                }
                return
            }

            is SkillRegistry.SkillDecision.PowerUserUtility -> {
                viewModelScope.launch {
                    val utilReply = SkillRegistry.executePowerUserUtility(
                        context = getApplication(),
                        action = initialRoute.action,
                        userTitle = UserPrefs.getUserTitle(getApplication()),
                    )
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, utilReply)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Utility", utilReply)
                    AgentTimelineStore.finishSession(completedCleanly = true)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(utilReply) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                }
                return
            }

            is SkillRegistry.SkillDecision.PendingFollowUp -> {
                val pendingRes = IntentActionRouter.tryHandlePendingFollowUp(
                    context = getApplication(),
                    rawTranscript = initialRoute.rawPrompt,
                    onAsyncReply = { asyncReply ->
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "WhatsApp", asyncReply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(asyncReply) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    },
                )
                if (pendingRes != null) {
                    if (pendingRes.awaitingAsyncReply) {
                        ensureCompactFloatingOrbIfPossible()
                        _externalAppLaunchEvents.tryEmit(Unit)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "WhatsApp", pendingRes.reply)
                        if (pendingRes.reply.isNotBlank()) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakNarration(pendingRes.reply)
                        }
                    } else {
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, pendingRes.reply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "WhatsApp", pendingRes.reply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(pendingRes.reply) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    }
                    return
                }
            }

            is SkillRegistry.SkillDecision.HardwareOrSystem -> {
                val hwCmd = initialRoute.command
                val execReply = IntentActionRouter.execute(getApplication(), hwCmd.action, prompt)
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execReply)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Flash-3.5", execReply)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(execReply) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.ScheduleCancel -> {
                viewModelScope.launch {
                    val cancelResult = withContext(Dispatchers.IO) {
                        ScheduledActionManager.cancelMatching(
                            context = getApplication(),
                            rawInput = initialRoute.rawPrompt,
                            userTitle = UserPrefs.getUserTitle(getApplication()),
                        )
                    }
                    refreshScheduledActions()
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, cancelResult.replyHi)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Schedule", cancelResult.replyHi)
                    AgentTimelineStore.finishSession(completedCleanly = true)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(cancelResult.replyHi) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                }
                return
            }

            is SkillRegistry.SkillDecision.ScheduleCreate -> {
                viewModelScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        ScheduledActionManager.schedule(
                            context = getApplication(),
                            parsed = initialRoute.parsed,
                            userTitle = UserPrefs.getUserTitle(getApplication()),
                        )
                    }
                    _uiState.update { it.copy(exactAlarmNeeded = result.needsExactPermission) }
                    refreshScheduledActions()
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, result.replyHi)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Schedule", result.replyHi)
                    AgentTimelineStore.finishSession(completedCleanly = true)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(result.replyHi) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                }
                return
            }

            is SkillRegistry.SkillDecision.CachedAppLaunch -> {
                val launch = IntentActionRouter.launchCachedWorkflow(getApplication(), initialRoute.workflow)
                if (launch.openedInstalledApp || launch.blockedSensitive) {
                    if (launch.openedInstalledApp) {
                        _externalAppLaunchEvents.tryEmit(Unit)
                    }
                    if (launch.blockedSensitive) {
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, launch.reply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, "Cache", launch.reply)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = launch.reply, modelBadge = "Cache")
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(launch.reply) { FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f) }
                        return
                    }
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "Cache", launch.reply)
                    viewModelScope.launch {
                        val verified = IntentActionRouter.verifyAppLaunchInForeground(
                            context = getApplication(),
                            expectedPackage = launch.packageName,
                            targetLabel = launch.targetName,
                        )
                        val finalMsg = verified.messageHi.ifBlank { launch.reply }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalMsg)
                        AgentTimelineStore.upsertStep(
                            1,
                            if (verified.verified) AgentStepStatus.COMPLETED else AgentStepStatus.BLOCKED,
                            "Cache",
                            finalMsg,
                        )
                        AgentTimelineStore.finishSession(completedCleanly = verified.verified, finalMessage = finalMsg, modelBadge = "Cache")
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(finalMsg) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    }
                    return
                }
            }

            is SkillRegistry.SkillDecision.DirectAppOrAction -> {
                val cmd = initialRoute.command
                if (cmd.action.action == GeminiBrainClient.ACTION_APP_TASK && !cmd.action.needsConfirm) {
                    launchAgentTaskLoop(
                        goal = prompt,
                        initialTargetApp = cmd.action.target,
                        initialDynamicSay = cmd.action.replyHi,
                        startStep = 1,
                    )
                    return
                }
                if (cmd.action.action == LocalCommandParser.ACTION_OPEN_APP) {
                    val launch = IntentActionRouter.launchAppOrPlayStore(getApplication(), cmd.action.target)
                    if (launch.openedInstalledApp) {
                        _externalAppLaunchEvents.tryEmit(Unit)
                    }
                    if (!launch.openedInstalledApp) {
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, launch.reply)
                        AgentTimelineStore.upsertStep(
                            1,
                            if (launch.openedPlayStoreSearch) AgentStepStatus.COMPLETED else AgentStepStatus.BLOCKED,
                            "Local",
                            launch.reply,
                        )
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = launch.reply, modelBadge = "Local")
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(launch.reply) { FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f) }
                        return
                    }
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "Local", launch.reply)
                    viewModelScope.launch {
                        val verified = IntentActionRouter.verifyAppLaunchInForeground(
                            context = getApplication(),
                            expectedPackage = launch.packageName,
                            targetLabel = launch.targetName,
                        )
                        if (verified.verified) {
                            IntentActionRouter.recordWorkflowAlias(getApplication(), prompt, cmd.action.target)
                        }
                        val finalMsg = verified.messageHi.ifBlank { launch.reply }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalMsg)
                        AgentTimelineStore.upsertStep(
                            1,
                            if (verified.verified) AgentStepStatus.COMPLETED else AgentStepStatus.BLOCKED,
                            "Local",
                            finalMsg,
                        )
                        AgentTimelineStore.finishSession(completedCleanly = verified.verified, finalMessage = finalMsg, modelBadge = "Local")
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(finalMsg) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    }
                    return
                }
                if (cmd.action.action == LocalCommandParser.ACTION_WHATSAPP_SHARE_DOWNLOAD) {
                    FloatingDakshService.showStatusPill("फ़ाइल तैयार कर रहा हूँ...")
                }
                val isExternalLaunch = cmd.shouldMinimize && IntentActionRouter.isExternalLaunchAction(cmd.action.action)
                val execResult = IntentActionRouter.executeWithCallback(
                    context = getApplication(),
                    action = cmd.action,
                    userPrompt = prompt,
                    onAsyncReply = { asyncReply ->
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Direct", asyncReply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(asyncReply) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    },
                    onFallbackToTaskLoop = { fallbackGoal ->
                        launchAgentTaskLoop(
                            goal = fallbackGoal,
                            initialTargetApp = "",
                            initialDynamicSay = "",
                            startStep = 1,
                        )
                    },
                )
                if (isExternalLaunch) {
                    ensureCompactFloatingOrbIfPossible()
                    _externalAppLaunchEvents.tryEmit(Unit)
                }
                if (execResult.awaitingAsyncReply) {
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "Direct", execResult.reply)
                    if (execResult.reply.isNotBlank()) {
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                        voiceEngine.speakNarration(execResult.reply)
                    }
                    return
                }
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Direct", execResult.reply)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(execResult.reply) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
                return
            }

            is SkillRegistry.SkillDecision.ToolDisabled -> {
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, initialRoute.replyHi)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, "Tool Off", initialRoute.replyHi)
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = initialRoute.replyHi, modelBadge = "Tool Off")
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(initialRoute.replyHi) { FloatingDakshService.forceHideEdgeGlow() }
                return
            }

            is SkillRegistry.SkillDecision.OnlineChatOrLlm,
            SkillRegistry.SkillDecision.Empty,
            -> Unit
        }

        val enableLiveWebSearch = (initialRoute as? SkillRegistry.SkillDecision.OnlineChatOrLlm)?.enableGoogleSearch == true

        val isOnlineWithKey = NetworkUtils.isOnline(getApplication()) && brainClient.hasApiKey()
        if (!isOnlineWithKey) {
            runAgentOfflineFallback(prompt)
            return
        }

        val screenHint = if (enableLiveWebSearch) "" else captureExternalScreenHint()
        voiceEngine.speakThinkingFillerNow()
        agentRunnerJob = viewModelScope.launch {
            var handedOffToAsync = false
            KeepAwakeController.setActive(getApplication(), TOKEN_VIEWMODEL_BRAIN, true)
            try {
                val recentHistory = loadRoomContextHistoryIo(prompt)
                if (enableLiveWebSearch) {
                    AgentTimelineStore.upsertStep(
                        stepNumber = 1,
                        status = AgentStepStatus.RUNNING,
                        modelBadge = "Web Search",
                        narration = "ताज़ा जानकारी Google Search से ला रहा हूँ...",
                    )
                    brainClient.askDaksh(
                        userText = prompt,
                        screenContextHint = "",
                        forceDetailedChat = true,
                        enableGoogleSearch = true,
                        forceGoogleSearch = true,
                        conversationHistory = recentHistory,
                        onStatus = {},
                        onStreamReply = { partial ->
                            if (partial.isNotBlank()) {
                                AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "Web Search", partial)
                            }
                        },
                        onResult = { action ->
                            val finalReply = action.replyHi.ifBlank {
                                "${UserPrefs.getUserTitle(getApplication())}, अभी जानकारी नहीं मिल सकी।"
                            }
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                            persistChatToRoom(ChatMessage.ROLE_ASSISTANT, finalReply)
                            AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Web Search", finalReply)
                            AgentTimelineStore.finishSession(completedCleanly = true)
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 12_000L
                            voiceEngine.speakFinal(finalReply) {
                                FloatingDakshService.forceHideEdgeGlow()
                            }
                        },
                    )
                    return@launch
                }

                AgentTimelineStore.upsertStep(
                    stepNumber = 1,
                    status = AgentStepStatus.RUNNING,
                    modelBadge = "Flash-3.5",
                    narration = "टास्क समझकर प्लान तैयार कर रहा हूँ...",
                )
                var routerBadge = "Flash-3.5"
                ThinkingStatusStore.begin("समझ रहा हूँ...")
                val liveInventoryJson = CapabilityInventory.collect(getApplication()).compactSummaryForPrompt()
                ThinkingStatusStore.pushStep("उपलब्ध टूल देख रहा हूँ...")
                val decision = brainClient.classifyOnlineCommand(
                    userText = prompt,
                    pendingContext = null,
                    screenContextHint = screenHint,
                    conversationHistory = recentHistory,
                    capabilityInventoryJson = liveInventoryJson,
                    strictHighQuota = false,
                    onModelUsed = { tag -> routerBadge = tag },
                )
                ThinkingStatusStore.finish()
                if (decision == null) {
                    val routerErr = brainClient.lastErrorSummary
                    if (!routerErr.isNullOrBlank()) {
                        ConnectionLogStore.append("AGENT ROUTER fallback: $routerErr")
                    }
                    val localParsed = LocalCommandParser.parse(prompt)
                        ?: LocalCommandParser.parseExplicitAppOrActionFallback(getApplication(), prompt)
                    if (localParsed == null) {
                        val smartFallback = brainClient.fetchFallbackAnswer(prompt)
                        if (!smartFallback.isNullOrBlank()) {
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, smartFallback)
                            persistChatToRoom(ChatMessage.ROLE_ASSISTANT, smartFallback)
                            AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Web Fallback", smartFallback)
                            AgentTimelineStore.finishSession(completedCleanly = true, finalMessage = smartFallback, modelBadge = "Web Fallback")
                            _uiState.update {
                                it.copy(
                                    voiceError = null,
                                    brainStatus = null,
                                    brainAction = DakshAction(smartFallback, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                                )
                            }
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 12_000L
                            voiceEngine.speakFinal(smartFallback) { FloatingDakshService.forceHideEdgeGlow() }
                            return@launch
                        }
                        if (!routerErr.isNullOrBlank()) {
                            val spoken = brainClient.lastErrorSpokenHi
                                ?: GeminiBrainClient.buildSpokenErrorHi(brainClient.lastErrorHttpCode, switchingModel = false)
                            val detailMsg = "$spoken\n[$routerErr]"
                            logErrorToHistory("Agent API Error", detailMsg)
                            AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, detailMsg)
                            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = detailMsg, modelBadge = routerBadge)
                            _uiState.update { it.copy(voiceError = detailMsg, brainStatus = null, brainAction = DakshAction(detailMsg, GeminiBrainClient.ACTION_REPLY_ONLY, "", false)) }
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakFinal(spoken) { FloatingDakshService.forceHideEdgeGlow() }
                            return@launch
                        }
                    }
                    runAgentOfflineFallback(prompt)
                    handedOffToAsync = taskLoop.isRunning()
                    return@launch
                }

            when (decision.intent) {
                "whatsapp_send" -> {
                    val lowerPrompt = prompt.lowercase()
                    val wantsInstagram = decision.app.contains("instagram", ignoreCase = true) ||
                        ((lowerPrompt.contains("instagram") || lowerPrompt.contains("insta") || prompt.contains("इंस्टाग्राम") || prompt.contains("इंस्टा")) &&
                            !lowerPrompt.contains("whatsapp") && !prompt.contains("व्हाट्सएप"))
                    if (wantsInstagram) {
                        handedOffToAsync = true
                        val igSay = decision.say.ifBlank { "Instagram खोलकर मैसेज भेज रहा हूँ।" }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, igSay)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, igSay)
                        launchAgentTaskLoop(
                            goal = prompt,
                            initialTargetApp = "Instagram",
                            initialDynamicSay = igSay,
                            startStep = 2,
                            lockedActionType = ActiveSessionContext.ACTION_LOCK_SEND_MESSAGE,
                            reasonOpened = "Exact app routing: Instagram DM",
                        )
                        return@launch
                    }
                    if (!isToolEnabled(DakshTool.WHATSAPP_TOOLS)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.WHATSAPP_TOOLS, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    val step1Say = decision.say.ifBlank { "WhatsApp पर मैसेज भेजने की तैयारी कर रहा हूँ।" }
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, step1Say)
                    executeAgentWhatsAppStep(
                        contact = decision.contact,
                        phone = decision.phone,
                        message = decision.message,
                        dynamicSay = step1Say,
                        stepNo = 2,
                        modelBadge = routerBadge,
                    )
                }

                "youtube_play", GeminiBrainClient.INTENT_YOUTUBE_PLAY -> {
                    if (!isToolEnabled(DakshTool.YOUTUBE_CONTROL)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.YOUTUBE_CONTROL, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    val query = decision.query.ifBlank { prompt }
                    val parsedYt = com.daksh.assistant.actions.QueryCleaner.parseYouTubeCommand(prompt)
                    val askAfterSearch = parsedYt.askAfterSearch
                    val step1Say = if (askAfterSearch) {
                        com.daksh.assistant.actions.QueryCleaner.SEARCH_FOLLOW_UP_HI
                    } else {
                        decision.say.ifBlank { "YouTube खोलकर प्ले कर रहा हूँ।" }
                    }
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, step1Say)
                    AgentTimelineStore.upsertStep(2, AgentStepStatus.RUNNING, routerBadge, "YouTube पर वीडियो खोज रहा हूँ...")
                    ensureCompactFloatingOrbIfPossible()
                    _externalAppLaunchEvents.tryEmit(Unit)

                    val execResult = IntentActionRouter.executeYouTubeFromAi(
                        context = getApplication(),
                        query = query,
                        autoplay = decision.autoplay && !askAfterSearch,
                        dynamicSay = step1Say,
                        userPrompt = prompt,
                        onAsyncReply = { asyncReply ->
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                            AgentTimelineStore.upsertStep(2, AgentStepStatus.COMPLETED, routerBadge, asyncReply)
                            AgentTimelineStore.finishSession(completedCleanly = true)
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                            voiceEngine.speakFinal(asyncReply) {
                                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                            }
                        },
                    )
                    if (execResult.awaitingAsyncReply) {
                        handedOffToAsync = true
                        if (execResult.reply.isNotBlank()) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakNarration(execResult.reply)
                        }
                    } else {
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                        AgentTimelineStore.upsertStep(2, AgentStepStatus.COMPLETED, routerBadge, execResult.reply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(execResult.reply) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    }
                }

                "open_app" -> {
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.UNIVERSAL_APPS_PLAY_STORE, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    val targetApp = decision.app.ifBlank { decision.query.ifBlank { prompt } }
                    val reply = IntentActionRouter.executeOpenAppFromAi(getApplication(), targetApp, decision.say)
                    val launchedOk = !reply.contains("इंस्टॉल नहीं") &&
                        !reply.contains("खुल नहीं सका") &&
                        !reply.contains("साफ़ नहीं मिला")
                    if (launchedOk) {
                        ensureCompactFloatingOrbIfPossible()
                        _externalAppLaunchEvents.tryEmit(Unit)
                        val verified = IntentActionRouter.verifyAppLaunchInForeground(
                            context = getApplication(),
                            expectedPackage = "",
                            targetLabel = targetApp,
                        )
                        if (verified.verified) {
                            IntentActionRouter.recordWorkflowAlias(getApplication(), prompt, targetApp)
                        }
                    }
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                    persistChatToRoom(ChatMessage.ROLE_ASSISTANT, reply)
                    AgentTimelineStore.upsertStep(
                        stepNumber = 1,
                        status = if (launchedOk) AgentStepStatus.COMPLETED else AgentStepStatus.BLOCKED,
                        modelBadge = routerBadge,
                        narration = reply,
                    )
                    AgentTimelineStore.finishSession(completedCleanly = launchedOk)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(reply) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                }

                GeminiBrainClient.INTENT_MAPS -> {
                    val dest = decision.query.trim()
                    val mapReply = IntentActionRouter.executeWithCallback(
                        context = getApplication(),
                        action = DakshAction(
                            replyHi = decision.say,
                            action = GeminiBrainClient.ACTION_MAPS,
                            target = dest,
                            needsConfirm = false,
                        ),
                        userPrompt = prompt,
                    ).reply
                    _externalAppLaunchEvents.tryEmit(Unit)
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, mapReply)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, mapReply)
                    AgentTimelineStore.finishSession(completedCleanly = true)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(mapReply) { FloatingDakshService.forceHideEdgeGlow() }
                }

                GeminiBrainClient.INTENT_GMAIL -> {
                    val mailReply = IntentActionRouter.handleGmail(getApplication(), decision.query, decision.say)
                    _externalAppLaunchEvents.tryEmit(Unit)
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, mailReply)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, mailReply)
                    AgentTimelineStore.finishSession(completedCleanly = true)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(mailReply) { FloatingDakshService.forceHideEdgeGlow() }
                }

                "chrome_search" -> {
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.UNIVERSAL_APPS_PLAY_STORE, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    val chromeQuery = decision.query.ifBlank { decision.app.ifBlank { prompt } }
                    val knownSiteUrl = IntentActionRouter.resolveKnownWebsiteUrl(chromeQuery)
                        ?: IntentActionRouter.resolveKnownWebsiteUrl(prompt)
                    if (knownSiteUrl != null && IntentActionRouter.isOpenSiteOnlyIntent(prompt)) {
                        val directReply = IntentActionRouter.executeWithCallback(
                            context = getApplication(),
                            action = DakshAction(
                                replyHi = decision.say,
                                action = GeminiBrainClient.ACTION_CHROME,
                                target = knownSiteUrl,
                                needsConfirm = false,
                            ),
                            userPrompt = prompt,
                        ).reply
                        _externalAppLaunchEvents.tryEmit(Unit)
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, directReply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, directReply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(directReply) { FloatingDakshService.forceHideEdgeGlow() }
                    } else {
                        handedOffToAsync = true
                        val planSay = decision.say.ifBlank { "${UserPrefs.getUserTitle(getApplication())}, Chrome खोल रहा हूँ।" }
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, planSay)
                        launchAgentTaskLoop(
                            goal = prompt,
                            initialTargetApp = "chrome",
                            initialDynamicSay = decision.say,
                            startStep = 2,
                        )
                    }
                }

                "call", GeminiBrainClient.INTENT_PHONE_CALL -> {
                    if (!isToolEnabled(DakshTool.PHONE_CONTACTS_CALLING)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.PHONE_CONTACTS_CALLING, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    val target = decision.phone.ifBlank { decision.contact }
                    val reply = IntentActionRouter.executeCallFromAi(getApplication(), target, decision.say)
                    ensureCompactFloatingOrbIfPossible()
                    _externalAppLaunchEvents.tryEmit(Unit)
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, reply)
                    AgentTimelineStore.finishSession(completedCleanly = true)
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                    voiceEngine.speakFinal(reply) {
                        FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                    }
                }

                "video_call", GeminiBrainClient.INTENT_WHATSAPP_VIDEO_CALL -> {
                    val targetApp = if (decision.intent == GeminiBrainClient.INTENT_WHATSAPP_VIDEO_CALL) {
                        decision.app.ifBlank { "WhatsApp" }
                    } else {
                        decision.app.ifBlank {
                            IntentActionRouter.pickBestAppForAction(getApplication(), ActiveSessionContext.ACTION_LOCK_VIDEO_CALL)
                        }
                    }
                    val reqCallTool = if (targetApp.contains("whatsapp", ignoreCase = true)) {
                        DakshTool.WHATSAPP_TOOLS
                    } else {
                        DakshTool.PHONE_CONTACTS_CALLING
                    }
                    if (!isToolEnabled(reqCallTool)) {
                        val msg = ToolPreferences.disabledMessageHi(reqCallTool, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    val contactHint = decision.contact.ifBlank { decision.phone }.trim()
                    if (targetApp.contains("whatsapp", ignoreCase = true) && contactHint.isNotBlank()) {
                        val waCallRes = IntentActionRouter.executeWhatsAppVideoCallDirect(
                            context = getApplication(),
                            contact = decision.contact,
                            phone = decision.phone,
                            dynamicSay = decision.say,
                            onAsyncReply = { followUp ->
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, followUp)
                                voiceEngine.speakFinal(followUp) { FloatingDakshService.forceHideEdgeGlow() }
                            },
                        )
                        _externalAppLaunchEvents.tryEmit(Unit)
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, waCallRes.reply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, waCallRes.reply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(waCallRes.reply) { FloatingDakshService.forceHideEdgeGlow() }
                    } else if (targetApp.isBlank() && contactHint.isNotBlank()) {
                        val dialReply = IntentActionRouter.executeVideoOrAudioDialerFallback(
                            context = getApplication(),
                            target = contactHint,
                            preferVideo = true,
                            dynamicSay = decision.say,
                        )
                        _externalAppLaunchEvents.tryEmit(Unit)
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, dialReply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, dialReply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(dialReply) { FloatingDakshService.forceHideEdgeGlow() }
                    } else {
                        handedOffToAsync = true
                        val sayHi = decision.say.ifBlank {
                            val title = UserPrefs.getUserTitle(getApplication())
                            if (contactHint.isNotBlank()) {
                                "$title, $targetApp पर $contactHint को वीडियो कॉल लगा रहा हूँ!"
                            } else {
                                "$title, $targetApp खोलकर वीडियो कॉल बटन ढूंढ रहा हूँ!"
                            }
                        }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, sayHi)
                        launchAgentTaskLoop(
                            goal = prompt,
                            initialTargetApp = targetApp,
                            initialDynamicSay = sayHi,
                            startStep = 2,
                            lockedActionType = ActiveSessionContext.ACTION_LOCK_VIDEO_CALL,
                            reasonOpened = "User requested VIDEO_CALL${if (contactHint.isNotBlank()) " to $contactHint" else ""}",
                        )
                    }
                }

                GeminiBrainClient.INTENT_SHOPPING -> {
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.UNIVERSAL_APPS_PLAY_STORE, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    handedOffToAsync = true
                    val targetApp = decision.app.ifBlank { "Meesho" }
                    val cleanQuery = decision.query.trim()
                    val shopGoal = if (cleanQuery.isNotBlank() && !prompt.contains("SEARCH_QUERY:")) {
                        "$prompt | SEARCH_QUERY:$cleanQuery"
                    } else {
                        prompt
                    }
                    val sayHi = decision.say.ifBlank {
                        "${UserPrefs.getUserTitle(getApplication())}, $targetApp खोलकर ${cleanQuery.ifBlank { "सामान" }} देख रहा हूँ।"
                    }
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, sayHi)
                    launchAgentTaskLoop(
                        goal = shopGoal,
                        initialTargetApp = targetApp,
                        initialDynamicSay = sayHi,
                        startStep = 2,
                        lockedActionType = ActiveSessionContext.ACTION_LOCK_SHOPPING,
                        reasonOpened = "Autonomous shopping in $targetApp${if (cleanQuery.isNotBlank()) " for $cleanQuery" else ""}",
                    )
                }

                GeminiBrainClient.INTENT_WEB_SEARCH -> {
                    if (!isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.GOOGLE_LIVE_SEARCH, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "Web Search", "ताज़ा जानकारी खोज रहा हूँ...")
                    brainClient.askDaksh(
                        userText = prompt,
                        screenContextHint = "",
                        forceDetailedChat = true,
                        enableGoogleSearch = true,
                        forceGoogleSearch = true,
                        conversationHistory = recentHistory,
                        onStatus = {},
                        onStreamReply = { partial ->
                            if (partial.isNotBlank()) {
                                AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "Web Search", partial)
                            }
                        },
                        onResult = { action ->
                            val finalReply = action.replyHi.ifBlank {
                                "${UserPrefs.getUserTitle(getApplication())}, अभी जानकारी नहीं मिल सकी।"
                            }
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                            persistChatToRoom(ChatMessage.ROLE_ASSISTANT, finalReply)
                            AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Web Search", finalReply)
                            AgentTimelineStore.finishSession(completedCleanly = true)
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 12_000L
                            voiceEngine.speakFinal(finalReply) {
                                FloatingDakshService.forceHideEdgeGlow()
                            }
                        },
                    )
                }

                "task" -> {
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        val msg = ToolPreferences.disabledMessageHi(DakshTool.UNIVERSAL_APPS_PLAY_STORE, UserPrefs.getUserTitle(getApplication()))
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                        AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                        return@launch
                    }
                    handedOffToAsync = true
                    val planSay = decision.say.ifBlank { "${UserPrefs.getUserTitle(getApplication())}, टास्क प्लान तैयार है — शुरू कर रहा हूँ।" }
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, planSay)
                    launchAgentTaskLoop(
                        goal = prompt,
                        initialTargetApp = decision.app,
                        initialDynamicSay = decision.say,
                        startStep = 2,
                    )
                }

                else -> {
                    val explicitCmd = LocalCommandParser.parseExplicitAppOrActionFallback(getApplication(), prompt)
                    if (explicitCmd != null) {
                        val reqTool = toolForLocalAction(explicitCmd.action.action)
                        if (reqTool != null && !isToolEnabled(reqTool)) {
                            val msg = ToolPreferences.disabledMessageHi(reqTool, UserPrefs.getUserTitle(getApplication()))
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, msg)
                            AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, routerBadge, msg)
                            AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = msg, modelBadge = routerBadge)
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                            voiceEngine.speakFinal(msg) { FloatingDakshService.forceHideEdgeGlow() }
                            return@launch
                        }
                        if (explicitCmd.action.action == GeminiBrainClient.ACTION_APP_TASK && !explicitCmd.action.needsConfirm) {
                            handedOffToAsync = true
                            val sayMsg = explicitCmd.action.replyHi.ifBlank { "${UserPrefs.getUserTitle(getApplication())}, काम शुरू कर रहा हूँ।" }
                            AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, sayMsg)
                            launchAgentTaskLoop(
                                goal = prompt,
                                initialTargetApp = explicitCmd.action.target,
                                initialDynamicSay = sayMsg,
                                startStep = 2,
                            )
                            return@launch
                        }
                        val execResult = IntentActionRouter.executeWithCallback(
                            context = getApplication(),
                            action = explicitCmd.action,
                            userPrompt = prompt,
                            onAsyncReply = { asyncReply ->
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, asyncReply)
                                AgentTimelineStore.finishSession(completedCleanly = true)
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                                voiceEngine.speakFinal(asyncReply) {
                                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                                }
                            },
                            onFallbackToTaskLoop = { fallbackGoal ->
                                launchAgentTaskLoop(
                                    goal = fallbackGoal,
                                    initialTargetApp = explicitCmd.action.target,
                                    initialDynamicSay = explicitCmd.action.replyHi,
                                    startStep = 2,
                                )
                            },
                        )
                        if (explicitCmd.shouldMinimize) {
                            ensureCompactFloatingOrbIfPossible()
                            _externalAppLaunchEvents.tryEmit(Unit)
                        }
                        if (execResult.awaitingAsyncReply) {
                            handedOffToAsync = true
                            AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, routerBadge, execResult.reply)
                            if (execResult.reply.isNotBlank()) {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                                voiceEngine.speakNarration(execResult.reply)
                            }
                            return@launch
                        }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, execResult.reply)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(execResult.reply) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                        return@launch
                    }

                    val saySummary = decision.say.ifBlank { "${UserPrefs.getUserTitle(getApplication())}, आपका सवाल समझ गया।" }
                    AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, routerBadge, saySummary)
                    if (SmartModelRouter.isCasualGreeting(prompt) && decision.say.isNotBlank()) {
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, decision.say)
                        AgentTimelineStore.finishSession(completedCleanly = true)
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(decision.say) {
                            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                        }
                    } else {
                        AgentTimelineStore.upsertStep(2, AgentStepStatus.RUNNING, "Flash-3.5", "विस्तार से जवाब तैयार कर रहा हूँ...")
                        brainClient.askDaksh(
                            userText = prompt,
                            screenContextHint = screenHint,
                            forceDetailedChat = true,
                            enableGoogleSearch = GeminiBrainClient.isLiveInfoQuery(prompt) && isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH),
                            conversationHistory = recentHistory,
                            onStatus = {},
                            onStreamReply = { partial ->
                                if (partial.isNotBlank()) {
                                    AgentTimelineStore.upsertStep(2, AgentStepStatus.RUNNING, "Flash-3.5", partial)
                                }
                            },
                            onResult = { action ->
                                val finalReply = action.replyHi.ifBlank { saySummary }
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, finalReply)
                                AgentTimelineStore.upsertStep(2, AgentStepStatus.COMPLETED, "Flash-3.5", finalReply)
                                AgentTimelineStore.finishSession(completedCleanly = true)
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 12_000L
                                voiceEngine.speakFinal(finalReply) {
                                    FloatingDakshService.forceHideEdgeGlow()
                                }
                            },
                        )
                    }
                }
            }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val errDetail = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "error"}"
                val errReply = "${UserPrefs.getUserTitle(getApplication())}, काम में त्रुटि आई: $errDetail"
                logErrorToHistory("Agent Error", errReply)
                AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = errReply, modelBadge = "Flash-3.5")
                _uiState.update { it.copy(voiceError = errReply, brainStatus = null) }
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                voiceEngine.speakFinal(errReply) { FloatingDakshService.forceHideEdgeGlow() }
            } finally {
                KeepAwakeController.setActive(getApplication(), TOKEN_VIEWMODEL_BRAIN, false)
                if (!handedOffToAsync && !taskLoop.isRunning()) {
                    FloatingDakshService.forceHideEdgeGlow()
                }
            }
        }
    }

    private fun executeAgentWhatsAppStep(
        contact: String,
        phone: String,
        message: String,
        dynamicSay: String,
        stepNo: Int,
        modelBadge: String,
    ) {
        AgentTimelineStore.upsertStep(
            stepNumber = stepNo,
            status = AgentStepStatus.RUNNING,
            modelBadge = modelBadge,
            narration = dynamicSay,
        )
        val execResult = IntentActionRouter.executeWhatsAppFromAi(
            context = getApplication(),
            contact = contact,
            phone = phone,
            message = message,
            dynamicSay = dynamicSay,
            onAsyncReply = { asyncReply ->
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                AgentTimelineStore.upsertStep(stepNo, AgentStepStatus.COMPLETED, modelBadge, asyncReply)
                AgentTimelineStore.finishSession(completedCleanly = true)
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                voiceEngine.speakFinal(asyncReply) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
            },
        )
        if (execResult.awaitingAsyncReply) {
            ensureCompactFloatingOrbIfPossible()
            _externalAppLaunchEvents.tryEmit(Unit)
            if (execResult.reply.isNotBlank()) {
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                voiceEngine.speakNarration(execResult.reply)
            }
            return
        }

        val pending = PendingTaskManager.getActive()
        if (pending != null) {
            AgentTimelineStore.setWaitingForUser(
                stepNumber = stepNo,
                question = execResult.reply,
                modelBadge = modelBadge,
                blockedSensitive = false,
            )
            AgentTimelineStore.updateReplyHandler { userAnswer ->
                if (PendingTaskManager.looksLikeCancel(userAnswer)) {
                    PendingTaskManager.clear()
                    val cancelMsg = "ठीक है ${UserPrefs.getUserTitle(getApplication())}, कैंसल कर दिया।"
                    AgentTimelineStore.finishSession(completedCleanly = false, finalMessage = cancelMsg, modelBadge = modelBadge)
                    voiceEngine.speakFinal(cancelMsg)
                } else {
                    AgentTimelineStore.resumeAfterUserInput(stepNo, userAnswer, modelBadge)
                    val digits = PendingTaskManager.extractPhoneDigits(userAnswer).orEmpty()
                    val nextContact = if (digits.length >= 7) pending.contactHint else userAnswer
                    executeAgentWhatsAppStep(
                        contact = nextContact,
                        phone = digits,
                        message = pending.messageText,
                        dynamicSay = "ठीक है ${UserPrefs.getUserTitle(getApplication())}, अब $userAnswer पर मैसेज भेज रहा हूँ।",
                        stepNo = stepNo + 1,
                        modelBadge = modelBadge,
                    )
                }
            }
            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
            voiceEngine.speakFinal(execResult.reply)
            return
        }

        val failed = execResult.reply.contains("इंस्टॉल नहीं") ||
            execResult.reply.contains("खुल नहीं") ||
            execResult.reply.contains("त्रुटि")
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
        AgentTimelineStore.upsertStep(
            stepNumber = stepNo,
            status = if (failed) AgentStepStatus.BLOCKED else AgentStepStatus.COMPLETED,
            modelBadge = modelBadge,
            narration = execResult.reply,
        )
        AgentTimelineStore.finishSession(completedCleanly = !failed)
        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
        voiceEngine.speakFinal(execResult.reply) {
            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
        }
    }

    private fun runAgentOfflineFallback(prompt: String) {
        val localCmd = LocalCommandParser.parse(prompt)
        if (localCmd == null) {
            val reply = GeminiBrainClient.OFFLINE_FRIENDLY_REPLY_HI
            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, reply)
            AgentTimelineStore.upsertStep(1, AgentStepStatus.BLOCKED, "Offline", reply)
            AgentTimelineStore.finishSession(completedCleanly = false)
            voiceEngine.speakFinal(reply) {
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            }
            return
        }
        if (localCmd.action.action == GeminiBrainClient.ACTION_APP_TASK && !localCmd.action.needsConfirm) {
            launchAgentTaskLoop(
                goal = prompt,
                initialTargetApp = localCmd.action.target,
                initialDynamicSay = localCmd.action.replyHi,
                startStep = 1,
            )
            return
        }
        val isExternalLaunch = localCmd.shouldMinimize &&
            IntentActionRouter.isExternalLaunchAction(localCmd.action.action)
        val execResult = IntentActionRouter.executeWithCallback(
            context = getApplication(),
            action = localCmd.action,
            userPrompt = prompt,
            onAsyncReply = { asyncReply ->
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Offline", asyncReply)
                AgentTimelineStore.finishSession(completedCleanly = true)
                voiceEngine.speakFinal(asyncReply) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
            },
            onFallbackToTaskLoop = { fallbackGoal ->
                launchAgentTaskLoop(
                    goal = fallbackGoal,
                    initialTargetApp = "",
                    initialDynamicSay = "",
                    startStep = 1,
                )
            },
        )
        if (isExternalLaunch) {
            ensureCompactFloatingOrbIfPossible()
            _externalAppLaunchEvents.tryEmit(Unit)
        }
        if (execResult.awaitingAsyncReply) {
            AgentTimelineStore.upsertStep(1, AgentStepStatus.RUNNING, "Offline", execResult.reply)
            if (execResult.reply.isNotBlank()) {
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                voiceEngine.speakNarration(execResult.reply)
            }
            return
        }
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
        AgentTimelineStore.upsertStep(1, AgentStepStatus.COMPLETED, "Offline", execResult.reply)
        AgentTimelineStore.finishSession(completedCleanly = true)
        voiceEngine.speakFinal(execResult.reply) {
            FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
        }
    }

    private fun launchAgentTaskLoop(
        goal: String,
        initialTargetApp: String,
        initialDynamicSay: String,
        startStep: Int,
        lockedActionType: String = ActiveSessionContext.ACTION_LOCK_NONE,
        reasonOpened: String = "",
    ) {
        val app = getApplication<Application>()
        val canStartServiceOverlay = FloatingDakshService.isRunning.value ||
            (FloatingDakshService.canDrawOverlay(app) && hasMicPermission(app))

        if (canStartServiceOverlay) {
            FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.25f)
            _externalAppLaunchEvents.tryEmit(Unit)
            FloatingDakshService.startAutonomousTask(
                context = app,
                goal = goal,
                initialTargetApp = initialTargetApp,
                initialDynamicSay = initialDynamicSay,
                strictHighQuota = false,
                startTimelineAtStep = startStep,
                lockedActionType = lockedActionType,
                reasonOpened = reasonOpened,
            )
            return
        }

        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.25f)
        if (initialTargetApp.isNotBlank()) {
            _externalAppLaunchEvents.tryEmit(Unit)
        }
        val preview = DakshAction(
            replyHi = initialDynamicSay.ifBlank { "${UserPrefs.getUserTitle(app)}, टास्क शुरू कर रहा हूँ।" },
            action = GeminiBrainClient.ACTION_APP_TASK,
            target = initialTargetApp,
            needsConfirm = false,
        )
        taskLoop.start(
            goal = goal,
            initialTargetApp = initialTargetApp,
            initialDynamicSay = initialDynamicSay,
            strictHighQuota = false,
            reportToAgentTimeline = true,
            startTimelineAtStep = startStep,
            lockedActionType = lockedActionType,
            reasonOpened = reasonOpened,
            onHudUpdate = { hudMsg ->
                val stillRunning = taskLoop.isRunning()
                _uiState.update { state ->
                    state.copy(
                        brainStatus = if (stillRunning) GeminiBrainClient.STATUS_THINKING else null,
                        brainAction = preview.copy(replyHi = hudMsg),
                    )
                }
            },
            onNeedUserInput = { question ->
                handleViewModelTaskNeedUserInput(
                    question = question,
                    actionPreview = preview,
                )
            },
            onTaskFinished = {
                _uiState.update { it.copy(brainStatus = null) }
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            },
        )
    }

    private fun ensureCompactFloatingOrbIfPossible() {
        val app = getApplication<Application>()
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
        if (!FloatingDakshService.isRunning.value &&
            FloatingDakshService.canDrawOverlay(app) &&
            hasMicPermission(app)
        ) {
            FloatingDakshService.start(app)
        }
    }

    private fun hasMicPermission(app: Application): Boolean =
        ContextCompat.checkSelfPermission(
            app,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    fun onClearTtsError() {
        FillerVoiceEngine.clearTtsError()
    }

    fun onSelectPersona(personaId: String) {
        val app = getApplication<Application>()
        PersonaRegistry.setActivePersona(app, personaId)
        val persona = PersonaRegistry.getActivePersona(app)
        TaskMemoryStore.activePersonaTag = persona.codeName
        if (geminiLiveManager.isRunning() && _uiState.value.isLiveMode && _uiState.value.useGeminiLiveAudio) {
            val activeKey = resolveActiveGeminiKey()
            if (activeKey.isNotEmpty() && hasMicPermission(app)) {
                geminiLiveManager.start(
                    apiKey = activeKey,
                    persona = persona,
                    preferredModel = _uiState.value.selectedModel,
                    hasMicPermission = { hasMicPermission(app) },
                )
            }
        }
    }

    fun onSetPersonaVoice(personaId: String, gender: PersonaVoiceGender) {
        PersonaRegistry.setVoiceForPersona(getApplication(), personaId, gender)
    }

    fun onToggleCinematicOrbDance(enabled: Boolean) {
        PersonaRegistry.setCinematicOrbDanceEnabled(getApplication(), enabled)
    }

    fun onUserTitleInputChanged(newValue: String) {
        _uiState.update { it.copy(userTitleInput = newValue.take(24), statusMessage = null) }
    }

    fun onSaveUserTitleClicked() {
        val app = getApplication<Application>()
        val saved = UserPrefs.saveUserTitle(app, _uiState.value.userTitleInput)
        _uiState.update {
            it.copy(
                userTitleInput = saved,
                savedUserTitle = saved,
                statusMessage = app.getString(R.string.user_title_saved_toast, saved),
            )
        }
    }

    fun onToggleWhatsAppConfirmBeforeSend(enabled: Boolean) {
        UserPrefs.setWhatsAppConfirmBeforeSend(getApplication(), enabled)
        _uiState.update { it.copy(whatsappConfirmBeforeSend = enabled) }
    }

    fun onToggleVoiceBoost(enabled: Boolean) {
        UserPrefs.setVoiceBoostEnabled(getApplication(), enabled)
        _uiState.update { it.copy(voiceBoostEnabled = enabled) }
    }

    fun onToggleHighAccuracyAudio(enabled: Boolean) {
        UserPrefs.setHighAccuracyAudioMode(getApplication(), enabled)
        _uiState.update { it.copy(highAccuracyAudioMode = enabled) }
    }

    fun onToggleLivePersonaUiMode(enabled: Boolean) {
        val app = getApplication<Application>()
        UserPrefs.setLivePersonaUiModeEnabled(app, enabled)
        TaskMemoryStore.liveModeActive = enabled
        TaskMemoryStore.activePersonaTag = PersonaRegistry.getActivePersona(app).codeName
        _uiState.update { it.copy(livePersonaUiModeEnabled = enabled) }
    }

    fun onToggleLiveSessionLogging(enabled: Boolean) {
        UserPrefs.setLiveSessionLoggingEnabled(getApplication(), enabled)
        TaskMemoryStore.liveSessionLoggingEnabled = enabled
        _uiState.update { it.copy(liveSessionLoggingEnabled = enabled) }
    }

    fun onToggleGeminiLiveAudio(enabled: Boolean) {
        val app = getApplication<Application>()
        UserPrefs.setUseGeminiLiveAudioEnabled(app, enabled)
        _uiState.update { it.copy(useGeminiLiveAudio = enabled) }
        if (_uiState.value.isLiveMode && _uiState.value.livePersonaUiModeEnabled) {
            if (enabled) {
                val activeKey = resolveActiveGeminiKey()
                if (activeKey.isNotEmpty() && hasMicPermission(app)) {
                    voiceEngine.stopAll()
                    geminiLiveManager.start(
                        apiKey = activeKey,
                        persona = PersonaRegistry.getActivePersona(app),
                        preferredModel = _uiState.value.selectedModel,
                        hasMicPermission = { hasMicPermission(app) },
                    )
                }
            } else if (geminiLiveManager.isRunning()) {
                geminiLiveManager.stop()
                _uiState.update { it.copy(isGeminiLiveConnected = false) }
                startLiveListeningTurn()
            }
        }
    }

    fun onToggleTool(tool: DakshTool, enabled: Boolean) {
        ToolPreferences.setEnabled(getApplication(), tool, enabled)
    }

    fun onChatInputChanged(newValue: String) {
        _uiState.update { it.copy(chatInput = newValue, voiceError = null) }
    }

    fun onChatAttachmentSelected(attachment: ChatAttachment) {
        _uiState.update { it.copy(pendingChatAttachment = attachment, voiceError = null) }
    }

    fun onClearChatAttachment() {
        _uiState.update { it.copy(pendingChatAttachment = null) }
    }

    fun onChatSendClicked() {
        val state = _uiState.value
        val text = state.chatInput.trim()
        val attachment = state.pendingChatAttachment
        if (text.isEmpty() && attachment == null) return
        _replayingMessageId.value = null
        _uiState.update {
            it.copy(
                chatInput = "",
                pendingChatAttachment = null,
                isChatListening = false,
                voiceError = null,
            )
        }
        val effectivePrompt = text.ifBlank {
            if (attachment != null) "Attached: ${attachment.displayName}" else ""
        }
        askBrain(
            userText = effectivePrompt,
            speakResponses = false,
            fromLiveLoop = false,
            directChatMode = true,
            attachment = attachment,
        )
    }

    fun onReplayChatMessageClicked(messageId: Long, text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (_replayingMessageId.value == messageId) {
            _replayingMessageId.value = null
            voiceEngine.stopAndResetAudioBuffer()
            return
        }
        voiceEngine.stopAndResetAudioBuffer()
        _replayingMessageId.value = messageId
        voiceEngine.speakWithBuiltInTtsOnly(cleaned) {
            if (_replayingMessageId.value == messageId) {
                _replayingMessageId.value = null
            }
        }
    }

    private fun getChatRepositoryIo(): ChatRepository {
        val existing = chatRepositoryInstance
        if (existing != null) return existing
        return synchronized(this) {
            chatRepositoryInstance ?: ChatRepository(
                DakshDatabase.getInstance(getApplication()).chatDao(),
            ).also { chatRepositoryInstance = it }
        }
    }

    private fun observeActiveSessionMessages(repo: ChatRepository, chatId: String) {
        activeMessagesObserverJob?.cancel()
        activeMessagesObserverJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repo.observeMessages(chatId).collect { msgs ->
                    if (_activeChatId.value == chatId) {
                        _activeSessionMessages.value = msgs
                    }
                }
            }
        }
    }

    private fun persistChatToRoom(role: String, content: String) {
        val cleaned = content.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            persistChatToRoomIo(role, cleaned)
        }
    }

    private suspend fun persistChatToRoomIo(role: String, content: String) = withContext(Dispatchers.IO) {
        val cleaned = content.trim()
        if (cleaned.isEmpty()) return@withContext
        val liveUiActive = _uiState.value.livePersonaUiModeEnabled
        if (liveUiActive && !_uiState.value.liveSessionLoggingEnabled) {
            return@withContext
        }
        val toStore = if (liveUiActive) {
            val tag = PersonaRegistry.getActivePersona(getApplication()).codeName
            "[$tag] ${cleaned.replace(Regex("\\s+"), " ").take(140)}"
        } else {
            cleaned
        }
        runCatching {
            val repo = getChatRepositoryIo()
            val currentId = _activeChatId.value
            val sessionId = if (currentId.isNullOrBlank()) {
                val created = repo.ensureActiveSession()
                _activeChatId.value = created.chatId
                observeActiveSessionMessages(repo, created.chatId)
                created.chatId
            } else {
                currentId
            }
            val (_, isFirstUserMessage) = repo.insertMessage(sessionId, role, toStore)
            if (role == ChatMessage.ROLE_USER && !liveUiActive) {
                AutoMemoryManager.extractAndSaveFromUserTextIo(getApplication(), cleaned)
            }
            if (isFirstUserMessage) {
                val fallbackTitle = cleaned.split(Regex("\\s+")).take(4).joinToString(" ").take(42)
                if (fallbackTitle.isNotBlank()) {
                    repo.updateTitle(sessionId, fallbackTitle)
                }
                if (!liveUiActive && NetworkUtils.isOnline(getApplication()) && brainClient.hasApiKey()) {
                    val aiTitle = brainClient.generateChatTitle(cleaned)
                    if (!aiTitle.isNullOrBlank()) {
                        repo.updateTitle(sessionId, aiTitle)
                    }
                }
            }
        }
    }

    private suspend fun loadRoomContextHistoryIo(excludeLatestUserText: String): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val repo = getChatRepositoryIo()
                val activeId = _activeChatId.value?.takeIf { it.isNotBlank() }
                    ?: repo.ensureActiveSession().also { created ->
                        _activeChatId.value = created.chatId
                        observeActiveSessionMessages(repo, created.chatId)
                    }.chatId
                val chrono = repo.getContextMessages(activeId, limit = ChatRepository.DEFAULT_CONTEXT_WINDOW)
                val cleanLatest = excludeLatestUserText.trim()
                val trimmed = if (cleanLatest.isNotEmpty() &&
                    chrono.isNotEmpty() &&
                    chrono.last().first.equals(ChatMessage.ROLE_USER, ignoreCase = true) &&
                    chrono.last().second.trim().equals(cleanLatest, ignoreCase = true)
                ) {
                    chrono.dropLast(1)
                } else {
                    chrono
                }
                if (trimmed.isNotEmpty()) {
                    trimmed.takeLast(ChatRepository.DEFAULT_CONTEXT_WINDOW)
                } else {
                    taskMemoryStore.getRecentChats(limit = 16)
                        .asReversed()
                        .map { it.role to it.text }
                        .let { list ->
                            if (cleanLatest.isNotEmpty() && list.isNotEmpty() &&
                                list.last().first.equals("user", ignoreCase = true) &&
                                list.last().second.trim().equals(cleanLatest, ignoreCase = true)
                            ) {
                                list.dropLast(1)
                            } else {
                                list
                            }
                        }
                        .takeLast(ChatRepository.DEFAULT_CONTEXT_WINDOW)
                }
            }.getOrDefault(emptyList())
        }

    fun onNewChatClicked() {
        // Immediately clear the visible chat stream and input so the UI responds instantaneously.
        _replayingMessageId.value = null
        _activeSessionMessages.value = emptyList()
        _uiState.update {
            it.copy(
                brainAction = null,
                brainStatus = null,
                isAskingBrain = false,
                voiceError = null,
                chatInput = "",
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val repo = getChatRepositoryIo()
                val newSession = repo.createNewSession()
                _activeChatId.value = newSession.chatId
                _activeSessionMessages.value = emptyList()
                observeActiveSessionMessages(repo, newSession.chatId)
            }
        }
    }

    fun checkAutoNewChatAfterIdle() {
        val ctx = getApplication<android.app.Application>()
        if (!UserPrefs.isAutoNewChatEnabled(ctx)) return
        val lastBgMs = UserPrefs.getLastAppBackgroundTimestamp(ctx)
        if (lastBgMs <= 0L) return
        val timeoutMin = UserPrefs.getAutoNewChatTimeoutMin(ctx)
        val elapsedMs = System.currentTimeMillis() - lastBgMs
        val shouldReset = if (timeoutMin <= 0) {
            elapsedMs >= 1_500L
        } else {
            elapsedMs >= timeoutMin * 60_000L
        }
        UserPrefs.clearAppBackgroundTimestamp(ctx)
        if (!shouldReset) return
        if (_activeSessionMessages.value.isNotEmpty() || _uiState.value.brainAction != null) {
            onNewChatClicked()
        }
    }

    fun onSelectChatSession(chatId: String) {
        if (chatId.isBlank()) return
        _replayingMessageId.value = null
        _activeChatId.value = chatId
        _uiState.update {
            it.copy(
                brainAction = null,
                brainStatus = null,
                voiceError = null,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val repo = getChatRepositoryIo()
                observeActiveSessionMessages(repo, chatId)
            }
        }
    }

    fun onDeleteChatSession(chatId: String) {
        if (chatId.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val repo = getChatRepositoryIo()
                val wasActive = _activeChatId.value == chatId
                repo.deleteSession(chatId)
                if (wasActive) {
                    val nextSession = repo.ensureActiveSession()
                    _activeChatId.value = nextSession.chatId
                    observeActiveSessionMessages(repo, nextSession.chatId)
                }
            }
        }
    }

    fun onClearActiveChatMessages() {
        _replayingMessageId.value = null
        _activeSessionMessages.value = emptyList()
        _uiState.update { it.copy(brainAction = null, brainStatus = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                taskMemoryStore.clearChats()
                val currentId = _activeChatId.value
                if (!currentId.isNullOrBlank()) {
                    getChatRepositoryIo().clearMessages(currentId)
                }
            }
        }
    }

    fun onChatMicClicked() {
        if (voiceEngine.isRecordingHighAccuracy()) {
            val recorded = voiceEngine.stopHighAccuracyRecording()
            _uiState.update { it.copy(isChatListening = false) }
            FloatingDakshService.forceHideEdgeGlow()
            if (recorded != null) {
                transcribeAndAskBrain(recorded, directChatMode = true)
            }
            return
        }
        if (_uiState.value.isChatListening) {
            _uiState.update { it.copy(isChatListening = false) }
            voiceEngine.stopListening()
            FloatingDakshService.forceHideEdgeGlow()
            return
        }
        if (_uiState.value.isLiveMode) {
            stopLiveMode()
        }
        _isAgentPromptListening.value = false
        _isAgentReplyListening.value = false
        voiceEngine.stopAll()
        _uiState.update { it.copy(isChatListening = true, voiceError = null) }
        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.16f)
        if (shouldUseHighAccuracyAudioMode()) {
            val started = voiceEngine.startHighAccuracyRecording(
                maxDurationMs = 8000L,
                onAutoStop = { file ->
                    FloatingDakshService.forceHideEdgeGlow()
                    transcribeAndAskBrain(file, directChatMode = true)
                },
                onError = { _ ->
                    startTunedRecognizerForChat()
                },
                onAmplitude = { amp ->
                    FloatingDakshService.updateExternalGlowAmplitude(amp)
                    _uiState.update { it.copy(orbAmplitude = amp) }
                },
            )
            if (started) return
        }
        startTunedRecognizerForChat()
    }

    private fun startTunedRecognizerForChat() {
        voiceEngine.startListening(
            onTranscript = { transcript ->
                _uiState.update { it.copy(isChatListening = false) }
                voiceEngine.stopListening()
                FloatingDakshService.forceHideEdgeGlow()
                val cleaned = transcript.trim()
                if (cleaned.isNotEmpty()) {
                    // Populate input box only so user can review/edit and press Send manually
                    _uiState.update { state ->
                        val merged = if (state.chatInput.isBlank()) cleaned else "${state.chatInput.trimEnd()} $cleaned"
                        state.copy(chatInput = merged, voiceError = null)
                    }
                }
            },
            onError = { errorMsg ->
                _uiState.update { it.copy(isChatListening = false, voiceError = errorMsg) }
                FloatingDakshService.forceHideEdgeGlow()
            },
            onAmplitude = { amp ->
                FloatingDakshService.updateExternalGlowAmplitude(amp)
                _uiState.update { it.copy(orbAmplitude = amp) }
            },
            onPartialResult = { partial ->
                if (partial.isNotBlank()) {
                    _uiState.update { it.copy(chatInput = partial) }
                }
            },
        )
    }

    private fun isToolEnabled(tool: DakshTool): Boolean =
        ToolPreferences.isEnabled(tool, getApplication())

    private fun isDeviceMediaPlaying(): Boolean {
        return runCatching {
            val am = getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.isMusicActive == true
        }.getOrDefault(false)
    }

    private fun toolForLocalAction(action: String): DakshTool? =
        SkillRegistry.toolForLocalAction(action)

    private fun replyToolDisabled(
        tool: DakshTool,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
    ) {
        val msg = ToolPreferences.disabledMessageHi(tool, UserPrefs.getUserTitle(getApplication()))
        finishSimpleViewModelReply(
            action = DakshAction(msg, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
            speakResponses = speakResponses,
            fromLiveLoop = fromLiveLoop,
            handOffToFloatingBubble = false,
        )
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

    fun refreshUsageAccessStatus() {
        val app = getApplication<Application>()
        val usageGranted = DeviceStatsReader.hasUsageAccess(app)
        val notifGranted = NotificationRadarService.isEnabledInSettings(app)
        val exactGranted = ScheduledActionManager.canScheduleExact(app)

        if (usageGranted) DeviceStatsReader.setUsageAccessNeeded(false)
        if (notifGranted) NotificationRadarStore.setNotificationAccessNeeded(false)
        if (exactGranted) ScheduledActionManager.setExactAlarmNeeded(false)

        _uiState.update { state ->
            state.copy(
                usageAccessNeeded = if (usageGranted) false else (state.usageAccessNeeded || DeviceStatsReader.usageAccessNeededFlow.value),
                notificationAccessNeeded = if (notifGranted) false else (state.notificationAccessNeeded || NotificationRadarStore.notificationAccessNeededFlow.value),
                exactAlarmNeeded = if (exactGranted) false else (state.exactAlarmNeeded || ScheduledActionManager.exactAlarmNeededFlow.value),
            )
        }
    }

    fun refreshScheduledActions() {
        viewModelScope.launch(Dispatchers.IO) {
            ScheduledActionStore.getPendingActions(getApplication())
        }
    }

    fun cancelScheduledAction(actionId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            ScheduledActionManager.cancel(getApplication(), actionId)
        }
    }

    private fun askBrain(
        userText: String,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
        directChatMode: Boolean = false,
        attachment: ChatAttachment? = null,
    ) {
        val current = _uiState.value
        if (current.isAskingBrain || brainAskJob?.isActive == true) return

        val prompt = userText.trim()
        if (prompt.isNotEmpty()) {
            taskMemoryStore.logChat(TaskMemoryStore.ROLE_USER, prompt)
            persistChatToRoom(ChatMessage.ROLE_USER, prompt)
        }

        // Instant universal voice-command persona switching (zero LLM latency, keeps all features active)
        val switchPersona = if (prompt.isNotEmpty()) PersonaRegistry.matchVoicePersonaSwitch(prompt) else null
        if (switchPersona != null) {
            if (taskLoop.isRunning()) taskLoop.stopTask()
            val app = getApplication<Application>()
            PersonaRegistry.setActivePersona(app, switchPersona.id)
            TaskMemoryStore.activePersonaTag = switchPersona.codeName
            val greeting = PersonaRegistry.liveGreetingFor(switchPersona, UserPrefs.getUserTitle(app))
            finishSimpleViewModelReply(
                action = DakshAction(greeting, "switch_persona", switchPersona.id, false),
                speakResponses = speakResponses,
                fromLiveLoop = fromLiveLoop,
                handOffToFloatingBubble = false,
            )
            return
        }

        // Single Strict First-Match-Wins Router: (a) stats/controls -> (b) schedules -> (c) direct app/actions -> (d) LLM/Search
        val awaitingFresh = prompt.isNotEmpty() && awaitingPhotoPromptDetails &&
            (System.currentTimeMillis() - awaitingPhotoPromptSinceMs) <= 3 * 60_000L
        if (!awaitingFresh && prompt.isNotEmpty() && GeminiBrainClient.isReferencePhotoPrompt(prompt)) {
            if (taskLoop.isRunning()) taskLoop.stopTask()
            DakshAccessibilityService.instance?.cancelPendingActions()
            voiceEngine.stopAndResetAudioBuffer()
            streamReferencePhotoVisionResponse(
                prompt = prompt,
                speakResponses = speakResponses,
                fromLiveLoop = fromLiveLoop,
            )
            return
        }
        if (!awaitingFresh && prompt.isNotEmpty() && PhotoPromptFlow.isPhotoGenerationRequest(prompt)) {
            if (taskLoop.isRunning()) taskLoop.stopTask()
            DakshAccessibilityService.instance?.cancelPendingActions()
            voiceEngine.stopAndResetAudioBuffer()
            awaitingPhotoPromptDetails = true
            awaitingPhotoPromptSinceMs = System.currentTimeMillis()
            finishSimpleViewModelReply(
                action = DakshAction(PhotoPromptFlow.QUESTIONS_HI, "photo_prompt_questions", "", false),
                speakResponses = speakResponses,
                fromLiveLoop = fromLiveLoop,
                handOffToFloatingBubble = false,
            )
            return
        }
        val waChatContact = if (!awaitingFresh && prompt.isNotEmpty()) {
            WhatsAppChatCoordinator.parseWhatsAppChatModeContact(prompt)
        } else {
            null
        }
        if (waChatContact != null) {
            if (taskLoop.isRunning()) taskLoop.stopTask()
            val statusMsg = WhatsAppChatCoordinator.startChatModeWithContact(getApplication<Application>(), waChatContact)
            finishSimpleViewModelReply(
                action = DakshAction(statusMsg, "whatsapp_chat_mode", waChatContact, false),
                speakResponses = speakResponses,
                fromLiveLoop = fromLiveLoop,
                handOffToFloatingBubble = false,
            )
            return
        }
        if (awaitingFresh) {
            awaitingPhotoPromptDetails = false
            if (PhotoPromptFlow.isCancelReply(prompt)) {
                finishSimpleViewModelReply(
                    action = DakshAction("ठीक है, फोटो प्रॉम्प्ट रद्द कर दिया।", "photo_prompt_cancelled", "", false),
                    speakResponses = speakResponses,
                    fromLiveLoop = fromLiveLoop,
                    handOffToFloatingBubble = false,
                )
                return
            }
            if (taskLoop.isRunning()) taskLoop.stopTask()
            DakshAccessibilityService.instance?.cancelPendingActions()
            voiceEngine.stopAndResetAudioBuffer()
            val includeFace = PhotoPromptFlow.parseIncludeFace(prompt)
            val sceneDesc = PhotoPromptFlow.cleanSceneDescription(prompt)
            val userTitle = UserPrefs.getUserTitle(getApplication())
            viewModelScope.launch {
                val savedPhotos = withContext(Dispatchers.IO) {
                    ReferencePhotoManager.getSavedPhotos(getApplication())
                }
                val hasSavedFace = savedPhotos.isNotEmpty()
                val referenceBytes = if (includeFace && hasSavedFace) {
                    withContext(Dispatchers.IO) {
                        savedPhotos.firstOrNull()?.takeIf { it.exists() }?.let { file ->
                            runCatching { file.readBytes() }.getOrNull()
                        }
                    }
                } else {
                    null
                }
                val craftedPrompt = try {
                    if (NetworkUtils.isOnline(getApplication()) && brainClient.hasApiKey()) {
                        withContext(Dispatchers.IO) {
                            brainClient.draftPhotoPrompt(sceneDesc, includeFace, referenceBytes)
                        }?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                } catch (_: Exception) {
                    null
                } ?: PhotoPromptFlow.buildFallbackPrompt(sceneDesc, includeFace)
                val formattedReply = PhotoPromptFlow.formatReplyWithPromptCard(
                    promptText = craftedPrompt,
                    includeFace = includeFace,
                    hasSavedFace = hasSavedFace,
                    userTitle = userTitle,
                )
                finishSimpleViewModelReply(
                    action = DakshAction(formattedReply, "photo_prompt_ready", "", false),
                    speakResponses = speakResponses,
                    fromLiveLoop = fromLiveLoop,
                    handOffToFloatingBubble = false,
                )
            }
            return
        } else if (awaitingPhotoPromptDetails) {
            awaitingPhotoPromptDetails = false
        }

        val preferSemanticLlm = NetworkUtils.isOnline(getApplication()) && brainClient.hasApiKey()
        val route = SkillRegistry.route(
            context = getApplication(),
            rawInput = prompt,
            isTaskRunning = taskLoop.isRunning(),
            allowDirectAppActions = true,
            preferSemanticLlm = preferSemanticLlm,
        )
        when (route) {
            is SkillRegistry.SkillDecision.DismissActiveTask -> {
                isHandlingGlobalKill = true
                try {
                    DakshTaskLoop.triggerGlobalKillSwitch(getApplication())
                } finally {
                    isHandlingGlobalKill = false
                }
                executeLocalCommandResult(route.command, prompt, speakResponses, fromLiveLoop)
                return
            }

            is SkillRegistry.SkillDecision.DismissFollowUp -> {
                isHandlingGlobalKill = true
                try {
                    ActiveSessionContext.clearFollowUp()
                    DakshTaskLoop.triggerGlobalKillSwitch(getApplication())
                } finally {
                    isHandlingGlobalKill = false
                }
                executeLocalCommandResult(route.command, prompt, speakResponses, fromLiveLoop)
                return
            }

            is SkillRegistry.SkillDecision.RelationConversationTrigger -> {
                ActiveSessionContext.startAwaitingRelation()
                finishSimpleViewModelReply(
                    action = DakshAction(LocalCommandParser.RELATION_ASK_PROMPT_HI, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                    speakResponses = speakResponses,
                    fromLiveLoop = fromLiveLoop,
                    handOffToFloatingBubble = false,
                )
                return
            }

            is SkillRegistry.SkillDecision.RelationDetailsProvided -> {
                ActiveSessionContext.activateRelation(
                    relationship = route.details.relationship,
                    personName = route.details.personName,
                    tone = route.details.tone,
                    rawNote = route.rawPrompt,
                )
                val title = UserPrefs.getUserTitle(getApplication())
                val whoLabel = route.details.personName.ifBlank { route.details.relationship }
                val reply = "ठीक है $title, समझ गया। अब मैं $whoLabel से ${route.details.tone} में बात करूँगा — बोलिए या उन्हें माइक के पास आने दीजिए।"
                finishSimpleViewModelReply(
                    action = DakshAction(reply, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                    speakResponses = speakResponses,
                    fromLiveLoop = fromLiveLoop,
                    handOffToFloatingBubble = false,
                )
                return
            }

            is SkillRegistry.SkillDecision.SameScreenFollowUp -> {
                ActiveSessionContext.refreshFollowUpWindow()
                executeLocalCommandResult(route.command, prompt, speakResponses, fromLiveLoop)
                return
            }

            is SkillRegistry.SkillDecision.SafetyRefusal -> {
                if (taskLoop.isRunning()) taskLoop.stopTask()
                DakshAccessibilityService.instance?.cancelPendingActions()
                voiceEngine.stopAndResetAudioBuffer()
                finishSimpleViewModelReply(
                    action = DakshAction(route.replyHi, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                    speakResponses = speakResponses,
                    fromLiveLoop = fromLiveLoop,
                    handOffToFloatingBubble = false,
                )
                return
            }

            is SkillRegistry.SkillDecision.DeviceStat -> {
                if (taskLoop.isRunning()) taskLoop.stopTask()
                DakshAccessibilityService.instance?.cancelPendingActions()
                voiceEngine.stopAndResetAudioBuffer()
                val statReply = DeviceStatsReader.read(
                    context = getApplication(),
                    type = route.statType,
                    userTitle = UserPrefs.getUserTitle(getApplication()),
                )
                _uiState.update { it.copy(usageAccessNeeded = statReply.needsUsagePermission) }
                finishSimpleViewModelReply(
                    action = DakshAction(
                        statReply.replyHi,
                        "device_stat_${route.statType.name.lowercase()}",
                        "",
                        false,
                    ),
                    speakResponses = speakResponses,
                    fromLiveLoop = fromLiveLoop,
                    handOffToFloatingBubble = false,
                )
                return
            }

            is SkillRegistry.SkillDecision.NotificationRadar -> {
                if (taskLoop.isRunning()) taskLoop.stopTask()
                DakshAccessibilityService.instance?.cancelPendingActions()
                voiceEngine.stopAndResetAudioBuffer()
                viewModelScope.launch {
                    val reply = withContext(Dispatchers.IO) {
                        NotificationRadarStore.queryAndFormatHindi(
                            context = getApplication(),
                            query = route.query,
                            userTitle = UserPrefs.getUserTitle(getApplication()),
                        )
                    }
                    _uiState.update { it.copy(notificationAccessNeeded = reply.needsNotificationAccess) }
                    finishSimpleViewModelReply(
                        action = DakshAction(reply.replyHi, "notification_radar_query", "", false),
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = false,
                    )
                }
                return
            }

            is SkillRegistry.SkillDecision.PowerUserUtility -> {
                if (taskLoop.isRunning()) taskLoop.stopTask()
                DakshAccessibilityService.instance?.cancelPendingActions()
                voiceEngine.stopAndResetAudioBuffer()
                viewModelScope.launch {
                    val utilReply = SkillRegistry.executePowerUserUtility(
                        context = getApplication(),
                        action = route.action,
                        userTitle = UserPrefs.getUserTitle(getApplication()),
                    )
                    finishSimpleViewModelReply(
                        action = DakshAction(utilReply, "power_user_utility", "", false),
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = false,
                    )
                }
                return
            }

            is SkillRegistry.SkillDecision.PendingFollowUp -> {
                val pendingRes = IntentActionRouter.tryHandlePendingFollowUp(
                    context = getApplication(),
                    rawTranscript = route.rawPrompt,
                    onAsyncReply = { asyncReply ->
                        finishSimpleViewModelReply(
                            DakshAction(asyncReply, LocalCommandParser.ACTION_WHATSAPP_MESSAGE, "", false),
                            speakResponses,
                            fromLiveLoop,
                            FloatingDakshService.isRunning.value,
                        )
                    },
                )
                if (pendingRes != null) {
                    val handOff = FloatingDakshService.isRunning.value && pendingRes.awaitingAsyncReply
                    if (handOff) {
                        liveLoopRestartJob?.cancel()
                        liveLoopRestartJob = null
                        FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                        _uiState.update { it.copy(isLiveMode = false) }
                        _externalAppLaunchEvents.tryEmit(Unit)
                    }
                    if (pendingRes.awaitingAsyncReply) {
                        _uiState.update {
                            it.copy(
                                isAskingBrain = false,
                                brainStatus = GeminiBrainClient.STATUS_THINKING,
                                brainAction = DakshAction(pendingRes.reply, LocalCommandParser.ACTION_WHATSAPP_MESSAGE, "", false),
                                voiceError = null,
                            )
                        }
                        if (speakResponses && pendingRes.reply.isNotBlank()) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakNarration(pendingRes.reply)
                        }
                    } else {
                        finishSimpleViewModelReply(
                            DakshAction(pendingRes.reply, LocalCommandParser.ACTION_WHATSAPP_MESSAGE, "", false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                    }
                    return
                }
            }

            is SkillRegistry.SkillDecision.HardwareOrSystem -> {
                executeLocalCommandResult(route.command, prompt, speakResponses, fromLiveLoop)
                return
            }

            is SkillRegistry.SkillDecision.ScheduleCancel -> {
                if (taskLoop.isRunning()) taskLoop.stopTask()
                DakshAccessibilityService.instance?.cancelPendingActions()
                voiceEngine.stopAndResetAudioBuffer()
                viewModelScope.launch {
                    val cancelResult = withContext(Dispatchers.IO) {
                        ScheduledActionManager.cancelMatching(
                            context = getApplication(),
                            rawInput = route.rawPrompt,
                            userTitle = UserPrefs.getUserTitle(getApplication()),
                        )
                    }
                    finishSimpleViewModelReply(
                        action = DakshAction(cancelResult.replyHi, "scheduled_action_cancel", "", false),
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = false,
                    )
                }
                return
            }

            is SkillRegistry.SkillDecision.ScheduleCreate -> {
                if (taskLoop.isRunning()) taskLoop.stopTask()
                DakshAccessibilityService.instance?.cancelPendingActions()
                voiceEngine.stopAndResetAudioBuffer()
                viewModelScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        ScheduledActionManager.schedule(
                            context = getApplication(),
                            parsed = route.parsed,
                            userTitle = UserPrefs.getUserTitle(getApplication()),
                        )
                    }
                    _uiState.update { it.copy(exactAlarmNeeded = result.needsExactPermission) }
                    finishSimpleViewModelReply(
                        action = DakshAction(result.replyHi, "scheduled_action", "", false),
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = false,
                    )
                }
                return
            }

            is SkillRegistry.SkillDecision.CachedAppLaunch -> {
                val launch = IntentActionRouter.launchCachedWorkflow(getApplication(), route.workflow)
                if (launch.openedInstalledApp || launch.blockedSensitive) {
                    val handOff = launch.openedInstalledApp && FloatingDakshService.isRunning.value
                    if (launch.openedInstalledApp) {
                        if (handOff) {
                            liveLoopRestartJob?.cancel()
                            liveLoopRestartJob = null
                            FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                            _uiState.update { it.copy(isLiveMode = false) }
                        }
                        _externalAppLaunchEvents.tryEmit(Unit)
                    }
                    if (launch.blockedSensitive) {
                        finishSimpleViewModelReply(
                            action = DakshAction(launch.reply, LocalCommandParser.ACTION_OPEN_APP, route.workflow.appLabel, false),
                            speakResponses = speakResponses,
                            fromLiveLoop = fromLiveLoop,
                            handOffToFloatingBubble = false,
                        )
                        return
                    }
                    viewModelScope.launch {
                        val verified = IntentActionRouter.verifyAppLaunchInForeground(
                            context = getApplication(),
                            expectedPackage = launch.packageName,
                            targetLabel = launch.targetName,
                        )
                        finishSimpleViewModelReply(
                            action = DakshAction(
                                verified.messageHi.ifBlank { launch.reply },
                                LocalCommandParser.ACTION_OPEN_APP,
                                route.workflow.appLabel,
                                false,
                            ),
                            speakResponses = speakResponses,
                            fromLiveLoop = fromLiveLoop,
                            handOffToFloatingBubble = verified.verified && handOff,
                        )
                    }
                    return
                }
            }

            is SkillRegistry.SkillDecision.DirectAppOrAction -> {
                val cmd = route.command
                if (cmd.action.action == LocalCommandParser.ACTION_WHATSAPP_SHARE_DOWNLOAD) {
                    FloatingDakshService.showStatusPill("फ़ाइल तैयार कर रहा हूँ...")
                }
                if (cmd.action.action == LocalCommandParser.ACTION_OPEN_APP) {
                    val launch = IntentActionRouter.launchAppOrPlayStore(getApplication(), cmd.action.target)
                    val handOff = launch.openedInstalledApp && FloatingDakshService.isRunning.value
                    if (launch.openedInstalledApp) {
                        if (handOff) {
                            liveLoopRestartJob?.cancel()
                            liveLoopRestartJob = null
                            FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                            _uiState.update { it.copy(isLiveMode = false) }
                        }
                        _externalAppLaunchEvents.tryEmit(Unit)
                    }
                    if (!launch.openedInstalledApp) {
                        finishSimpleViewModelReply(
                            action = DakshAction(launch.reply, LocalCommandParser.ACTION_OPEN_APP, cmd.action.target, false),
                            speakResponses = speakResponses,
                            fromLiveLoop = fromLiveLoop,
                            handOffToFloatingBubble = false,
                        )
                        return
                    }
                    viewModelScope.launch {
                        val verified = IntentActionRouter.verifyAppLaunchInForeground(
                            context = getApplication(),
                            expectedPackage = launch.packageName,
                            targetLabel = launch.targetName,
                        )
                        if (verified.verified) {
                            IntentActionRouter.recordWorkflowAlias(getApplication(), prompt, cmd.action.target)
                        }
                        finishSimpleViewModelReply(
                            action = DakshAction(
                                verified.messageHi.ifBlank { launch.reply },
                                LocalCommandParser.ACTION_OPEN_APP,
                                cmd.action.target,
                                false,
                            ),
                            speakResponses = speakResponses,
                            fromLiveLoop = fromLiveLoop,
                            handOffToFloatingBubble = verified.verified && handOff,
                        )
                    }
                    return
                }
                executeLocalCommandResult(cmd, prompt, speakResponses, fromLiveLoop)
                return
            }

            is SkillRegistry.SkillDecision.ToolDisabled -> {
                replyToolDisabled(route.tool, speakResponses, fromLiveLoop = false)
                return
            }

            is SkillRegistry.SkillDecision.OnlineChatOrLlm,
            SkillRegistry.SkillDecision.Empty,
            -> Unit
        }

        val isOnlineWithKey = NetworkUtils.isOnline(getApplication()) && brainClient.hasApiKey()
        if (!isOnlineWithKey) {
            runOfflineOrFallbackCommand(prompt, speakResponses, fromLiveLoop)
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
        if (prompt.isNotEmpty() && !directChatMode) {
            triggerWakeBurst()
            voiceEngine.speakThinkingFillerNow()
        }

        val screenHint = if (directChatMode) "" else captureExternalScreenHint()
        brainAskJob = viewModelScope.launch {
            var handedOffToLoopOrAsync = false
            KeepAwakeController.setActive(getApplication(), TOKEN_VIEWMODEL_BRAIN, true)
            try {
            val recentHistory = loadRoomContextHistoryIo(prompt)
            val isLiveInfo = GeminiBrainClient.isLiveInfoQuery(prompt)
            if (directChatMode) {
                if (isLiveInfo && !isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH)) {
                    replyToolDisabled(DakshTool.GOOGLE_LIVE_SEARCH, speakResponses, fromLiveLoop = false)
                    return@launch
                }
                val liveSearchOn = attachment == null && isLiveInfo && isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH)
                streamDetailedChatResponse(
                    prompt = prompt,
                    screenHint = "",
                    speakResponses = speakResponses,
                    fromLiveLoop = false,
                    enableGoogleSearch = liveSearchOn,
                    forceGoogleSearch = liveSearchOn,
                    preloadedHistory = recentHistory,
                    attachment = attachment,
                )
                return@launch
            }
            if (isLiveInfo) {
                if (isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH)) {
                    streamDetailedChatResponse(
                        prompt = prompt,
                        screenHint = "",
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        enableGoogleSearch = true,
                        forceGoogleSearch = true,
                        preloadedHistory = recentHistory,
                    )
                    return@launch
                } else {
                    replyToolDisabled(DakshTool.GOOGLE_LIVE_SEARCH, speakResponses, fromLiveLoop = false)
                    return@launch
                }
            }

            val pendingHint = PendingTaskManager.getActive()
            ThinkingStatusStore.begin("समझ रहा हूँ...")
            val nowInventoryMs = System.currentTimeMillis()
            val liveInventoryJson = if (cachedCapabilitySummary.isNotBlank() &&
                nowInventoryMs - cachedCapabilityAtMs < 30_000L
            ) {
                cachedCapabilitySummary
            } else {
                withContext(Dispatchers.IO) {
                    CapabilityInventory.collect(getApplication()).compactSummaryForPrompt()
                }.also { fresh ->
                    cachedCapabilitySummary = fresh
                    cachedCapabilityAtMs = nowInventoryMs
                }
            }
            ThinkingStatusStore.pushStep("उपलब्ध टूल देख रहा हूँ...")
            val decision = brainClient.classifyOnlineCommand(
                userText = prompt,
                pendingContext = pendingHint,
                screenContextHint = screenHint,
                conversationHistory = recentHistory,
                capabilityInventoryJson = liveInventoryJson,
            )
            ThinkingStatusStore.finish()
            if (decision == null) {
                val localParsed = if (pendingHint == null) {
                    LocalCommandParser.parse(prompt)
                        ?: LocalCommandParser.parseExplicitAppOrActionFallback(getApplication(), prompt)
                } else {
                    null
                }
                if (localParsed == null && pendingHint == null) {
                    val smartFallback = brainClient.fetchFallbackAnswer(prompt)
                    if (!smartFallback.isNullOrBlank()) {
                        finishSimpleViewModelReply(
                            DakshAction(smartFallback, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                        return@launch
                    }
                }
                val errSummary = brainClient.lastErrorSummary
                val errSpoken = brainClient.lastErrorSpokenHi
                    ?: GeminiBrainClient.buildSpokenErrorHi(brainClient.lastErrorHttpCode, switchingModel = false)
                runOfflineOrFallbackCommand(
                    prompt = prompt,
                    speakResponses = speakResponses,
                    fromLiveLoop = fromLiveLoop,
                    apiErrorSummary = errSummary,
                    apiErrorSpokenHi = errSpoken,
                )
                handedOffToLoopOrAsync = taskLoop.isRunning()
                return@launch
            }

            when (decision.intent) {
                "whatsapp_send" -> {
                    if (LocalCommandParser.isStudyOrKnowledgeQuery(prompt) ||
                        SmartModelRouter.isCasualGreeting(prompt)
                    ) {
                        PendingTaskManager.clear()
                        streamDetailedChatResponse(
                            prompt = prompt,
                            screenHint = screenHint,
                            speakResponses = speakResponses,
                            fromLiveLoop = fromLiveLoop,
                            preloadedHistory = recentHistory,
                        )
                        return@launch
                    }
                    val lowerPrompt = prompt.lowercase()
                    val wantsInstagram = decision.app.contains("instagram", ignoreCase = true) ||
                        ((lowerPrompt.contains("instagram") || lowerPrompt.contains("insta") || prompt.contains("इंस्टाग्राम") || prompt.contains("इंस्टा")) &&
                            !lowerPrompt.contains("whatsapp") && !prompt.contains("व्हाट्सएप"))
                    if (wantsInstagram) {
                        handedOffToLoopOrAsync = true
                        val igSay = decision.say.ifBlank { "Instagram खोलकर मैसेज भेज रहा हूँ।" }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, igSay)
                        launchTaskLoopFromViewModel(
                            goal = prompt,
                            initialTargetApp = "Instagram",
                            actionPreview = DakshAction(igSay, GeminiBrainClient.ACTION_APP_TASK, "Instagram", false),
                            initialDynamicSay = igSay,
                            fromLiveLoop = fromLiveLoop,
                            lockedActionType = ActiveSessionContext.ACTION_LOCK_SEND_MESSAGE,
                            reasonOpened = "Exact app routing: Instagram DM",
                        )
                        return@launch
                    }
                    if (!isToolEnabled(DakshTool.WHATSAPP_TOOLS)) {
                        replyToolDisabled(DakshTool.WHATSAPP_TOOLS, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    val handOff = FloatingDakshService.isRunning.value
                    val previewAction = DakshAction(
                        replyHi = decision.say,
                        action = LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
                        target = decision.contact.ifBlank { decision.phone },
                        needsConfirm = false,
                    )
                    val execResult = IntentActionRouter.executeWhatsAppFromAi(
                        context = getApplication(),
                        contact = decision.contact,
                        phone = decision.phone,
                        message = decision.message,
                        dynamicSay = decision.say,
                        onAsyncReply = { asyncReply ->
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                            persistChatToRoom(ChatMessage.ROLE_ASSISTANT, asyncReply)
                            _uiState.update {
                                it.copy(
                                    isAskingBrain = false,
                                    brainStatus = null,
                                    brainAction = previewAction.copy(replyHi = asyncReply),
                                    voiceError = null,
                                )
                            }
                            if (speakResponses) {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                                voiceEngine.speakFinal(asyncReply) {
                                    finishViewModelFollowUp(
                                        fromLiveLoop = fromLiveLoop,
                                        handOffToFloatingBubble = handOff,
                                    )
                                }
                            } else {
                                finishViewModelFollowUp(
                                    fromLiveLoop = fromLiveLoop,
                                    handOffToFloatingBubble = handOff,
                                )
                            }
                        },
                    )
                    if (execResult.awaitingAsyncReply) {
                        if (handOff) {
                            liveLoopRestartJob?.cancel()
                            liveLoopRestartJob = null
                            FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                            _uiState.update { it.copy(isLiveMode = false) }
                        }
                        _externalAppLaunchEvents.tryEmit(Unit)
                        _uiState.update {
                            it.copy(
                                isAskingBrain = false,
                                brainStatus = GeminiBrainClient.STATUS_THINKING,
                                brainAction = previewAction.copy(replyHi = execResult.reply),
                                voiceError = null,
                            )
                        }
                        // Launch WhatsApp & auto-send IN PARALLEL with speaking AI's dynamic "say"
                        if (speakResponses && execResult.reply.isNotBlank()) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakNarration(execResult.reply)
                        }
                        return@launch
                    }
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, execResult.reply)
                    _uiState.update {
                        it.copy(
                            isAskingBrain = false,
                            brainStatus = null,
                            brainAction = previewAction.copy(replyHi = execResult.reply),
                            voiceError = null,
                        )
                    }
                    if (speakResponses) {
                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                        voiceEngine.speakFinal(execResult.reply) {
                            finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                        }
                    } else {
                        finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                    }
                }

                "provide_number" -> {
                    if (LocalCommandParser.isStudyOrKnowledgeQuery(prompt) ||
                        SmartModelRouter.isCasualGreeting(prompt)
                    ) {
                        PendingTaskManager.clear()
                        streamDetailedChatResponse(
                            prompt = prompt,
                            screenHint = screenHint,
                            speakResponses = speakResponses,
                            fromLiveLoop = fromLiveLoop,
                            preloadedHistory = recentHistory,
                        )
                        return@launch
                    }
                    val pending = PendingTaskManager.getActive()
                    if (pending != null && !isToolEnabled(DakshTool.WHATSAPP_TOOLS)) {
                        replyToolDisabled(DakshTool.WHATSAPP_TOOLS, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    if (pending == null && decision.phone.length >= 7 && !isToolEnabled(DakshTool.PHONE_CONTACTS_CALLING)) {
                        replyToolDisabled(DakshTool.PHONE_CONTACTS_CALLING, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    val handOff = FloatingDakshService.isRunning.value
                    val previewAction = DakshAction(
                        replyHi = decision.say,
                        action = LocalCommandParser.ACTION_WHATSAPP_MESSAGE,
                        target = decision.phone.ifBlank { decision.contact },
                        needsConfirm = false,
                    )
                    if (pending != null) {
                        if (PendingTaskManager.looksLikeCancel(prompt)) {
                            PendingTaskManager.clear()
                            val cancelMsg = decision.say.ifBlank { "ठीक है ${UserPrefs.getUserTitle(getApplication())}, कैंसल कर दिया।" }
                            finishSimpleViewModelReply(previewAction.copy(replyHi = cancelMsg), speakResponses, fromLiveLoop, false)
                        } else {
                            val execResult = IntentActionRouter.executeWhatsAppFromAi(
                                context = getApplication(),
                                contact = decision.contact.ifBlank { pending.contactHint },
                                phone = decision.phone.ifBlank {
                                    PendingTaskManager.extractPhoneDigits(prompt).orEmpty()
                                },
                                message = pending.messageText,
                                dynamicSay = decision.say,
                                onAsyncReply = { asyncReply ->
                                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                                    persistChatToRoom(ChatMessage.ROLE_ASSISTANT, asyncReply)
                                    _uiState.update {
                                        it.copy(
                                            isAskingBrain = false,
                                            brainStatus = null,
                                            brainAction = previewAction.copy(replyHi = asyncReply),
                                        )
                                    }
                                    if (speakResponses) {
                                        keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                                        voiceEngine.speakFinal(asyncReply) {
                                            finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = handOff)
                                        }
                                    } else {
                                        finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = handOff)
                                    }
                                },
                            )
                            if (execResult.awaitingAsyncReply) {
                                if (handOff) {
                                    liveLoopRestartJob?.cancel()
                                    liveLoopRestartJob = null
                                    FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                                    _uiState.update { it.copy(isLiveMode = false) }
                                }
                                _externalAppLaunchEvents.tryEmit(Unit)
                                _uiState.update {
                                    it.copy(
                                        isAskingBrain = false,
                                        brainStatus = GeminiBrainClient.STATUS_THINKING,
                                        brainAction = previewAction.copy(replyHi = execResult.reply),
                                    )
                                }
                                if (speakResponses && execResult.reply.isNotBlank()) {
                                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                                    voiceEngine.speakNarration(execResult.reply)
                                }
                                return@launch
                            }
                            finishSimpleViewModelReply(previewAction.copy(replyHi = execResult.reply), speakResponses, fromLiveLoop, false)
                        }
                    } else if (decision.phone.length >= 7) {
                        val reply = IntentActionRouter.executeCallFromAi(getApplication(), decision.phone, decision.say)
                        _externalAppLaunchEvents.tryEmit(Unit)
                        finishSimpleViewModelReply(
                            DakshAction(reply, GeminiBrainClient.ACTION_CALL, decision.phone, false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                    } else {
                        val reply = decision.say.ifBlank { "जी ${UserPrefs.getUserTitle(getApplication())}, बताइए किस काम के लिए नंबर चाहिए?" }
                        finishSimpleViewModelReply(previewAction.copy(replyHi = reply), speakResponses, fromLiveLoop, false)
                    }
                }

                "youtube_play", GeminiBrainClient.INTENT_YOUTUBE_PLAY -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.YOUTUBE_CONTROL)) {
                        replyToolDisabled(DakshTool.YOUTUBE_CONTROL, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    // Immediately stop any auto-restarting mic loop when media/YouTube starts
                    liveLoopRestartJob?.cancel()
                    liveLoopRestartJob = null
                    voiceEngine.stopListening()
                    _uiState.update { it.copy(isLiveMode = false) }
                    val parsedYt = com.daksh.assistant.actions.QueryCleaner.parseYouTubeCommand(prompt)
                    val askAfterSearch = parsedYt.askAfterSearch
                    val ytSay = if (askAfterSearch) {
                        com.daksh.assistant.actions.QueryCleaner.SEARCH_FOLLOW_UP_HI
                    } else {
                        decision.say
                    }
                    val ytAction = DakshAction(
                        replyHi = ytSay,
                        action = LocalCommandParser.ACTION_YOUTUBE_SEARCH,
                        target = decision.query.ifBlank { prompt },
                        needsConfirm = false,
                    )
                    val execResult = IntentActionRouter.executeYouTubeFromAi(
                        context = getApplication(),
                        query = decision.query.ifBlank { prompt },
                        autoplay = decision.autoplay && !askAfterSearch,
                        dynamicSay = ytSay,
                        userPrompt = prompt,
                        onAsyncReply = { asyncReply ->
                            taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                            persistChatToRoom(ChatMessage.ROLE_ASSISTANT, asyncReply)
                            _uiState.update {
                                it.copy(
                                    isAskingBrain = false,
                                    brainStatus = null,
                                    brainAction = ytAction.copy(replyHi = asyncReply),
                                )
                            }
                            if (speakResponses) {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
                                voiceEngine.speakFinal(asyncReply) {
                                    FloatingDakshService.forceHideEdgeGlow()
                                }
                            } else {
                                FloatingDakshService.forceHideEdgeGlow()
                            }
                        },
                    )
                    _externalAppLaunchEvents.tryEmit(Unit)
                    if (execResult.awaitingAsyncReply) {
                        _uiState.update {
                            it.copy(
                                isAskingBrain = false,
                                brainStatus = GeminiBrainClient.STATUS_THINKING,
                                brainAction = ytAction.copy(replyHi = execResult.reply),
                            )
                        }
                        if (speakResponses && execResult.reply.isNotBlank()) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakNarration(execResult.reply)
                        }
                        return@launch
                    }
                    finishSimpleViewModelReply(ytAction.copy(replyHi = execResult.reply), speakResponses, fromLiveLoop = false, handOffToFloatingBubble = false)
                }

                "open_app" -> {
                    PendingTaskManager.clear()
                    val handOff = FloatingDakshService.isRunning.value
                    val hwCmd = LocalCommandParser.parseHardwareOrSystemOnly(prompt)
                    if (hwCmd != null && hwCmd.action.action == LocalCommandParser.ACTION_OPEN_SETTINGS) {
                        val reply = IntentActionRouter.execute(getApplication(), hwCmd.action, prompt)
                        val spoken = decision.say.ifBlank { reply }
                        if (handOff) {
                            liveLoopRestartJob?.cancel()
                            liveLoopRestartJob = null
                            FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                            _uiState.update { it.copy(isLiveMode = false) }
                        }
                        _externalAppLaunchEvents.tryEmit(Unit)
                        finishSimpleViewModelReply(hwCmd.action.copy(replyHi = spoken), speakResponses, fromLiveLoop, handOff)
                    } else {
                        if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                            replyToolDisabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, speakResponses, fromLiveLoop = false)
                            return@launch
                        }
                        val targetApp = decision.app.ifBlank { decision.query.ifBlank { prompt } }
                        val reply = IntentActionRouter.executeOpenAppFromAi(getApplication(), targetApp, decision.say)
                        val launchedOk = !reply.contains("इंस्टॉल नहीं") && !reply.contains("खुल नहीं सका") && !reply.contains("साफ़ नहीं मिला")
                        var finalOpenReply = reply
                        if (launchedOk) {
                            IntentActionRouter.recordWorkflowAlias(getApplication(), prompt, targetApp)
                            val verified = IntentActionRouter.verifyAppLaunchInForeground(
                                context = getApplication(),
                                expectedPackage = "",
                                targetLabel = targetApp,
                            )
                            if (verified.messageHi.isNotBlank()) {
                                finalOpenReply = verified.messageHi
                            }
                            if (handOff) {
                                liveLoopRestartJob?.cancel()
                                liveLoopRestartJob = null
                                FloatingDakshService.setExternalEdgeGlow(active = true, amplitude = 0.24f)
                                _uiState.update { it.copy(isLiveMode = false) }
                            }
                            _externalAppLaunchEvents.tryEmit(Unit)
                        }
                        finishSimpleViewModelReply(
                            DakshAction(finalOpenReply, LocalCommandParser.ACTION_OPEN_APP, targetApp, false),
                            speakResponses,
                            fromLiveLoop,
                            launchedOk && handOff,
                        )
                    }
                }

                "video_call", GeminiBrainClient.INTENT_WHATSAPP_VIDEO_CALL -> {
                    PendingTaskManager.clear()
                    val targetApp = if (decision.intent == GeminiBrainClient.INTENT_WHATSAPP_VIDEO_CALL) {
                        decision.app.ifBlank { "WhatsApp" }
                    } else {
                        decision.app.ifBlank {
                            IntentActionRouter.pickBestAppForAction(getApplication(), ActiveSessionContext.ACTION_LOCK_VIDEO_CALL)
                        }
                    }
                    val reqCallTool = if (targetApp.contains("whatsapp", ignoreCase = true)) {
                        DakshTool.WHATSAPP_TOOLS
                    } else {
                        DakshTool.PHONE_CONTACTS_CALLING
                    }
                    if (!isToolEnabled(reqCallTool)) {
                        replyToolDisabled(reqCallTool, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    val contactHint = decision.contact.ifBlank { decision.phone }.trim()
                    if (targetApp.contains("whatsapp", ignoreCase = true) && contactHint.isNotBlank()) {
                        val waCallRes = IntentActionRouter.executeWhatsAppVideoCallDirect(
                            context = getApplication(),
                            contact = decision.contact,
                            phone = decision.phone,
                            dynamicSay = decision.say,
                            onAsyncReply = { followUp ->
                                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, followUp)
                                voiceEngine.speakFinal(followUp) { FloatingDakshService.forceHideEdgeGlow() }
                            },
                        )
                        _externalAppLaunchEvents.tryEmit(Unit)
                        finishSimpleViewModelReply(
                            DakshAction(waCallRes.reply, GeminiBrainClient.ACTION_CALL, contactHint, false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                    } else if (targetApp.isBlank() && contactHint.isNotBlank()) {
                        val dialReply = IntentActionRouter.executeVideoOrAudioDialerFallback(
                            context = getApplication(),
                            target = contactHint,
                            preferVideo = true,
                            dynamicSay = decision.say,
                        )
                        _externalAppLaunchEvents.tryEmit(Unit)
                        finishSimpleViewModelReply(
                            DakshAction(dialReply, GeminiBrainClient.ACTION_CALL, contactHint, false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                    } else {
                        handedOffToLoopOrAsync = true
                        val sayHi = decision.say.ifBlank {
                            val title = UserPrefs.getUserTitle(getApplication())
                            if (contactHint.isNotBlank()) {
                                "$title, $targetApp पर $contactHint को वीडियो कॉल लगा रहा हूँ!"
                            } else {
                                "$title, $targetApp खोलकर वीडियो कॉल बटन ढूंढ रहा हूँ!"
                            }
                        }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                        launchTaskLoopFromViewModel(
                            goal = prompt,
                            initialTargetApp = targetApp,
                            actionPreview = DakshAction(sayHi, GeminiBrainClient.ACTION_APP_TASK, targetApp, false),
                            initialDynamicSay = sayHi,
                            fromLiveLoop = fromLiveLoop,
                            lockedActionType = ActiveSessionContext.ACTION_LOCK_VIDEO_CALL,
                            reasonOpened = "User requested VIDEO_CALL${if (contactHint.isNotBlank()) " to $contactHint" else ""}",
                        )
                    }
                }

                "voice_call" -> {
                    PendingTaskManager.clear()
                    val explicitApp = decision.app.trim()
                    val reqCallTool = if (explicitApp.contains("whatsapp", ignoreCase = true)) {
                        DakshTool.WHATSAPP_TOOLS
                    } else {
                        DakshTool.PHONE_CONTACTS_CALLING
                    }
                    if (!isToolEnabled(reqCallTool)) {
                        replyToolDisabled(reqCallTool, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    if (explicitApp.isNotBlank() && !explicitApp.equals("phone", ignoreCase = true) && !explicitApp.equals("dialer", ignoreCase = true)) {
                        handedOffToLoopOrAsync = true
                        val contactHint = decision.contact.ifBlank { decision.phone }.trim()
                        val sayHi = decision.say.ifBlank {
                            "${UserPrefs.getUserTitle(getApplication())}, $explicitApp पर वॉइस कॉल लगा रहा हूँ!"
                        }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                        launchTaskLoopFromViewModel(
                            goal = prompt,
                            initialTargetApp = explicitApp,
                            actionPreview = DakshAction(sayHi, GeminiBrainClient.ACTION_APP_TASK, explicitApp, false),
                            initialDynamicSay = sayHi,
                            fromLiveLoop = fromLiveLoop,
                            lockedActionType = ActiveSessionContext.ACTION_LOCK_VOICE_CALL,
                            reasonOpened = "User requested VOICE_CALL${if (contactHint.isNotBlank()) " to $contactHint" else ""}",
                        )
                    } else {
                        val target = decision.phone.ifBlank { decision.contact }
                        val reply = IntentActionRouter.executeCallFromAi(getApplication(), target, decision.say)
                        _externalAppLaunchEvents.tryEmit(Unit)
                        finishSimpleViewModelReply(
                            DakshAction(reply, GeminiBrainClient.ACTION_CALL, target, false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                    }
                }

                "read_message" -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.WHATSAPP_TOOLS)) {
                        replyToolDisabled(DakshTool.WHATSAPP_TOOLS, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    handedOffToLoopOrAsync = true
                    val targetApp = decision.app.ifBlank {
                        IntentActionRouter.pickBestAppForAction(getApplication(), ActiveSessionContext.ACTION_LOCK_READ_MESSAGE)
                    }
                    val sayHi = decision.say.ifBlank {
                        "${UserPrefs.getUserTitle(getApplication())}, $targetApp खोलकर ताज़ा मैसेज पढ़कर सुना रहा हूँ!"
                    }
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                    launchTaskLoopFromViewModel(
                        goal = prompt,
                        initialTargetApp = targetApp,
                        actionPreview = DakshAction(sayHi, GeminiBrainClient.ACTION_APP_TASK, targetApp, false),
                        initialDynamicSay = sayHi,
                        fromLiveLoop = fromLiveLoop,
                        lockedActionType = ActiveSessionContext.ACTION_LOCK_READ_MESSAGE,
                        reasonOpened = "User requested READ_MESSAGE (read aloud only, never type or reply)",
                    )
                }

                "take_selfie", "take_photo" -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.CAMERA_SELFIE)) {
                        replyToolDisabled(DakshTool.CAMERA_SELFIE, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    val isSelfie = decision.intent == "take_selfie"
                    val actionCode = if (isSelfie) LocalCommandParser.ACTION_TAKE_SELFIE else LocalCommandParser.ACTION_TAKE_PHOTO
                    val previewAction = DakshAction(decision.say, actionCode, if (isSelfie) "FRONT" else "BACK", false)
                    executeLocalCommandResult(
                        localCmd = com.daksh.assistant.actions.LocalCommand(previewAction, shouldMinimize = true),
                        prompt = prompt,
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                    )
                }

                "goal_tool" -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        replyToolDisabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    handedOffToLoopOrAsync = true
                    val title = UserPrefs.getUserTitle(getApplication())
                    val installedApps = IntentActionRouter.listInstalledAppNames(getApplication())
                    val plan = brainClient.planBestToolForGoal(prompt, installedApps)
                    if (plan != null) {
                        val isWeb = plan.toolType != "installed_app"
                        val launchApp = if (isWeb) "chrome" else plan.targetAppOrSite
                        val goalWithPlan = buildString {
                            append(prompt)
                            append(" | Chosen tool: ${plan.targetAppOrSite} (${plan.searchOrUrl})")
                            if (plan.firstStepHint.isNotBlank()) {
                                append(" | First step: ${plan.firstStepHint}")
                            }
                        }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, plan.reasonHi)
                        launchTaskLoopFromViewModel(
                            goal = goalWithPlan,
                            initialTargetApp = launchApp,
                            actionPreview = DakshAction(plan.reasonHi, GeminiBrainClient.ACTION_APP_TASK, launchApp, false),
                            initialDynamicSay = plan.reasonHi,
                            fromLiveLoop = fromLiveLoop,
                            lockedActionType = ActiveSessionContext.ACTION_LOCK_GOAL_TOOL,
                            reasonOpened = "Autonomous planner chose ${plan.targetAppOrSite} for goal: ${prompt.take(60)}",
                        )
                    } else {
                        val fallbackSay = decision.say.ifBlank { "$title, इसके लिए मैं सबसे बढ़िया फ़्री टूल Chrome पर खोज रहा हूँ!" }
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, fallbackSay)
                        launchTaskLoopFromViewModel(
                            goal = prompt,
                            initialTargetApp = "chrome",
                            actionPreview = DakshAction(fallbackSay, GeminiBrainClient.ACTION_CHROME, prompt, false),
                            initialDynamicSay = fallbackSay,
                            fromLiveLoop = fromLiveLoop,
                            lockedActionType = ActiveSessionContext.ACTION_LOCK_GOAL_TOOL,
                            reasonOpened = "Fallback web search to pick a free tool for: ${prompt.take(60)}",
                        )
                    }
                }

                "call", GeminiBrainClient.INTENT_PHONE_CALL -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.PHONE_CONTACTS_CALLING)) {
                        replyToolDisabled(DakshTool.PHONE_CONTACTS_CALLING, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    val target = decision.phone.ifBlank { decision.contact }
                    val reply = IntentActionRouter.executeCallFromAi(getApplication(), target, decision.say)
                    _externalAppLaunchEvents.tryEmit(Unit)
                    finishSimpleViewModelReply(
                        DakshAction(reply, GeminiBrainClient.ACTION_CALL, target, false),
                        speakResponses,
                        fromLiveLoop,
                        false,
                    )
                }

                GeminiBrainClient.INTENT_SHOPPING -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        replyToolDisabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    handedOffToLoopOrAsync = true
                    val targetApp = decision.app.ifBlank { "Meesho" }
                    val cleanQuery = decision.query.trim()
                    val shopGoal = if (cleanQuery.isNotBlank() && !prompt.contains("SEARCH_QUERY:")) {
                        "$prompt | SEARCH_QUERY:$cleanQuery"
                    } else {
                        prompt
                    }
                    val sayHi = decision.say.ifBlank {
                        "${UserPrefs.getUserTitle(getApplication())}, $targetApp खोलकर ${cleanQuery.ifBlank { "सामान" }} देख रहा हूँ!"
                    }
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, sayHi)
                    launchTaskLoopFromViewModel(
                        goal = shopGoal,
                        initialTargetApp = targetApp,
                        actionPreview = DakshAction(sayHi, GeminiBrainClient.ACTION_APP_TASK, targetApp, false),
                        initialDynamicSay = sayHi,
                        fromLiveLoop = fromLiveLoop,
                        lockedActionType = ActiveSessionContext.ACTION_LOCK_SHOPPING,
                        reasonOpened = "Autonomous shopping in $targetApp${if (cleanQuery.isNotBlank()) " for $cleanQuery" else ""}",
                    )
                }

                GeminiBrainClient.INTENT_WEB_SEARCH -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.GOOGLE_LIVE_SEARCH)) {
                        replyToolDisabled(DakshTool.GOOGLE_LIVE_SEARCH, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    streamDetailedChatResponse(
                        prompt = prompt,
                        screenHint = "",
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        enableGoogleSearch = true,
                        forceGoogleSearch = true,
                        preloadedHistory = recentHistory,
                    )
                }

                GeminiBrainClient.INTENT_MAPS -> {
                    PendingTaskManager.clear()
                    val dest = decision.query.trim()
                    val mapReply = IntentActionRouter.executeWithCallback(
                        context = getApplication(),
                        action = DakshAction(
                            replyHi = decision.say,
                            action = GeminiBrainClient.ACTION_MAPS,
                            target = dest,
                            needsConfirm = false,
                        ),
                        userPrompt = prompt,
                    ).reply
                    _externalAppLaunchEvents.tryEmit(Unit)
                    finishSimpleViewModelReply(
                        DakshAction(mapReply, GeminiBrainClient.ACTION_MAPS, dest, false),
                        speakResponses,
                        fromLiveLoop,
                        false,
                    )
                }

                GeminiBrainClient.INTENT_GMAIL -> {
                    PendingTaskManager.clear()
                    val mailReply = IntentActionRouter.handleGmail(getApplication(), decision.query, decision.say)
                    _externalAppLaunchEvents.tryEmit(Unit)
                    finishSimpleViewModelReply(
                        DakshAction(mailReply, LocalCommandParser.ACTION_GMAIL, decision.query, false),
                        speakResponses,
                        fromLiveLoop,
                        false,
                    )
                }

                "chrome_search" -> {
                    PendingTaskManager.clear()
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        replyToolDisabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    val chromeQuery = decision.query.ifBlank { decision.app.ifBlank { prompt } }
                    val knownSiteUrl = IntentActionRouter.resolveKnownWebsiteUrl(chromeQuery)
                        ?: IntentActionRouter.resolveKnownWebsiteUrl(prompt)
                    if (knownSiteUrl != null && IntentActionRouter.isOpenSiteOnlyIntent(prompt)) {
                        val directReply = IntentActionRouter.executeWithCallback(
                            context = getApplication(),
                            action = DakshAction(
                                replyHi = decision.say,
                                action = GeminiBrainClient.ACTION_CHROME,
                                target = knownSiteUrl,
                                needsConfirm = false,
                            ),
                            userPrompt = prompt,
                        ).reply
                        _externalAppLaunchEvents.tryEmit(Unit)
                        finishSimpleViewModelReply(
                            DakshAction(directReply, GeminiBrainClient.ACTION_CHROME, knownSiteUrl, false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                    } else {
                        handedOffToLoopOrAsync = true
                        launchTaskLoopFromViewModel(
                            goal = prompt,
                            initialTargetApp = "chrome",
                            actionPreview = DakshAction(
                                replyHi = decision.say.ifBlank { "${UserPrefs.getUserTitle(getApplication())}, Chrome खोल रहा हूँ।" },
                                action = GeminiBrainClient.ACTION_CHROME,
                                target = chromeQuery,
                                needsConfirm = false,
                            ),
                            initialDynamicSay = decision.say,
                            fromLiveLoop = fromLiveLoop,
                        )
                    }
                }

                "task" -> {
                    PendingTaskManager.clear()
                    val hwCmd = LocalCommandParser.parseHardwareOrSystemOnly(prompt)
                    if (hwCmd != null) {
                        val customized = if (hwCmd.action.action != LocalCommandParser.ACTION_READ_NOTIFICATIONS &&
                            decision.say.isNotBlank()
                        ) {
                            hwCmd.copy(action = hwCmd.action.copy(replyHi = decision.say))
                        } else {
                            hwCmd
                        }
                        executeLocalCommandResult(customized, prompt, speakResponses, fromLiveLoop)
                        return@launch
                    }
                    if (!isToolEnabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE)) {
                        replyToolDisabled(DakshTool.UNIVERSAL_APPS_PLAY_STORE, speakResponses, fromLiveLoop = false)
                        return@launch
                    }
                    handedOffToLoopOrAsync = true
                    launchTaskLoopFromViewModel(
                        goal = prompt,
                        initialTargetApp = decision.app,
                        actionPreview = DakshAction(
                            replyHi = decision.say.ifBlank { "${UserPrefs.getUserTitle(getApplication())}, काम शुरू कर रहा हूँ।" },
                            action = GeminiBrainClient.ACTION_APP_TASK,
                            target = decision.app,
                            needsConfirm = false,
                        ),
                        initialDynamicSay = decision.say,
                        fromLiveLoop = fromLiveLoop,
                    )
                }

                GeminiBrainClient.INTENT_RELATION_CHAT -> {
                    PendingTaskManager.clear()
                    ActiveSessionContext.startAwaitingRelation()
                    val askPrompt = decision.say.ifBlank { LocalCommandParser.RELATION_ASK_PROMPT_HI }
                    finishSimpleViewModelReply(
                        action = DakshAction(askPrompt, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = false,
                    )
                }

                else -> {
                    // "chat": clear pending contact context so greetings & questions never get stuck
                    PendingTaskManager.clear()
                    val hwCmd = LocalCommandParser.parseHardwareOrSystemOnly(prompt)
                    if (hwCmd != null) {
                        val customized = if (hwCmd.action.action != LocalCommandParser.ACTION_READ_NOTIFICATIONS &&
                            decision.say.isNotBlank()
                        ) {
                            hwCmd.copy(action = hwCmd.action.copy(replyHi = decision.say))
                        } else {
                            hwCmd
                        }
                        executeLocalCommandResult(customized, prompt, speakResponses, fromLiveLoop)
                        return@launch
                    }

                    val explicitCmd = LocalCommandParser.parseExplicitAppOrActionFallback(getApplication(), prompt)
                    if (explicitCmd != null) {
                        val reqTool = toolForLocalAction(explicitCmd.action.action)
                        if (reqTool != null && !isToolEnabled(reqTool)) {
                            replyToolDisabled(reqTool, speakResponses, fromLiveLoop = false)
                            return@launch
                        }
                        if (explicitCmd.action.action == GeminiBrainClient.ACTION_APP_TASK && !explicitCmd.action.needsConfirm) {
                            handedOffToLoopOrAsync = true
                            launchTaskLoopFromViewModel(
                                goal = prompt,
                                initialTargetApp = explicitCmd.action.target,
                                actionPreview = explicitCmd.action,
                                initialDynamicSay = explicitCmd.action.replyHi,
                                fromLiveLoop = fromLiveLoop,
                            )
                            return@launch
                        }
                        executeLocalCommandResult(explicitCmd, prompt, speakResponses, fromLiveLoop)
                        return@launch
                    }

                    if (SmartModelRouter.isCasualGreeting(prompt) && decision.say.isNotBlank()) {
                        wakeBurstJob?.cancel()
                        wakeBurstJob = null
                        _uiState.update { it.copy(isWakeBurst = false) }
                        finishSimpleViewModelReply(
                            DakshAction(decision.say, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                            speakResponses,
                            fromLiveLoop,
                            false,
                        )
                        return@launch
                    }

                    // Single-call RPM-saving fast path ONLY when fullReply is genuinely complete (not a 1-line intro ending with ':')
                    if (GeminiBrainClient.looksCompleteDetailedReply(decision.fullReply, prompt)) {
                        wakeBurstJob?.cancel()
                        wakeBurstJob = null
                        val cleanFull = GeminiBrainClient.cleanLatexToUnicode(decision.fullReply)
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, cleanFull)
                        persistChatToRoom(ChatMessage.ROLE_ASSISTANT, cleanFull)
                        _uiState.update {
                            it.copy(
                                isWakeBurst = false,
                                isAskingBrain = false,
                                brainStatus = null,
                                brainAction = DakshAction(cleanFull, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                                voiceError = null,
                            )
                        }
                        if (speakResponses) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 180_000L
                            voiceEngine.speakFinal(cleanFull) {
                                finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                            }
                        } else {
                            finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                        }
                        return@launch
                    }

                    streamDetailedChatResponse(
                        prompt = prompt,
                        screenHint = screenHint,
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        preloadedHistory = recentHistory,
                    )
                }
            }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val errDetail = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Unexpected error"}"
                val spoken = "सर्वर या ऐप एरर आया है, चैट पेज में देखिए।"
                val fullMessage = "$spoken\n[$errDetail]"
                logErrorToHistory("Brain Runtime Error", fullMessage)
                _uiState.update {
                    it.copy(
                        isAskingBrain = false,
                        brainStatus = null,
                        voiceError = fullMessage,
                        brainAction = DakshAction(
                            replyHi = fullMessage,
                            action = GeminiBrainClient.ACTION_REPLY_ONLY,
                            target = "",
                            needsConfirm = false,
                        ),
                    )
                }
                if (speakResponses) {
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                    voiceEngine.speakFinal(spoken) {
                        finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                    }
                } else {
                    FloatingDakshService.forceHideEdgeGlow()
                }
            } finally {
                KeepAwakeController.setActive(getApplication(), TOKEN_VIEWMODEL_BRAIN, false)
                brainAskJob = null
                if (!handedOffToLoopOrAsync && !taskLoop.isRunning()) {
                    FloatingDakshService.forceHideEdgeGlow()
                }
            }
        }
    }

    private fun logErrorToHistory(label: String, detail: String) {
        ConnectionLogStore.append("$label: $detail")
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, detail)
        persistChatToRoom(ChatMessage.ROLE_ASSISTANT, detail)
        val id = taskMemoryStore.startTask(label)
        if (id > 0L) {
            taskMemoryStore.updateStep(
                id = id,
                step = 1,
                lastAction = detail.replace(Regex("\\s+"), " ").take(240),
                status = TaskMemoryStore.STATUS_STOPPED,
            )
        }
    }

    private fun finishSimpleViewModelReply(
        action: DakshAction,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
        handOffToFloatingBubble: Boolean,
    ) {
        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, action.replyHi)
        persistChatToRoom(ChatMessage.ROLE_ASSISTANT, action.replyHi)
        _uiState.update {
            it.copy(
                isAskingBrain = false,
                brainStatus = null,
                brainAction = action,
                voiceError = null,
            )
        }
        if (speakResponses) {
            keepTtsOnStopUntilMs = System.currentTimeMillis() + 5000L
            voiceEngine.speakFinal(action.replyHi) {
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
    }

    private fun runOfflineOrFallbackCommand(
        prompt: String,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
        apiErrorSummary: String? = null,
        apiErrorSpokenHi: String? = null,
    ) {
        val pendingFollowUpResult = IntentActionRouter.tryHandlePendingFollowUp(
            context = getApplication(),
            rawTranscript = prompt,
            onAsyncReply = { asyncReply ->
                taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, asyncReply)
                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, asyncReply)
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
                if (speakResponses && pendingFollowUpResult.reply.isNotBlank()) {
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                    voiceEngine.speakNarration(pendingFollowUpResult.reply)
                }
                return
            }
            finishSimpleViewModelReply(
                DakshAction(pendingFollowUpResult.reply, LocalCommandParser.ACTION_WHATSAPP_MESSAGE, "", false),
                speakResponses,
                fromLiveLoop,
                false,
            )
            return
        }

        val localCmd = LocalCommandParser.parse(prompt)
            ?: LocalCommandParser.parseExplicitAppOrActionFallback(getApplication(), prompt)
        if (localCmd != null) {
            if (!apiErrorSummary.isNullOrBlank()) {
                ConnectionLogStore.append("API fallback -> local command [$apiErrorSummary]")
            }
            executeLocalCommandResult(localCmd, prompt, speakResponses, fromLiveLoop)
            return
        }

        if (!apiErrorSummary.isNullOrBlank()) {
            val spoken = apiErrorSpokenHi ?: "सर्वर एरर आया है, चैट पेज में देखिए।"
            val fullError = "$spoken\n[$apiErrorSummary]"
            logErrorToHistory("API Error", fullError)
            _uiState.update {
                it.copy(
                    isAskingBrain = false,
                    brainStatus = null,
                    voiceError = fullError,
                    brainAction = DakshAction(fullError, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                )
            }
            if (speakResponses) {
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                voiceEngine.speakFinal(spoken) {
                    finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                }
            } else {
                finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
            }
            return
        }

        finishSimpleViewModelReply(
            DakshAction(GeminiBrainClient.OFFLINE_FRIENDLY_REPLY_HI, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
            speakResponses,
            fromLiveLoop,
            false,
        )
    }

    private fun executeLocalCommandResult(
        localCmd: com.daksh.assistant.actions.LocalCommand,
        prompt: String,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
    ) {
        if (localCmd.action.action == LocalCommandParser.ACTION_DISMISS_FOLLOW_UP) {
            isHandlingGlobalKill = true
            try {
                liveLoopRestartJob?.cancel()
                liveLoopRestartJob = null
                consecutiveLiveErrors = 0
                DakshTaskLoop.triggerGlobalKillSwitch(getApplication())
                if (taskLoop.isRunning()) {
                    taskLoop.stopTask()
                }
            } finally {
                isHandlingGlobalKill = false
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
            persistChatToRoom(ChatMessage.ROLE_ASSISTANT, localCmd.action.replyHi)
            if (speakResponses) {
                voiceEngine.speakFinal(localCmd.action.replyHi) {
                    FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
                }
            } else {
                FloatingDakshService.setExternalEdgeGlow(active = false, amplitude = 0f)
            }
            return
        }

        val reqTool = toolForLocalAction(localCmd.action.action)
        if (reqTool != null && !isToolEnabled(reqTool)) {
            replyToolDisabled(reqTool, speakResponses, fromLiveLoop = false)
            return
        }

        if (localCmd.action.action == GeminiBrainClient.ACTION_APP_TASK &&
            !localCmd.action.needsConfirm
        ) {
            launchTaskLoopFromViewModel(
                goal = prompt.ifBlank { localCmd.action.target },
                initialTargetApp = localCmd.action.target,
                actionPreview = localCmd.action,
                initialDynamicSay = localCmd.action.replyHi,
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
                persistChatToRoom(ChatMessage.ROLE_ASSISTANT, asyncReply)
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
            if (speakResponses && execResult.reply.isNotBlank()) {
                keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                voiceEngine.speakNarration(execResult.reply)
            }
            return
        }
        finishSimpleViewModelReply(
            localCmd.action.copy(replyHi = execResult.reply),
            speakResponses,
            fromLiveLoop,
            handOffToFloatingBubble,
        )
    }

    private fun streamReferencePhotoVisionResponse(
        prompt: String,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
    ) {
        val isOnlineWithKey = NetworkUtils.isOnline(getApplication()) && brainClient.hasApiKey()
        if (!isOnlineWithKey) {
            finishSimpleViewModelReply(
                action = DakshAction(
                    "Internet or Gemini API key is required to analyze your saved reference photo.",
                    GeminiBrainClient.ACTION_REPLY_ONLY,
                    "",
                    false,
                ),
                speakResponses = speakResponses,
                fromLiveLoop = fromLiveLoop,
                handOffToFloatingBubble = false,
            )
            return
        }

        _uiState.update {
            it.copy(
                isAskingBrain = true,
                brainStatus = GeminiBrainClient.STATUS_THINKING,
                brainAction = null,
                voiceError = null,
            )
        }
        if (speakResponses) {
            voiceEngine.speakThinkingFillerNow()
        }

        brainAskJob = viewModelScope.launch {
            try {
                val photoBytes = withContext(Dispatchers.IO) {
                    ReferencePhotoManager.getSavedPhotos(getApplication())
                        .take(2)
                        .mapNotNull { file ->
                            runCatching { file.takeIf { it.exists() }?.readBytes() }.getOrNull()
                        }
                }
                if (photoBytes.isEmpty()) {
                    val userTitle = UserPrefs.getUserTitle(getApplication())
                    finishSimpleViewModelReply(
                        action = DakshAction(
                            "No saved reference photo was found on your device, $userTitle. Please add one in Settings → Reference Photo first.",
                            GeminiBrainClient.ACTION_REPLY_ONLY,
                            "",
                            false,
                        ),
                        speakResponses = speakResponses,
                        fromLiveLoop = fromLiveLoop,
                        handOffToFloatingBubble = false,
                    )
                    return@launch
                }

                val recentHistory = loadRoomContextHistoryIo(prompt)
                var hasCodeBlock = false
                var latestCleanPartial = ""
                var streamedSentenceCount = 0
                if (speakResponses) {
                    voiceEngine.beginStreamingSpeech()
                }
                brainClient.askDakshWithReferencePhoto(
                    userText = prompt,
                    jpegBytesList = photoBytes,
                    conversationHistory = recentHistory,
                    onStatus = { status ->
                        _uiState.update { it.copy(brainStatus = status) }
                    },
                    onStreamReply = { partialReply ->
                        val cleanPartial = GeminiBrainClient.cleanLatexToUnicode(partialReply)
                        latestCleanPartial = cleanPartial
                        if (cleanPartial.contains("```")) {
                            hasCodeBlock = true
                        }
                        _uiState.update {
                            it.copy(
                                brainStatus = null,
                                brainAction = DakshAction(
                                    replyHi = cleanPartial,
                                    action = GeminiBrainClient.ACTION_REPLY_ONLY,
                                    target = "",
                                    needsConfirm = false,
                                ),
                            )
                        }
                    },
                    onSentenceChunk = { sentence, _ ->
                        if (speakResponses && !hasCodeBlock && !latestCleanPartial.contains("```")) {
                            streamedSentenceCount += 1
                            wakeBurstJob?.cancel()
                            wakeBurstJob = null
                            _uiState.update { it.copy(isWakeBurst = false) }
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 180_000L
                            voiceEngine.speakStreamSentence(GeminiBrainClient.cleanLatexToUnicode(sentence))
                        } else if (latestCleanPartial.contains("```")) {
                            hasCodeBlock = true
                        }
                    },
                    onErrorNotice = { spokenHi, logDetail ->
                        ConnectionLogStore.append("REF PHOTO notice: $logDetail")
                        if (speakResponses) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakNarration(spokenHi)
                        }
                    },
                    onResult = { action ->
                        val finalReply = GeminiBrainClient.cleanLatexToUnicode(action.replyHi)
                        val containsCodeFence = hasCodeBlock || finalReply.contains("```")
                        taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                        persistChatToRoom(ChatMessage.ROLE_ASSISTANT, finalReply)
                        _uiState.update {
                            it.copy(
                                isAskingBrain = false,
                                brainStatus = null,
                                brainAction = action.copy(replyHi = finalReply),
                            )
                        }
                        if (speakResponses) {
                            if (!containsCodeFence && streamedSentenceCount > 0) {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 180_000L
                                voiceEngine.finishStreamingSpeech {
                                    finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                                }
                            } else {
                                keepTtsOnStopUntilMs = System.currentTimeMillis() + 180_000L
                                voiceEngine.speakFinal(finalReply) {
                                    finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                                }
                            }
                        } else {
                            finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                        }
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val errDetail = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Unexpected error"}"
                val spoken = "सर्वर या ऐप एरर आया है, चैट पेज में देखिए।"
                val fullMessage = "$spoken\n[$errDetail]"
                logErrorToHistory("Reference Photo Error", fullMessage)
                _uiState.update {
                    it.copy(
                        isAskingBrain = false,
                        brainStatus = null,
                        voiceError = fullMessage,
                        brainAction = DakshAction(fullMessage, GeminiBrainClient.ACTION_REPLY_ONLY, "", false),
                    )
                }
                if (speakResponses) {
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                    voiceEngine.speakFinal(spoken) {
                        finishViewModelFollowUp(fromLiveLoop = fromLiveLoop, handOffToFloatingBubble = false)
                    }
                } else {
                    FloatingDakshService.forceHideEdgeGlow()
                }
            } finally {
                brainAskJob = null
                if (!taskLoop.isRunning()) {
                    FloatingDakshService.forceHideEdgeGlow()
                }
            }
        }
    }

    private suspend fun streamDetailedChatResponse(
        prompt: String,
        screenHint: String,
        speakResponses: Boolean,
        fromLiveLoop: Boolean,
        enableGoogleSearch: Boolean = false,
        forceGoogleSearch: Boolean = false,
        preloadedHistory: List<Pair<String, String>>? = null,
        attachment: ChatAttachment? = null,
    ) {
        var streamedSentenceCount = 0
        var hasCodeBlock = false
        var latestCleanPartial = ""
        if (speakResponses && prompt.isNotEmpty()) {
            voiceEngine.beginStreamingSpeech()
        }

        val recentHistory = preloadedHistory ?: loadRoomContextHistoryIo(prompt)

        brainClient.askDaksh(
            userText = prompt,
            screenContextHint = screenHint,
            forceDetailedChat = true,
            enableGoogleSearch = enableGoogleSearch,
            forceGoogleSearch = forceGoogleSearch,
            conversationHistory = recentHistory,
            attachmentBytes = attachment?.bytes,
            attachmentMimeType = attachment?.mimeType,
            onStatus = { status ->
                _uiState.update { it.copy(brainStatus = status) }
            },
            onStreamReply = { partialReply ->
                val cleanPartial = GeminiBrainClient.cleanLatexToUnicode(partialReply)
                latestCleanPartial = cleanPartial
                if (cleanPartial.contains("```")) {
                    hasCodeBlock = true
                }
                _uiState.update {
                    it.copy(
                        brainStatus = null,
                        brainAction = DakshAction(
                            replyHi = cleanPartial,
                            action = GeminiBrainClient.ACTION_REPLY_ONLY,
                            target = "",
                            needsConfirm = false,
                        ),
                    )
                }
            },
            onSentenceChunk = { sentence, _ ->
                // Skip live sentence streaming if a fenced code block starts so we cleanly replace the full block in onResult.
                if (speakResponses && !hasCodeBlock && !latestCleanPartial.contains("```")) {
                    streamedSentenceCount += 1
                    wakeBurstJob?.cancel()
                    wakeBurstJob = null
                    _uiState.update { it.copy(isWakeBurst = false) }
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 180_000L
                    voiceEngine.speakStreamSentence(GeminiBrainClient.cleanLatexToUnicode(sentence))
                } else if (latestCleanPartial.contains("```")) {
                    hasCodeBlock = true
                }
            },
            onErrorNotice = { spokenHi, logDetail ->
                ConnectionLogStore.append("CHAT notice: $logDetail")
                if (speakResponses) {
                    keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                    voiceEngine.speakNarration(spokenHi)
                }
            },
            onResult = { action ->
                val finalErr = brainClient.lastErrorSummary
                if (!finalErr.isNullOrBlank()) {
                    val id = taskMemoryStore.startTask("Chat API Error")
                    if (id > 0L) {
                        taskMemoryStore.updateStep(id, 1, finalErr.take(240), TaskMemoryStore.STATUS_STOPPED)
                    }
                    _uiState.update { it.copy(voiceError = action.replyHi) }
                }
                val shouldMinimizeForExternalApp = !action.needsConfirm && action.action in EXTERNAL_LAUNCH_ACTIONS

                if (action.action == GeminiBrainClient.ACTION_APP_TASK && !action.needsConfirm) {
                    val taskGoal = prompt.ifBlank { action.target }
                    launchTaskLoopFromViewModel(
                        goal = taskGoal,
                        initialTargetApp = action.target,
                        actionPreview = action,
                        initialDynamicSay = action.replyHi,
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
                            persistChatToRoom(ChatMessage.ROLE_ASSISTANT, asyncReply)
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
                        if (speakResponses && execResult.reply.isNotBlank()) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 6000L
                            voiceEngine.speakNarration(execResult.reply)
                        }
                        return@askDaksh
                    }

                    val finalReply = GeminiBrainClient.cleanLatexToUnicode(execResult.reply)
                    val containsCodeFence = hasCodeBlock || finalReply.contains("```")
                    taskMemoryStore.logChat(TaskMemoryStore.ROLE_ASSISTANT, finalReply)
                    persistChatToRoom(ChatMessage.ROLE_ASSISTANT, finalReply)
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
                        if (!containsCodeFence && streamedSentenceCount > 0 && finalReply == GeminiBrainClient.cleanLatexToUnicode(action.replyHi)) {
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 180_000L
                            voiceEngine.finishStreamingSpeech {
                                finishViewModelFollowUp(
                                    fromLiveLoop = fromLiveLoop,
                                    handOffToFloatingBubble = handOffToFloatingBubble,
                                )
                            }
                        } else {
                            // Read the FULL answer aloud sentence-by-sentence via QUEUE_ADD; code blocks are replaced with spoken notice.
                            keepTtsOnStopUntilMs = System.currentTimeMillis() + 180_000L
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
                    persistChatToRoom(ChatMessage.ROLE_ASSISTANT, action.replyHi)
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

    private fun finishViewModelFollowUp(
        fromLiveLoop: Boolean,
        handOffToFloatingBubble: Boolean,
    ) {
        if (isDeviceMediaPlaying()) {
            liveLoopRestartJob?.cancel()
            liveLoopRestartJob = null
            voiceEngine.stopListening()
            _uiState.update { it.copy(isLiveMode = false) }
            FloatingDakshService.forceHideEdgeGlow()
            return
        }
        if (handOffToFloatingBubble && FloatingDakshService.isRunning.value) {
            FloatingDakshService.startFollowUpTurn()
        } else if (fromLiveLoop && _uiState.value.isLiveMode) {
            scheduleNextLiveListen(delayMs = 180L)
        } else {
            FloatingDakshService.forceHideEdgeGlow()
        }
    }

    private fun launchTaskLoopFromViewModel(
        goal: String,
        initialTargetApp: String,
        actionPreview: DakshAction,
        initialDynamicSay: String = "",
        fromLiveLoop: Boolean,
        lockedActionType: String = ActiveSessionContext.ACTION_LOCK_NONE,
        reasonOpened: String = "",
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
                initialDynamicSay = initialDynamicSay,
                lockedActionType = lockedActionType,
                reasonOpened = reasonOpened,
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
            initialDynamicSay = initialDynamicSay,
            lockedActionType = lockedActionType,
            reasonOpened = reasonOpened,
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
            onTaskFinished = { _ ->
                liveLoopRestartJob?.cancel()
                liveLoopRestartJob = null
                voiceEngine.stopListening()
                _uiState.update { it.copy(brainStatus = null, isLiveMode = false) }
                FloatingDakshService.forceHideEdgeGlow()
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
                FloatingDakshService.forceHideEdgeGlow()
                val waitingInline = taskLoop.taskStatus.value == DakshTaskLoop.TaskStatus.BLOCKED_SENSITIVE ||
                    AgentTimelineStore.state.value.runStatus == AgentRunStatus.WAITING_FOR_YOU
                if (waitingInline) {
                    _uiState.update { it.copy(voiceError = null) }
                } else {
                    _uiState.update { it.copy(voiceError = errorMsg) }
                    taskLoop.cancelUserInput()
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
        NotificationRadarService.removeListener(radarMessageListener)
        DakshTaskLoop.unregisterKillListener(globalKillListener)
        notificationAnnouncer.cancel()
        liveLoopRestartJob?.cancel()
        brainAskJob?.cancel()
        taskLoop.stopTask()
        FloatingDakshService.forceHideEdgeGlow()
        geminiLiveManager.release()
        voiceEngine.release()
        taskMemoryStore.close()
    }

    companion object {
        private const val MAX_LIVE_RETRIES = 3
        private const val WAKE_BURST_DURATION_MS = 1000L
        private const val TOKEN_VIEWMODEL_BRAIN = "viewmodel:brain"

        private val EXTERNAL_LAUNCH_ACTIONS = setOf(
            GeminiBrainClient.ACTION_CALL,
            GeminiBrainClient.ACTION_MAPS,
            GeminiBrainClient.ACTION_CHROME,
            GeminiBrainClient.ACTION_APP_TASK,
            GeminiBrainClient.ACTION_CAMERA_VISION,
        )
    }
}
