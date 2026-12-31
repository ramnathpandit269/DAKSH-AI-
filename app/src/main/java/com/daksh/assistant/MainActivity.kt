package com.daksh.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.daksh.assistant.agent.DakshTaskLoop
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.notifications.NotificationPrefs
import com.daksh.assistant.notifications.NotificationRadarService
import com.daksh.assistant.system.KeepAwakeController
import com.daksh.assistant.ui.DakshScreen
import com.daksh.assistant.ui.DakshViewModel
import com.daksh.assistant.ui.FloatingDakshService
import com.daksh.assistant.ui.theme.DakshTheme
import com.daksh.assistant.ui.theme.VoidBlack
import com.daksh.assistant.vision.CameraVisionHelper
import com.example.R

class MainActivity : ComponentActivity() {

    private val viewModel: DakshViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(VoidBlack.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(VoidBlack.toArgb()),
        )
        setContent {
            DakshTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val activePersona by viewModel.activePersona.collectAsStateWithLifecycle()
                val personaVoices by viewModel.personaVoices.collectAsStateWithLifecycle()
                val isOverlayRunning by FloatingDakshService.isRunning.collectAsStateWithLifecycle()
                val isTaskModeActive by FloatingDakshService.isTaskModeActive.collectAsStateWithLifecycle()
                val liveTaskUpdate by DakshTaskLoop.latestTaskUpdate.collectAsStateWithLifecycle()
                val chatUpdatedSeq by TaskMemoryStore.chatUpdatedSeq.collectAsStateWithLifecycle()
                val agentTimelineState by viewModel.agentTimelineState.collectAsStateWithLifecycle()
                val agentInlineReplyInput by viewModel.agentInlineReplyInput.collectAsStateWithLifecycle()
                val isAgentPromptListening by viewModel.isAgentPromptListening.collectAsStateWithLifecycle()
                val isAgentReplyListening by viewModel.isAgentReplyListening.collectAsStateWithLifecycle()
                val chatSessions by viewModel.chatSessions.collectAsStateWithLifecycle()
                val activeChatId by viewModel.activeChatId.collectAsStateWithLifecycle()
                val activeSessionMessages by viewModel.activeSessionMessages.collectAsStateWithLifecycle()
                val replayingChatMessageId by viewModel.replayingMessageId.collectAsStateWithLifecycle()
                val pendingScheduledActions by viewModel.pendingScheduledActions.collectAsStateWithLifecycle()
                val taskMemoryStore = remember { TaskMemoryStore(applicationContext) }

                var hasOverlayPermission by remember {
                    mutableStateOf(FloatingDakshService.canDrawOverlay(this))
                }
                var hasNotificationPermission by remember {
                    mutableStateOf(checkNotificationPermission())
                }
                var hasPhoneContactsPermission by remember {
                    mutableStateOf(checkPhoneContactsPermission())
                }
                var hasCameraPermission by remember {
                    mutableStateOf(checkCameraPermission())
                }
                val isAccessibilityLive by DakshAccessibilityService.isConnectedFlow.collectAsStateWithLifecycle()
                var isAccessibilityEnabledInSettings by remember {
                    mutableStateOf(DakshAccessibilityService.isEnabledInSettings(this))
                }
                val isAccessibilityEnabled = isAccessibilityLive || DakshAccessibilityService.instance != null
                val keepScreenAwake by KeepAwakeController.isScreenKeepOnFlow.collectAsStateWithLifecycle()
                var isNotificationListenerEnabled by remember {
                    mutableStateOf(
                        NotificationRadarService.isEnabledInSettings(this),
                    )
                }
                var autoReadNotifications by remember {
                    mutableStateOf(NotificationPrefs.isAutoReadEnabled(this))
                }
                var recentTasks by remember {
                    mutableStateOf<List<com.daksh.assistant.memory.TaskLogEntry>>(emptyList())
                }
                var recentChats by remember {
                    mutableStateOf<List<com.daksh.assistant.memory.ChatHistoryEntry>>(emptyList())
                }
                var recentTaskLog by remember {
                    mutableStateOf<com.daksh.assistant.memory.TaskLogEntry?>(null)
                }
                var startServiceAfterMicGrant by remember { mutableStateOf(false) }
                var startLiveAfterMicGrant by remember { mutableStateOf(false) }
                var startTaskModeAfterMicGrant by remember { mutableStateOf(false) }
                var startAgentPromptMicAfterGrant by remember { mutableStateOf(false) }
                var startAgentReplyMicAfterGrant by remember { mutableStateOf(false) }
                var startChatMicAfterGrant by remember { mutableStateOf(false) }
                var launchVisionAfterCameraGrant by remember { mutableStateOf(false) }

                val handleAttachmentUri: (Uri) -> Unit = { uri ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        val maxBytes = 4 * 1024 * 1024
                        val attachment = runCatching {
                            val mime = contentResolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                            var displayName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "attachment" } ?: "attachment"
                            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                                if (c.moveToFirst()) {
                                    val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                    if (col >= 0) {
                                        val queried = c.getString(col)
                                        if (!queried.isNullOrBlank()) displayName = queried
                                    }
                                }
                            }
                            val bytes = contentResolver.openInputStream(uri)?.use { stream ->
                                val out = java.io.ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    val n = stream.read(buf)
                                    if (n <= 0) break
                                    total += n
                                    if (total > maxBytes) {
                                        throw IllegalStateException("FILE_TOO_LARGE")
                                    }
                                    out.write(buf, 0, n)
                                }
                                out.toByteArray()
                            } ?: throw IllegalStateException("UNREADABLE")
                            com.daksh.assistant.ui.ChatAttachment(
                                displayName = displayName,
                                mimeType = mime,
                                bytes = bytes,
                                isImage = mime.startsWith("image/", ignoreCase = true),
                            )
                        }
                        withContext(Dispatchers.Main) {
                            attachment.onSuccess { viewModel.onChatAttachmentSelected(it) }
                            attachment.onFailure { err ->
                                val msg = if (err.message == "FILE_TOO_LARGE") {
                                    "फ़ाइल 4 MB से बड़ी है — कृपया छोटी फ़ाइल चुनें।"
                                } else {
                                    "फ़ाइल पढ़ी नहीं जा सकी।"
                                }
                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }

                val chatImagePicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickVisualMedia(),
                ) { uri ->
                    if (uri != null) handleAttachmentUri(uri)
                }

                val chatDocumentPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument(),
                ) { uri ->
                    if (uri != null) handleAttachmentUri(uri)
                }

                LaunchedEffect(Unit) {
                    viewModel.externalAppLaunchEvents.collect {
                        moveTaskToBack(true)
                    }
                }

                LaunchedEffect(liveTaskUpdate) {
                    if (liveTaskUpdate != null) {
                        val updatedList = withContext(Dispatchers.IO) {
                            runCatching { taskMemoryStore.getRecentTasks(limit = 20) }.getOrDefault(emptyList())
                        }
                        recentTasks = updatedList
                        recentTaskLog = liveTaskUpdate
                    }
                }

                LaunchedEffect(chatUpdatedSeq) {
                    recentChats = withContext(Dispatchers.IO) {
                        runCatching { taskMemoryStore.getRecentChats(limit = 80) }.getOrDefault(emptyList())
                    }
                }

                LaunchedEffect(keepScreenAwake) {
                    KeepAwakeController.applyWindowKeepScreenOn(this@MainActivity.window, keepScreenAwake)
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> {
                                KeepAwakeController.applyWindowKeepScreenOn(
                                    this@MainActivity.window,
                                    KeepAwakeController.isScreenKeepOnFlow.value,
                                )
                                viewModel.setAppForeground(true)
                                viewModel.checkAutoNewChatAfterIdle()
                                viewModel.refreshUsageAccessStatus()
                                viewModel.refreshScheduledActions()
                                hasOverlayPermission = FloatingDakshService.canDrawOverlay(this@MainActivity)
                                hasNotificationPermission = checkNotificationPermission()
                                hasPhoneContactsPermission = checkPhoneContactsPermission()
                                hasCameraPermission = checkCameraPermission()
                                isAccessibilityEnabledInSettings = DakshAccessibilityService.isEnabledInSettings(this@MainActivity)
                                isNotificationListenerEnabled = NotificationRadarService.isEnabledInSettings(this@MainActivity)
                                autoReadNotifications = NotificationPrefs.isAutoReadEnabled(this@MainActivity)
                                lifecycleScope.launch(Dispatchers.IO) {
                                    runCatching { taskMemoryStore.clearStalePausedConfirmTasks() }
                                    val updatedList = runCatching { taskMemoryStore.getRecentTasks(limit = 20) }.getOrDefault(emptyList())
                                    val updatedChats = runCatching { taskMemoryStore.getRecentChats(limit = 80) }.getOrDefault(emptyList())
                                    val lastTask = runCatching { taskMemoryStore.getLastActiveTask() }.getOrNull()
                                        ?: updatedList.firstOrNull()
                                    withContext(Dispatchers.Main) {
                                        recentTasks = updatedList
                                        recentChats = updatedChats
                                        recentTaskLog = lastTask
                                    }
                                }
                            }

                            Lifecycle.Event.ON_PAUSE -> {
                                KeepAwakeController.applyWindowKeepScreenOn(this@MainActivity.window, false)
                                viewModel.setAppForeground(false)
                            }

                            Lifecycle.Event.ON_STOP -> {
                                KeepAwakeController.applyWindowKeepScreenOn(this@MainActivity.window, false)
                                UserPrefs.recordAppBackgroundTimestamp(this@MainActivity)
                            }

                            else -> Unit
                        }
                    }
                    val screenOffReceiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                                UserPrefs.recordAppBackgroundTimestamp(this@MainActivity)
                            }
                        }
                    }
                    runCatching {
                        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        runCatching { unregisterReceiver(screenOffReceiver) }
                        KeepAwakeController.applyWindowKeepScreenOn(this@MainActivity.window, false)
                        viewModel.setAppForeground(false)
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                val displayedTaskLog = liveTaskUpdate ?: recentTaskLog

                val micPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { isGranted ->
                    if (isGranted) {
                        when {
                            startTaskModeAfterMicGrant -> {
                                startTaskModeAfterMicGrant = false
                                if (FloatingDakshService.canDrawOverlay(this)) {
                                    if (uiState.isLiveMode) viewModel.stopLiveMode()
                                    FloatingDakshService.startInteractiveTaskMode(this)
                                    moveTaskToBack(true)
                                } else {
                                    openOverlaySettings()
                                }
                            }
                            startServiceAfterMicGrant -> {
                                startServiceAfterMicGrant = false
                                if (FloatingDakshService.canDrawOverlay(this)) {
                                    FloatingDakshService.start(this)
                                } else {
                                    openOverlaySettings()
                                }
                            }
                            startLiveAfterMicGrant -> {
                                startLiveAfterMicGrant = false
                                viewModel.startLiveMode()
                            }
                            startAgentPromptMicAfterGrant -> {
                                startAgentPromptMicAfterGrant = false
                                viewModel.onAgentPromptMicClicked()
                            }
                            startAgentReplyMicAfterGrant -> {
                                startAgentReplyMicAfterGrant = false
                                viewModel.onAgentInlineReplyMicClicked()
                            }
                            startChatMicAfterGrant -> {
                                startChatMicAfterGrant = false
                                viewModel.onChatMicClicked()
                            }
                            else -> {
                                viewModel.onSpeakButtonClicked()
                            }
                        }
                    } else {
                        startTaskModeAfterMicGrant = false
                        startServiceAfterMicGrant = false
                        startLiveAfterMicGrant = false
                        startAgentPromptMicAfterGrant = false
                        startAgentReplyMicAfterGrant = false
                        startChatMicAfterGrant = false
                        viewModel.onMicPermissionDenied()
                    }
                }

                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { isGranted ->
                    hasNotificationPermission = isGranted
                }

                val phoneContactsPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { grants ->
                    val callGranted = grants[Manifest.permission.CALL_PHONE] == true
                    val contactsGranted = grants[Manifest.permission.READ_CONTACTS] == true
                    hasPhoneContactsPermission = callGranted && contactsGranted
                }

                val cameraPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { isGranted ->
                    hasCameraPermission = isGranted
                    if (isGranted && launchVisionAfterCameraGrant) {
                        launchVisionAfterCameraGrant = false
                        CameraVisionHelper.launchCapture(
                            context = this,
                            lens = CameraVisionHelper.LENS_BACK,
                            prompt = getString(R.string.default_vision_prompt),
                        )
                    } else {
                        launchVisionAfterCameraGrant = false
                        if (!isGranted) {
                            Toast.makeText(
                                this,
                                getString(R.string.camera_permission_required_msg, UserPrefs.getUserTitle(this)),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }

                DakshScreen(
                    uiState = uiState,
                    activePersona = activePersona,
                    personaVoices = personaVoices,
                    onSelectPersona = viewModel::onSelectPersona,
                    onSetPersonaVoice = viewModel::onSetPersonaVoice,
                    tasks = recentTasks,
                    chats = recentChats,
                    chatSessions = chatSessions,
                    activeChatId = activeChatId,
                    activeSessionMessages = activeSessionMessages,
                    pendingScheduledActions = pendingScheduledActions,
                    onCancelScheduledAction = viewModel::cancelScheduledAction,
                    onClearChatsClicked = {
                        viewModel.onClearActiveChatMessages()
                        recentChats = emptyList()
                    },
                    onNewChatClicked = viewModel::onNewChatClicked,
                    onSelectChatSession = viewModel::onSelectChatSession,
                    onDeleteChatSession = viewModel::onDeleteChatSession,
                    onToggleLiveMode = {
                        if (uiState.isLiveMode || hasMicPermission()) {
                            viewModel.onToggleLiveMode()
                        } else {
                            startServiceAfterMicGrant = false
                            startLiveAfterMicGrant = true
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onApiKeyChanged = viewModel::onApiKeyChanged,
                    onToggleApiKeyVisibility = viewModel::onToggleApiKeyVisibility,
                    onModelSelected = viewModel::onModelSelected,
                    onSaveClicked = viewModel::onSaveClicked,
                    onClearKeyClicked = viewModel::onClearKeyClicked,
                    onTestConnectionClicked = viewModel::onTestConnectionClicked,
                    onDismissStatusMessage = viewModel::onDismissStatusMessage,
                    onBrainInputChanged = viewModel::onBrainInputChanged,
                    onAskDakshClicked = viewModel::onAskDakshClicked,
                    onToggleFillerVoice = viewModel::onToggleFillerVoice,
                    onSpeakButtonClicked = {
                        val granted = hasMicPermission()
                        if (granted || uiState.isListening || uiState.isLiveMode) {
                            viewModel.onSpeakButtonClicked()
                        } else {
                            startServiceAfterMicGrant = false
                            startLiveAfterMicGrant = false
                            startTaskModeAfterMicGrant = false
                            startAgentPromptMicAfterGrant = false
                            startAgentReplyMicAfterGrant = false
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    hasOverlayPermission = hasOverlayPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    hasPhoneContactsPermission = hasPhoneContactsPermission,
                    hasCameraPermission = hasCameraPermission,
                    isAccessibilityEnabled = isAccessibilityEnabled,
                    isAccessibilityEnabledInSettings = isAccessibilityEnabledInSettings,
                    isNotificationListenerEnabled = isNotificationListenerEnabled,
                    autoReadNotifications = autoReadNotifications,
                    isOverlayServiceRunning = isOverlayRunning,
                    recentTaskLog = displayedTaskLog,
                    onRequestOverlayPermission = { openOverlaySettings() },
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            hasNotificationPermission = true
                        }
                    },
                    onRequestPhoneContactsPermission = {
                        phoneContactsPermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.CALL_PHONE,
                                Manifest.permission.READ_CONTACTS,
                            ),
                        )
                    },
                    onRequestCameraPermission = {
                        launchVisionAfterCameraGrant = false
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onOpenAccessibilitySettings = { openAccessibilitySettings() },
                    onOpenNotificationListenerSettings = { openNotificationListenerSettings() },
                    onToggleAutoReadNotifications = { enabled ->
                        NotificationPrefs.setAutoReadEnabled(this, enabled)
                        autoReadNotifications = enabled
                    },
                    onTestCameraVision = {
                        if (checkCameraPermission()) {
                            CameraVisionHelper.launchCapture(
                                context = this,
                                lens = CameraVisionHelper.LENS_BACK,
                                prompt = getString(R.string.default_vision_prompt),
                            )
                        } else {
                            launchVisionAfterCameraGrant = true
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    onStartOverlayService = {
                        if (!FloatingDakshService.canDrawOverlay(this)) {
                            Toast.makeText(
                                this,
                                getString(R.string.overlay_permission_required_msg, UserPrefs.getUserTitle(this)),
                                Toast.LENGTH_SHORT,
                            ).show()
                            openOverlaySettings()
                        } else if (!hasMicPermission()) {
                            startServiceAfterMicGrant = true
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            FloatingDakshService.start(this)
                        }
                    },
                    onStopOverlayService = {
                        FloatingDakshService.stop(this)
                    },
                    onStartTaskMode = {
                        if (!FloatingDakshService.canDrawOverlay(this)) {
                            Toast.makeText(
                                this,
                                getString(R.string.overlay_permission_required_msg, UserPrefs.getUserTitle(this)),
                                Toast.LENGTH_SHORT,
                            ).show()
                            openOverlaySettings()
                        } else if (!hasMicPermission()) {
                            startTaskModeAfterMicGrant = true
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            if (uiState.isLiveMode) {
                                viewModel.stopLiveMode()
                            }
                            FloatingDakshService.startInteractiveTaskMode(this)
                            moveTaskToBack(true)
                        }
                    },
                    isTaskModeActive = isTaskModeActive,
                    onClearTtsError = viewModel::onClearTtsError,
                    onToggleCinematicOrbDance = viewModel::onToggleCinematicOrbDance,
                    onUserTitleInputChanged = viewModel::onUserTitleInputChanged,
                    onSaveUserTitleClicked = viewModel::onSaveUserTitleClicked,
                    onToggleWhatsAppConfirmBeforeSend = viewModel::onToggleWhatsAppConfirmBeforeSend,
                    onToggleVoiceBoost = viewModel::onToggleVoiceBoost,
                    onToggleHighAccuracyAudio = viewModel::onToggleHighAccuracyAudio,
                    onToggleLivePersonaUiMode = viewModel::onToggleLivePersonaUiMode,
                    onToggleLiveSessionLogging = viewModel::onToggleLiveSessionLogging,
                    onToggleGeminiLiveAudio = viewModel::onToggleGeminiLiveAudio,
                    agentTimelineState = agentTimelineState,
                    agentInlineReplyInput = agentInlineReplyInput,
                    isAgentPromptListening = isAgentPromptListening,
                    isAgentReplyListening = isAgentReplyListening,
                    onAgentPromptChanged = viewModel::onAgentPromptChanged,
                    onAgentPromptMicClicked = {
                        if (hasMicPermission() || isAgentPromptListening) {
                            viewModel.onAgentPromptMicClicked()
                        } else {
                            startServiceAfterMicGrant = false
                            startLiveAfterMicGrant = false
                            startTaskModeAfterMicGrant = false
                            startAgentReplyMicAfterGrant = false
                            startAgentPromptMicAfterGrant = true
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onAgentStartClicked = viewModel::onAgentStartClicked,
                    onAgentStopClicked = viewModel::onAgentStopClicked,
                    onAgentInlineReplyChanged = viewModel::onAgentInlineReplyChanged,
                    onAgentInlineReplyMicClicked = {
                        if (hasMicPermission() || isAgentReplyListening) {
                            viewModel.onAgentInlineReplyMicClicked()
                        } else {
                            startServiceAfterMicGrant = false
                            startLiveAfterMicGrant = false
                            startTaskModeAfterMicGrant = false
                            startAgentPromptMicAfterGrant = false
                            startAgentReplyMicAfterGrant = true
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onAgentInlineReplySubmitted = viewModel::onAgentInlineReplySubmitted,
                    onAgentQuickConfirmBlocked = viewModel::onAgentQuickConfirmBlocked,
                    onChatInputChanged = viewModel::onChatInputChanged,
                    onPickChatImageClicked = {
                        chatImagePicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    onPickChatDocumentClicked = {
                        chatDocumentPicker.launch(arrayOf("image/*", "application/pdf", "text/*"))
                    },
                    onClearChatAttachmentClicked = viewModel::onClearChatAttachment,
                    onChatMicClicked = {
                        if (hasMicPermission() || uiState.isChatListening) {
                            viewModel.onChatMicClicked()
                        } else {
                            startServiceAfterMicGrant = false
                            startLiveAfterMicGrant = false
                            startTaskModeAfterMicGrant = false
                            startAgentPromptMicAfterGrant = false
                            startAgentReplyMicAfterGrant = false
                            startChatMicAfterGrant = true
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onChatSendClicked = viewModel::onChatSendClicked,
                    replayingChatMessageId = replayingChatMessageId,
                    onReplayChatMessage = viewModel::onReplayChatMessageClicked,
                    onToggleTool = viewModel::onToggleTool,
                )
            }
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    private fun checkNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    private fun checkPhoneContactsPermission(): Boolean {
        val callGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED
        val contactsGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        return callGranted && contactsGranted
    }

    private fun checkCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        startActivity(intent)
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "${UserPrefs.getUserTitle(this)}, Accessibility सेटिंग्स नहीं खुल सकीं।",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun openNotificationListenerSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "${UserPrefs.getUserTitle(this)}, Notification Access सेटिंग्स नहीं खुल सकीं।",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.onStopVoice()
    }
}
