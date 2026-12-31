package com.daksh.assistant.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.daksh.assistant.agent.AgentTimelineUiState
import com.daksh.assistant.data.DakshTool
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.memory.ChatHistoryEntry
import com.daksh.assistant.memory.TaskLogEntry
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.TextMuted
import com.example.R

enum class DakshTab(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
) {
    HOME(
        labelRes = R.string.nav_home,
        selectedIcon = Icons.Rounded.AutoAwesome,
        unselectedIcon = Icons.Outlined.AutoAwesome,
        testTag = "nav_tab_home",
    ),
    CHAT(
        labelRes = R.string.nav_chat,
        selectedIcon = Icons.Rounded.Forum,
        unselectedIcon = Icons.Outlined.Forum,
        testTag = "nav_tab_chat",
    ),
    AGENT(
        labelRes = R.string.nav_agent,
        selectedIcon = Icons.Rounded.RocketLaunch,
        unselectedIcon = Icons.Outlined.RocketLaunch,
        testTag = "nav_tab_agent",
    ),
    TASKS(
        labelRes = R.string.nav_tasks,
        selectedIcon = Icons.Rounded.History,
        unselectedIcon = Icons.Rounded.History,
        testTag = "nav_tab_tasks",
    ),
    SETTINGS(
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Rounded.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_tab_settings",
    ),
}

@Composable
fun DakshScreen(
    uiState: DakshUiState,
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    personaVoices: Map<String, PersonaVoiceGender> = emptyMap(),
    onSelectPersona: (String) -> Unit = {},
    onSetPersonaVoice: (String, PersonaVoiceGender) -> Unit = { _, _ -> },
    tasks: List<TaskLogEntry>,
    chats: List<ChatHistoryEntry> = emptyList(),
    chatSessions: List<com.daksh.assistant.data.db.ChatSession> = emptyList(),
    activeChatId: String? = null,
    activeSessionMessages: List<com.daksh.assistant.data.db.ChatMessage> = emptyList(),
    pendingScheduledActions: List<com.daksh.assistant.scheduler.ScheduledAction> = emptyList(),
    onCancelScheduledAction: (Long) -> Unit = {},
    onClearChatsClicked: () -> Unit = {},
    onNewChatClicked: () -> Unit = {},
    onSelectChatSession: (String) -> Unit = {},
    onDeleteChatSession: (String) -> Unit = {},
    onToggleLiveMode: () -> Unit,
    onApiKeyChanged: (String) -> Unit,
    onToggleApiKeyVisibility: () -> Unit,
    onModelSelected: (String) -> Unit,
    onSaveClicked: () -> Unit,
    onClearKeyClicked: () -> Unit,
    onTestConnectionClicked: () -> Unit,
    onDismissStatusMessage: () -> Unit,
    onBrainInputChanged: (String) -> Unit,
    onAskDakshClicked: () -> Unit,
    onToggleFillerVoice: (Boolean) -> Unit,
    onSpeakButtonClicked: () -> Unit,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    hasPhoneContactsPermission: Boolean,
    hasCameraPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    isAccessibilityEnabledInSettings: Boolean = false,
    isNotificationListenerEnabled: Boolean = false,
    autoReadNotifications: Boolean = true,
    isOverlayServiceRunning: Boolean,
    recentTaskLog: TaskLogEntry?,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestPhoneContactsPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit = {},
    onToggleAutoReadNotifications: (Boolean) -> Unit = {},
    onTestCameraVision: () -> Unit,
    onStartOverlayService: () -> Unit,
    onStopOverlayService: () -> Unit,
    onStartTaskMode: () -> Unit = {},
    isTaskModeActive: Boolean = false,
    onClearTtsError: () -> Unit = {},
    onToggleCinematicOrbDance: (Boolean) -> Unit = {},
    onUserTitleInputChanged: (String) -> Unit = {},
    onSaveUserTitleClicked: () -> Unit = {},
    onToggleWhatsAppConfirmBeforeSend: (Boolean) -> Unit = {},
    onToggleVoiceBoost: (Boolean) -> Unit = {},
    onToggleHighAccuracyAudio: (Boolean) -> Unit = {},
    onToggleLivePersonaUiMode: (Boolean) -> Unit = {},
    onToggleLiveSessionLogging: (Boolean) -> Unit = {},
    onToggleGeminiLiveAudio: (Boolean) -> Unit = {},
    agentTimelineState: AgentTimelineUiState = AgentTimelineUiState(),
    agentInlineReplyInput: String = "",
    isAgentPromptListening: Boolean = false,
    isAgentReplyListening: Boolean = false,
    onAgentPromptChanged: (String) -> Unit = {},
    onAgentPromptMicClicked: () -> Unit = {},
    onAgentStartClicked: () -> Unit = {},
    onAgentStopClicked: () -> Unit = {},
    onAgentInlineReplyChanged: (String) -> Unit = {},
    onAgentInlineReplyMicClicked: () -> Unit = {},
    onAgentInlineReplySubmitted: () -> Unit = {},
    onAgentQuickConfirmBlocked: () -> Unit = {},
    onChatInputChanged: (String) -> Unit = {},
    onPickChatImageClicked: () -> Unit = {},
    onPickChatDocumentClicked: () -> Unit = {},
    onClearChatAttachmentClicked: () -> Unit = {},
    onChatMicClicked: () -> Unit = {},
    onChatSendClicked: () -> Unit = {},
    replayingChatMessageId: Long? = null,
    onReplayChatMessage: (Long, String) -> Unit = { _, _ -> },
    onToggleTool: (DakshTool, Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    var selectedTab by rememberSaveable { mutableStateOf(DakshTab.HOME) }
    var showPersonaGallery by rememberSaveable { mutableStateOf(false) }
    var openedSettingsFromLive by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    val showLivePersonaScreen = uiState.livePersonaUiModeEnabled && !openedSettingsFromLive && !showPersonaGallery
    val shouldHideFloatingBubble = selectedTab == DakshTab.SETTINGS || showPersonaGallery || showLivePersonaScreen

    LaunchedEffect(uiState.livePersonaUiModeEnabled) {
        if (!uiState.livePersonaUiModeEnabled) {
            openedSettingsFromLive = false
        }
    }

    LaunchedEffect(shouldHideFloatingBubble) {
        FloatingDakshService.setBubbleHiddenForSettings(shouldHideFloatingBubble)
    }

    DisposableEffect(lifecycleOwner, shouldHideFloatingBubble) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    FloatingDakshService.setBubbleHiddenForSettings(shouldHideFloatingBubble)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    FloatingDakshService.setBubbleHiddenForSettings(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            FloatingDakshService.setBubbleHiddenForSettings(false)
        }
    }

    BackHandler(enabled = showPersonaGallery) {
        showPersonaGallery = false
    }

    BackHandler(enabled = uiState.livePersonaUiModeEnabled && openedSettingsFromLive && !showPersonaGallery) {
        openedSettingsFromLive = false
    }

    BackHandler(enabled = !showPersonaGallery && !showLivePersonaScreen && !(uiState.livePersonaUiModeEnabled && openedSettingsFromLive) && selectedTab != DakshTab.HOME) {
        selectedTab = DakshTab.HOME
    }

    if (showPersonaGallery) {
        PersonaGalleryScreen(
            activePersona = activePersona,
            personaVoices = personaVoices,
            cinematicOrbDance = uiState.cinematicOrbDance,
            onSelectPersona = onSelectPersona,
            onSetPersonaVoice = onSetPersonaVoice,
            onBack = { showPersonaGallery = false },
            modifier = modifier,
        )
        return
    }

    if (showLivePersonaScreen) {
        LivePersonaVoiceScreen(
            uiState = uiState,
            activePersona = activePersona,
            onSelectPersona = onSelectPersona,
            onToggleLiveOrSpeak = onToggleLiveMode,
            onStopClicked = {
                if (uiState.isLiveMode || uiState.isListening || uiState.isAskingBrain || uiState.isSpeaking) {
                    onToggleLiveMode()
                }
            },
            onOpenSettings = {
                selectedTab = DakshTab.SETTINGS
                openedSettingsFromLive = true
            },
            modifier = modifier,
        )
        return
    }

    HudBackground(
        modifier = modifier,
        showGrid = selectedTab != DakshTab.HOME,
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                DakshBottomNavBar(
                    selectedTab = selectedTab,
                    onTabSelected = { selectedTab = it },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                        ),
                    )
                    .padding(bottom = innerPadding.calculateBottomPadding()),
            ) {
                Crossfade(
                    targetState = selectedTab,
                    animationSpec = tween(durationMillis = 200),
                    label = "daksh_tab_crossfade",
                ) { tab ->
                    when (tab) {
                        DakshTab.HOME -> HomeTabScreen(
                            uiState = uiState,
                            activePersona = activePersona,
                            isLiveMode = uiState.isLiveMode,
                            isTaskModeActive = isTaskModeActive,
                            orbAmplitude = uiState.orbAmplitude,
                            onMicClicked = onSpeakButtonClicked,
                            onToggleLiveMode = onToggleLiveMode,
                            onTaskModeClicked = onStartTaskMode,
                        )

                        DakshTab.CHAT -> ChatScreen(
                            chats = chats,
                            sessions = chatSessions,
                            activeChatId = activeChatId,
                            sessionMessages = activeSessionMessages,
                            streamingReply = uiState.brainAction?.replyHi,
                            isStreaming = uiState.isAskingBrain,
                            chatInput = uiState.chatInput,
                            pendingAttachment = uiState.pendingChatAttachment,
                            isChatListening = uiState.isChatListening,
                            usageAccessNeeded = uiState.usageAccessNeeded,
                            notificationAccessNeeded = uiState.notificationAccessNeeded,
                            exactAlarmNeeded = uiState.exactAlarmNeeded,
                            activePersona = activePersona,
                            onClearChatsClicked = onClearChatsClicked,
                            onNewChatClicked = onNewChatClicked,
                            onSelectSession = onSelectChatSession,
                            onDeleteSession = onDeleteChatSession,
                            onChatInputChanged = onChatInputChanged,
                            onPickImageClicked = onPickChatImageClicked,
                            onPickDocumentClicked = onPickChatDocumentClicked,
                            onClearAttachmentClicked = onClearChatAttachmentClicked,
                            onChatMicClicked = onChatMicClicked,
                            onChatSendClicked = onChatSendClicked,
                            replayingMessageId = replayingChatMessageId,
                            onReplayMessage = onReplayChatMessage,
                        )

                        DakshTab.AGENT -> AgentScreen(
                            timelineState = agentTimelineState,
                            inlineReplyInput = agentInlineReplyInput,
                            isPromptListening = isAgentPromptListening,
                            isReplyListening = isAgentReplyListening,
                            voiceError = uiState.voiceError,
                            activePersona = activePersona,
                            onPromptChanged = onAgentPromptChanged,
                            onPromptMicClicked = onAgentPromptMicClicked,
                            onStartClicked = onAgentStartClicked,
                            onStopClicked = onAgentStopClicked,
                            onInlineReplyChanged = onAgentInlineReplyChanged,
                            onInlineReplyMicClicked = onAgentInlineReplyMicClicked,
                            onInlineReplySubmit = onAgentInlineReplySubmitted,
                            onQuickConfirmBlocked = onAgentQuickConfirmBlocked,
                        )

                        DakshTab.TASKS -> TasksTabScreen(
                            tasks = tasks,
                            chats = chats,
                            pendingScheduledActions = pendingScheduledActions,
                            onCancelScheduledAction = onCancelScheduledAction,
                        )

                        DakshTab.SETTINGS -> SettingsTabScreen(
                            uiState = uiState,
                            activePersona = activePersona,
                            onOpenPersonaGallery = { showPersonaGallery = true },
                            onApiKeyChanged = onApiKeyChanged,
                            onToggleApiKeyVisibility = onToggleApiKeyVisibility,
                            onModelSelected = onModelSelected,
                            onSaveClicked = onSaveClicked,
                            onClearKeyClicked = onClearKeyClicked,
                            onTestConnectionClicked = onTestConnectionClicked,
                            onDismissStatusMessage = onDismissStatusMessage,
                            onBrainInputChanged = onBrainInputChanged,
                            onAskDakshClicked = onAskDakshClicked,
                            onToggleFillerVoice = onToggleFillerVoice,
                            onSpeakButtonClicked = onSpeakButtonClicked,
                            hasOverlayPermission = hasOverlayPermission,
                            hasNotificationPermission = hasNotificationPermission,
                            hasPhoneContactsPermission = hasPhoneContactsPermission,
                            hasCameraPermission = hasCameraPermission,
                            isAccessibilityEnabled = isAccessibilityEnabled,
                            isAccessibilityEnabledInSettings = isAccessibilityEnabledInSettings,
                            isNotificationListenerEnabled = isNotificationListenerEnabled,
                            autoReadNotifications = autoReadNotifications,
                            isOverlayServiceRunning = isOverlayServiceRunning,
                            recentTaskLog = recentTaskLog,
                            onRequestOverlayPermission = onRequestOverlayPermission,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestPhoneContactsPermission = onRequestPhoneContactsPermission,
                            onRequestCameraPermission = onRequestCameraPermission,
                            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                            onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                            onToggleAutoReadNotifications = onToggleAutoReadNotifications,
                            onTestCameraVision = onTestCameraVision,
                            onStartOverlayService = onStartOverlayService,
                            onStopOverlayService = onStopOverlayService,
                            onClearTtsError = onClearTtsError,
                            onToggleCinematicOrbDance = onToggleCinematicOrbDance,
                            onUserTitleInputChanged = onUserTitleInputChanged,
                            onSaveUserTitleClicked = onSaveUserTitleClicked,
                            onToggleWhatsAppConfirmBeforeSend = onToggleWhatsAppConfirmBeforeSend,
                            onToggleVoiceBoost = onToggleVoiceBoost,
                            onToggleHighAccuracyAudio = onToggleHighAccuracyAudio,
                            onToggleLivePersonaUiMode = { enabled ->
                                onToggleLivePersonaUiMode(enabled)
                                if (enabled) {
                                    openedSettingsFromLive = false
                                }
                            },
                            onToggleLiveSessionLogging = onToggleLiveSessionLogging,
                            onToggleGeminiLiveAudio = onToggleGeminiLiveAudio,
                            onOpenChatHistoryShortcut = {
                                openedSettingsFromLive = true
                                selectedTab = DakshTab.TASKS
                            },
                            onOpenTaskLogsShortcut = {
                                openedSettingsFromLive = true
                                selectedTab = DakshTab.TASKS
                            },
                            onToggleTool = onToggleTool,
                        )
                    }
                }
            }
        }

        // In-app 4-sided flowing edge glow when overlay service is not active
        val showInAppEdgeGlow = !isOverlayServiceRunning &&
            (uiState.isLiveMode || uiState.isListening || uiState.isSpeaking)
        DakshEdgeGlowFrame(
            active = showInAppEdgeGlow,
            amplitude = uiState.orbAmplitude,
            persona = activePersona,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun DakshBottomNavBar(
    selectedTab: DakshTab,
    onTabSelected: (DakshTab) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(PanelSolid.copy(alpha = 0.96f))
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(
            thickness = 1.dp,
            color = EmeraldSubtleBorder,
        )
        NavigationBar(
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            windowInsets = WindowInsets(0),
        ) {
            DakshTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                val label = stringResource(tab.labelRes)
                NavigationBarItem(
                    selected = isSelected,
                    onClick = { onTabSelected(tab) },
                    icon = {
                        Icon(
                            imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                            contentDescription = label,
                        )
                    },
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 10.5.sp,
                                letterSpacing = 0.sp,
                            ),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = EmeraldPrimary,
                        selectedTextColor = EmeraldPrimary,
                        indicatorColor = EmeraldGlowWash,
                        unselectedIconColor = TextMuted,
                        unselectedTextColor = TextMuted,
                    ),
                    modifier = Modifier.testTag(tab.testTag),
                )
            }
        }
    }
}
