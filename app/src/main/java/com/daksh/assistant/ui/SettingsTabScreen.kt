package com.daksh.assistant.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.daksh.assistant.calltimer.CallTimerPrefs
import com.daksh.assistant.data.MediaApiPrefs
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.media.ReferencePhotoManager
import com.daksh.assistant.memory.AutoMemoryManager
import com.daksh.assistant.voice.ElevenLabsVoiceClient
import com.daksh.assistant.voice.GeminiTtsClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalEmerald
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.ConnectionLogStore
import com.daksh.assistant.data.ConnectionResult
import com.daksh.assistant.data.DakshTool
import com.daksh.assistant.data.GeminiModels
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.ToolsConfig
import com.daksh.assistant.memory.TaskLogEntry
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.notifications.NotificationPrefs
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.DangerWash
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TealCyan
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R

@Composable
fun SettingsTabScreen(
    uiState: DakshUiState,
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    onOpenPersonaGallery: () -> Unit = {},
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
    onOpenChatHistoryShortcut: () -> Unit = {},
    onOpenTaskLogsShortcut: () -> Unit = {},
    onToggleTool: (DakshTool, Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var currentSubPage by rememberSaveable { mutableStateOf(SettingsSubPage.MENU) }
    var toolsSearchQuery by rememberSaveable { mutableStateOf("") }
    val managedKeys by ApiKeyManager.keysFlow.collectAsStateWithLifecycle()
    val nativeVoiceEnabled by GeminiTtsClient.nativeVoiceEnabledFlow.collectAsStateWithLifecycle()
    val expressiveModeEnabled by GeminiTtsClient.expressiveModeEnabledFlow.collectAsStateWithLifecycle()
    val elevenLabsEnabled by ElevenLabsVoiceClient.enabledFlow.collectAsStateWithLifecycle()
    val imagenEnabled by MediaApiPrefs.imagenEnabledFlow.collectAsStateWithLifecycle()
    val veoEnabled by MediaApiPrefs.veoEnabledFlow.collectAsStateWithLifecycle()
    val appPolicies by NotificationPrefs.appPoliciesFlow.collectAsStateWithLifecycle()
    val pendingCallTimers by CallTimerPrefs.pendingTimersFlow.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        ElevenLabsVoiceClient.initPrefs(context)
        MediaApiPrefs.init(context)
        NotificationPrefs.refreshAllAppPolicies(context)
        CallTimerPrefs.refreshAll(context)
        UserPrefs.init(context)
    }
    val geminiKeyCount = remember(managedKeys) {
        managedKeys.count { it.provider == ApiProvider.GEMINI && it.isEnabled }
    }
    val elevenKeyCount = remember(managedKeys) {
        managedKeys.count { it.provider == ApiProvider.ELEVENLABS && it.isEnabled }
    }
    val enabledToolsCount = remember(uiState.toolsConfig) {
        DakshTool.entries.count { uiState.toolsConfig.isEnabled(it) }
    }
    val activeNotifAppsCount = remember(appPolicies) {
        appPolicies.values.count { it.anyEnabled }
    }
    val grantedPermsCount = remember(
        hasOverlayPermission,
        isAccessibilityEnabled,
        hasNotificationPermission,
        hasPhoneContactsPermission,
        hasCameraPermission,
    ) {
        listOf(
            hasOverlayPermission,
            isAccessibilityEnabled,
            hasNotificationPermission,
            hasPhoneContactsPermission,
            hasCameraPermission,
        ).count { it }
    }
    val accent = Color(activePersona.primaryColorHex)

    BackHandler(enabled = currentSubPage != SettingsSubPage.MENU) {
        focusManager.clearFocus()
        currentSubPage = SettingsSubPage.MENU
    }

    Crossfade(
        targetState = currentSubPage,
        animationSpec = tween(durationMillis = 180),
        label = "settings_subpage_crossfade",
    ) { page ->
        val scrollState = rememberScrollState()
        Box(
            modifier = modifier
                .fillMaxSize()
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 580.dp)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (page) {
                    SettingsSubPage.MENU -> {
                        SettingsHeaderRow(
                            reactorState = uiState.reactorState,
                            selectedModel = uiState.selectedModel,
                        )

                        LivePersonaModeSettingsCard(
                            liveUiEnabled = uiState.livePersonaUiModeEnabled,
                            sessionLoggingEnabled = uiState.liveSessionLoggingEnabled,
                            useGeminiLiveAudio = uiState.useGeminiLiveAudio,
                            hasGeminiKey = geminiKeyCount > 0 || uiState.hasSavedKey,
                            activePersona = activePersona,
                            onToggleLiveUiMode = onToggleLivePersonaUiMode,
                            onToggleSessionLogging = onToggleLiveSessionLogging,
                            onToggleGeminiLiveAudio = onToggleGeminiLiveAudio,
                            onOpenChatHistory = onOpenChatHistoryShortcut,
                            onOpenTaskLogs = onOpenTaskLogsShortcut,
                        )

                        AutoNewChatSettingsCard(
                            accentColor = EmeraldPrimary,
                        )

                        SettingsMenuCard(
                            icon = Icons.Outlined.Key,
                            title = "API की व मॉडल",
                            subtitle = "मल्टी-API की ऑटो-रोटेशन, मॉडल चयन, कनेक्शन लॉग और टेस्ट",
                            badgeText = if (geminiKeyCount > 0) "$geminiKeyCount KEY" else if (uiState.hasSavedKey) "1 KEY" else "ADD",
                            badgeColor = if (geminiKeyCount > 0 || uiState.hasSavedKey) SignalEmerald else SignalAmber,
                            accentColor = EmeraldPrimary,
                            testTag = "settings_menu_api_keys",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.API_KEYS_MODEL
                            },
                        )

                        SettingsMenuCard(
                            icon = Icons.Rounded.VolumeUp,
                            title = "Voice Provider",
                            subtitle = "ElevenLabs, Gemini TTS & Offline Fallback",
                            badgeText = when {
                                elevenLabsEnabled && elevenKeyCount > 0 -> "ELEVENLABS"
                                nativeVoiceEnabled && expressiveModeEnabled -> "EXPRESSIVE"
                                nativeVoiceEnabled -> "GEMINI TTS"
                                else -> "OFFLINE"
                            },
                            badgeColor = when {
                                elevenLabsEnabled && elevenKeyCount > 0 -> SignalEmerald
                                nativeVoiceEnabled && expressiveModeEnabled -> SignalAmber
                                nativeVoiceEnabled -> SignalEmerald
                                else -> TextSecondary
                            },
                            accentColor = TealCyan,
                            testTag = "settings_menu_voice_provider",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.VOICE_PROVIDER
                            },
                        )

                        SettingsMenuCard(
                            icon = Icons.Rounded.Palette,
                            title = "Photo & Video API",
                            subtitle = "Optional Imagen & Veo keys and models",
                            badgeText = when {
                                imagenEnabled && veoEnabled -> "BOTH ON"
                                imagenEnabled -> "IMAGEN ON"
                                veoEnabled -> "VEO ON"
                                else -> "OPTIONAL"
                            },
                            badgeColor = if (imagenEnabled || veoEnabled) SignalEmerald else TextSecondary,
                            accentColor = NeonMint,
                            testTag = "settings_menu_media_api",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MEDIA_GENERATION_API
                            },
                        )

                        SettingsMenuCard(
                            icon = Icons.Rounded.AutoAwesome,
                            title = "फ्लोटिंग बबल व अवतार",
                            subtitle = "6–7 अवतार/बबल स्टाइल, HUD एनिमेशन, Voice Boost और आपका नाम",
                            badgeText = activePersona.hindiName,
                            badgeColor = accent,
                            accentColor = accent,
                            testTag = "settings_menu_bubble_avatar",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.BUBBLE_AVATAR
                            },
                        )

                        SettingsMenuCard(
                            icon = Icons.Rounded.Extension,
                            title = "टूल्स व प्लगइन्स",
                            subtitle = "Google Search, YouTube, WhatsApp, Calling, Camera, Apps सर्च व टॉगल",
                            badgeText = "$enabledToolsCount/${DakshTool.entries.size} ON",
                            badgeColor = SignalEmerald,
                            accentColor = NeonMint,
                            testTag = "settings_menu_tools",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.TOOLS_PLUGINS
                            },
                        )

                        SettingsMenuCard(
                            icon = Icons.Rounded.NotificationsNone,
                            title = "नोटिफिकेशन व ऑटो-रिप्लाई",
                            subtitle = "WhatsApp, Business, Instagram, Messenger, Telegram व SMS (पढ़ें / पूछें / ऑटो-रिप्लाई)",
                            badgeText = "$activeNotifAppsCount/${appPolicies.size.coerceAtLeast(6)} ON",
                            badgeColor = if (activeNotifAppsCount > 0 && isNotificationListenerEnabled) SignalEmerald else SignalAmber,
                            accentColor = EmeraldPrimary,
                            testTag = "settings_menu_notification_auto_reply",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.NOTIFICATION_AUTO_REPLY
                            },
                        )

                        SettingsMenuCard(
                            icon = Icons.Rounded.Alarm,
                            title = "Call-Back & Timer Settings",
                            subtitle = "कॉल-बैक डिटेक्शन, 'थोड़ी देर में' डिफ़ॉल्ट, Auto-Dial / Alert Only व सक्रिय टाइमर",
                            badgeText = if (pendingCallTimers.isNotEmpty()) "${pendingCallTimers.size} ACTIVE" else "TIMER",
                            badgeColor = if (pendingCallTimers.isNotEmpty()) SignalAmber else SignalEmerald,
                            accentColor = SignalAmber,
                            testTag = "settings_menu_call_back_timer",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.CALL_BACK_TIMER
                            },
                        )

                        SettingsMenuCard(
                            icon = Icons.Rounded.Shield,
                            title = "परमिशन व एक्सेसिबिलिटी",
                            subtitle = "Overlay, Accessibility, Notifications, Mic, Contacts, Camera और Confirm Before Send",
                            badgeText = "$grantedPermsCount/5 ON",
                            badgeColor = if (grantedPermsCount >= 4) SignalEmerald else SignalAmber,
                            accentColor = if (isAccessibilityEnabled) SignalEmerald else SignalAmber,
                            testTag = "settings_menu_permissions",
                            onClick = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.PERMISSIONS_ACCESSIBILITY
                            },
                        )
                    }

                    SettingsSubPage.API_KEYS_MODEL -> {
                        SettingsSubPageTopBar(
                            title = "API की व मॉडल",
                            subtitle = "मल्टी-की ऑटो-रोटेशन, मॉडल चयन और कनेक्शन लॉग",
                            accentColor = EmeraldPrimary,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        MultiGeminiKeyManagerPanel(accentColor = EmeraldPrimary)

                        ApiConfigPanel(
                            uiState = uiState,
                            onApiKeyChanged = onApiKeyChanged,
                            onToggleApiKeyVisibility = onToggleApiKeyVisibility,
                            onModelSelected = onModelSelected,
                            onSaveClicked = {
                                focusManager.clearFocus()
                                onSaveClicked()
                            },
                            onClearKeyClicked = {
                                focusManager.clearFocus()
                                onClearKeyClicked()
                            },
                            onTestConnectionClicked = {
                                focusManager.clearFocus()
                                onTestConnectionClicked()
                            },
                        )

                        AnimatedVisibility(
                            visible = uiState.statusMessage != null,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically(),
                        ) {
                            StatusBanner(
                                message = uiState.statusMessage.orEmpty(),
                                isEncrypted = uiState.isEncryptedStorage,
                                onDismiss = onDismissStatusMessage,
                            )
                        }

                        ConnectionLogPanel(
                            isTesting = uiState.isTesting,
                            connectionResult = uiState.connectionResult,
                        )

                        BrainTestPanel(
                            brainInput = uiState.brainInput,
                            brainStatus = uiState.brainStatus,
                            isAskingBrain = uiState.isAskingBrain,
                            brainAction = uiState.brainAction,
                            isFillerVoiceEnabled = uiState.isFillerVoiceEnabled,
                            isListening = uiState.isListening,
                            voiceError = uiState.voiceError,
                            ttsError = uiState.ttsError,
                            onClearTtsError = onClearTtsError,
                            onBrainInputChanged = onBrainInputChanged,
                            onAskDakshClicked = {
                                focusManager.clearFocus()
                                onAskDakshClicked()
                            },
                            onToggleFillerVoice = onToggleFillerVoice,
                            onSpeakButtonClicked = {
                                focusManager.clearFocus()
                                onSpeakButtonClicked()
                            },
                        )
                    }

                    SettingsSubPage.VOICE_PROVIDER -> {
                        SettingsSubPageTopBar(
                            title = "Voice Provider",
                            subtitle = "ElevenLabs → Gemini → Offline TTS",
                            accentColor = TealCyan,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        VoiceProviderSettingsPanel(accentColor = TealCyan)
                    }

                    SettingsSubPage.MEDIA_GENERATION_API -> {
                        SettingsSubPageTopBar(
                            title = "Photo & Video API",
                            subtitle = "Optional Imagen & Veo keys and models",
                            accentColor = NeonMint,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        MediaApiSettingsPanel(accentColor = NeonMint)
                    }

                    SettingsSubPage.BUBBLE_AVATAR -> {
                        SettingsSubPageTopBar(
                            title = "फ्लोटिंग बबल व अवतार",
                            subtitle = "अवतार स्टाइल, HUD एनिमेशन, Voice Boost व नाम",
                            accentColor = accent,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        PersonaGalleryLauncherButton(
                            activePersona = activePersona,
                            onClick = {
                                focusManager.clearFocus()
                                onOpenPersonaGallery()
                            },
                        )

                        CinematicOrbDanceToggleCard(
                            enabled = uiState.cinematicOrbDance,
                            activePersona = activePersona,
                            onToggle = onToggleCinematicOrbDance,
                        )

                        VoiceBoostToggleCard(
                            enabled = uiState.voiceBoostEnabled,
                            activePersona = activePersona,
                            onToggle = onToggleVoiceBoost,
                        )

                        HighAccuracyAudioToggleCard(
                            enabled = uiState.highAccuracyAudioMode,
                            activePersona = activePersona,
                            onToggle = onToggleHighAccuracyAudio,
                        )

                        UserHonorificCard(
                            value = uiState.userTitleInput,
                            activePersona = activePersona,
                            onValueChange = onUserTitleInputChanged,
                            onSaveClick = {
                                focusManager.clearFocus()
                                onSaveUserTitleClicked()
                            },
                        )

                        ReferenceFacePhotoCard(activePersona = activePersona)

                        AutoMemoryManagementCard(activePersona = activePersona)
                    }

                    SettingsSubPage.TOOLS_PLUGINS -> {
                        SettingsSubPageTopBar(
                            title = "टूल्स व प्लगइन्स",
                            subtitle = "खोजें, चालू/बंद करें और कनेक्शन स्थिति देखें",
                            accentColor = NeonMint,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        OutlinedTextField(
                            value = toolsSearchQuery,
                            onValueChange = { toolsSearchQuery = it },
                            placeholder = {
                                Text(
                                    text = "टूल खोजें (YouTube, WhatsApp, Camera...)",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = NotoSansDevanagariFontFamily,
                                    ),
                                    color = TextMuted,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = "टूल खोजें",
                                    tint = NeonMint,
                                )
                            },
                            trailingIcon = {
                                if (toolsSearchQuery.isNotEmpty()) {
                                    IconButton(onClick = { toolsSearchQuery = "" }) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "साफ़ करें",
                                            tint = TextMuted,
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = NeonMint,
                                unfocusedBorderColor = EmeraldSubtleBorder,
                                focusedContainerColor = InputSurface.copy(alpha = 0.85f),
                                unfocusedContainerColor = InputSurface.copy(alpha = 0.72f),
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tools_search_input"),
                        )

                        PluginsConnectorPanel(
                            searchQuery = toolsSearchQuery,
                            accentColor = NeonMint,
                            toolsConfig = uiState.toolsConfig,
                            onToggleTool = onToggleTool,
                            onOpenApiKeys = { currentSubPage = SettingsSubPage.API_KEYS_MODEL },
                        )
                    }

                    SettingsSubPage.NOTIFICATION_AUTO_REPLY -> {
                        SettingsSubPageTopBar(
                            title = "नोटिफिकेशन व ऑटो-रिप्लाई",
                            subtitle = "WhatsApp, Business, Instagram, Messenger, Telegram व SMS हब",
                            accentColor = EmeraldPrimary,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        NotificationAutoReplyHubPanel(
                            isNotificationListenerEnabled = isNotificationListenerEnabled,
                            onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                            accentColor = EmeraldPrimary,
                        )
                    }

                    SettingsSubPage.CALL_BACK_TIMER -> {
                        SettingsSubPageTopBar(
                            title = "Call-Back & Timer Settings",
                            subtitle = "स्मार्ट कॉल-बैक डिटेक्शन, AlarmManager टाइमर और Auto-Dial",
                            accentColor = SignalAmber,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        CallBackTimerSettingsPanel(accentColor = SignalAmber)
                    }

                    SettingsSubPage.PERMISSIONS_ACCESSIBILITY -> {
                        SettingsSubPageTopBar(
                            title = "परमिशन व एक्सेसिबिलिटी",
                            subtitle = "लाइव स्थिति, सुरक्षा और Android सेटिंग्स शॉर्टकट",
                            accentColor = SignalEmerald,
                            onBack = {
                                focusManager.clearFocus()
                                currentSubPage = SettingsSubPage.MENU
                            },
                        )

                        PermissionsLiveStatusCard(
                            hasOverlayPermission = hasOverlayPermission,
                            isAccessibilityEnabled = isAccessibilityEnabled,
                            isAccessibilityEnabledInSettings = isAccessibilityEnabledInSettings,
                            hasNotificationPermission = hasNotificationPermission,
                            hasPhoneContactsPermission = hasPhoneContactsPermission,
                            hasCameraPermission = hasCameraPermission,
                        )

                        WhatsAppConfirmToggleCard(
                            enabled = uiState.whatsappConfirmBeforeSend,
                            activePersona = activePersona,
                            onToggle = onToggleWhatsAppConfirmBeforeSend,
                        )

                        NotificationAlertPanel(
                            isNotificationListenerEnabled = isNotificationListenerEnabled,
                            autoReadNotifications = autoReadNotifications,
                            onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                            onToggleAutoReadNotifications = onToggleAutoReadNotifications,
                        )

                        WhatsAppAutoReplySettingsCard(
                            accentColor = Color(activePersona.primaryColorHex),
                        )

                        OverlayServicePanel(
                            hasOverlayPermission = hasOverlayPermission,
                            hasNotificationPermission = hasNotificationPermission,
                            hasPhoneContactsPermission = hasPhoneContactsPermission,
                            hasCameraPermission = hasCameraPermission,
                            isAccessibilityEnabled = isAccessibilityEnabled,
                            isAccessibilityEnabledInSettings = isAccessibilityEnabledInSettings,
                            isServiceRunning = isOverlayServiceRunning,
                            recentTaskLog = recentTaskLog,
                            onRequestOverlayPermission = onRequestOverlayPermission,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestPhoneContactsPermission = onRequestPhoneContactsPermission,
                            onRequestCameraPermission = onRequestCameraPermission,
                            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                            onTestCameraVision = onTestCameraVision,
                            onStartService = onStartOverlayService,
                            onStopService = onStopOverlayService,
                        )

                        AndroidSystemShortcutsCard()
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun SettingsHeaderRow(
    reactorState: ReactorState,
    selectedModel: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f),
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_daksh_emblem_1798283723634),
                contentDescription = stringResource(R.string.app_name),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, EmeraldBorder, RoundedCornerShape(10.dp)),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.settings_screen_title),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = EmeraldPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("settings_title_text"),
                )
                Text(
                    text = stringResource(R.string.settings_screen_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StatusPill(
                reactorState = reactorState,
                modifier = Modifier.testTag("settings_status_pill"),
            )
            Text(
                text = selectedModel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = if (selectedModel == GeminiModels.AUTO) NotoSansDevanagariFontFamily else JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                ),
                color = NeonMint.copy(alpha = 0.8f),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("active_model_badge"),
            )
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    accentColor: Color = EmeraldPrimary,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 14.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accentColor),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = TextSecondary,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApiConfigPanel(
    uiState: DakshUiState,
    onApiKeyChanged: (String) -> Unit,
    onToggleApiKeyVisibility: () -> Unit,
    onModelSelected: (String) -> Unit,
    onSaveClicked: () -> Unit,
    onClearKeyClicked: () -> Unit,
    onTestConnectionClicked: () -> Unit,
) {
    var modelMenuExpanded by remember { mutableStateOf(false) }

    HudPanel(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionHeader(title = stringResource(R.string.section_credentials))
            if (uiState.hasSavedKey) {
                IconButton(
                    onClick = onClearKeyClicked,
                    modifier = Modifier.testTag("clear_api_key_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.clear_api_key),
                        tint = TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedTextField(
            value = uiState.apiKeyInput,
            onValueChange = onApiKeyChanged,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("api_key_input"),
            label = { Text(stringResource(R.string.api_key_label)) },
            placeholder = {
                Text(
                    text = stringResource(R.string.api_key_placeholder),
                    fontFamily = JetBrainsMonoFontFamily,
                    color = TextMuted,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = null,
                    tint = EmeraldPrimary,
                    modifier = Modifier.size(20.dp),
                )
            },
            trailingIcon = {
                IconButton(
                    onClick = onToggleApiKeyVisibility,
                    modifier = Modifier.testTag("toggle_api_key_visibility_button"),
                ) {
                    Icon(
                        imageVector = if (uiState.isApiKeyVisible) {
                            Icons.Outlined.VisibilityOff
                        } else {
                            Icons.Outlined.Visibility
                        },
                        contentDescription = stringResource(
                            if (uiState.isApiKeyVisible) {
                                R.string.hide_api_key
                            } else {
                                R.string.show_api_key
                            },
                        ),
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
            visualTransformation = if (uiState.isApiKeyVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
            ),
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                color = TextPrimary,
            ),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = InputSurface,
                unfocusedContainerColor = InputSurface,
                focusedBorderColor = EmeraldPrimary,
                unfocusedBorderColor = EmeraldSubtleBorder,
                focusedLabelColor = NeonMint,
                unfocusedLabelColor = TextSecondary,
                cursorColor = EmeraldPrimary,
            ),
        )

        Spacer(modifier = Modifier.height(14.dp))

        ExposedDropdownMenuBox(
            expanded = modelMenuExpanded,
            onExpandedChange = { modelMenuExpanded = it },
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = uiState.selectedModel,
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = { Text(stringResource(R.string.model_label)) },
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelMenuExpanded)
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.5.sp,
                    color = TextPrimary,
                ),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = InputSurface,
                    unfocusedContainerColor = InputSurface,
                    focusedBorderColor = EmeraldPrimary,
                    unfocusedBorderColor = EmeraldSubtleBorder,
                    focusedLabelColor = NeonMint,
                    unfocusedLabelColor = TextSecondary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    .testTag("model_dropdown"),
            )

            ExposedDropdownMenu(
                expanded = modelMenuExpanded,
                onDismissRequest = { modelMenuExpanded = false },
                modifier = Modifier
                    .background(PanelElevated)
                    .border(1.dp, EmeraldBorder, RoundedCornerShape(8.dp)),
            ) {
                GeminiModels.supported.forEach { model ->
                    val isSelected = model == uiState.selectedModel
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = model,
                                fontFamily = if (model == GeminiModels.AUTO) NotoSansDevanagariFontFamily else JetBrainsMonoFontFamily,
                                fontSize = 13.sp,
                                color = if (isSelected) EmeraldPrimary else TextPrimary,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = EmeraldPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            onModelSelected(model)
                            modelMenuExpanded = false
                        },
                        colors = MenuDefaults.itemColors(textColor = TextPrimary),
                        modifier = Modifier.testTag("model_option_$model"),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onSaveClicked,
                modifier = Modifier
                    .weight(0.42f)
                    .heightIn(min = 50.dp)
                    .testTag("save_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                border = BorderStroke(1.dp, EmeraldBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = EmeraldGlowWash.copy(alpha = 0.55f),
                    contentColor = NeonMint,
                ),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Save,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.save_button),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            Button(
                onClick = onTestConnectionClicked,
                enabled = !uiState.isTesting,
                modifier = Modifier
                    .weight(0.58f)
                    .heightIn(min = 50.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        brush = Brush.horizontalGradient(
                            colors = listOf(TealCyan, EmeraldPrimary),
                        ),
                    )
                    .testTag("test_connection_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    disabledContainerColor = PanelElevated,
                    contentColor = VoidBlack,
                    disabledContentColor = TextMuted,
                ),
            ) {
                if (uiState.isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = NeonMint,
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.status_testing),
                        style = MaterialTheme.typography.labelLarge,
                        color = NeonMint,
                        maxLines = 1,
                        softWrap = false,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.test_connection_button),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (uiState.isEncryptedStorage) {
                    Icons.Rounded.Shield
                } else {
                    Icons.Outlined.Lock
                },
                contentDescription = null,
                tint = if (uiState.isEncryptedStorage) SignalEmerald else SignalAmber,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(
                    if (uiState.isEncryptedStorage) {
                        R.string.storage_encrypted
                    } else {
                        R.string.storage_fallback
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (uiState.isEncryptedStorage) {
                    SignalEmerald.copy(alpha = 0.9f)
                } else {
                    SignalAmber.copy(alpha = 0.9f)
                },
                modifier = Modifier.testTag("storage_security_label"),
            )
        }
    }
}

@Composable
private fun StatusBanner(
    message: String,
    isEncrypted: Boolean,
    onDismiss: () -> Unit,
) {
    val accent = if (isEncrypted) SignalEmerald else SignalAmber
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp)
            .testTag("status_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = TextPrimary,
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("dismiss_status_banner_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = stringResource(android.R.string.cancel),
                tint = TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ConnectionLogPanel(
    isTesting: Boolean,
    connectionResult: ConnectionResult?,
) {
    val accent = when (connectionResult) {
        is ConnectionResult.Success -> SignalEmerald
        is ConnectionResult.Failure -> SignalDanger
        null -> EmeraldPrimary
    }

    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("connection_log_panel"),
        borderColor = accent.copy(alpha = 0.28f),
        accentColor = accent,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionHeader(
                title = stringResource(R.string.section_response),
                accentColor = accent,
            )

            if (connectionResult != null && !isTesting) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    connectionResult.httpCode?.let { code ->
                        HudMetaBadge(
                            text = stringResource(R.string.http_code_label, code),
                            accentColor = accent,
                            textColor = accent,
                            modifier = Modifier.testTag("http_code_badge"),
                        )
                    }
                    if (connectionResult.latencyMs > 0L) {
                        HudMetaBadge(
                            text = stringResource(R.string.latency_ms, connectionResult.latencyMs),
                            accentColor = EmeraldBorder,
                            textColor = TextSecondary,
                            modifier = Modifier.testTag("latency_badge"),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = EmeraldSubtleBorder)
        Spacer(modifier = Modifier.height(12.dp))

        when {
            isTesting -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = SignalAmber,
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = stringResource(R.string.testing_connection),
                        style = MaterialTheme.typography.bodySmall,
                        color = SignalAmber,
                    )
                }
            }

            connectionResult is ConnectionResult.Success -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.test_prompt_display),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(EmeraldGlowWash)
                            .border(1.dp, SignalEmerald.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = SignalEmerald,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.reply_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalEmerald,
                                )
                            }
                            Text(
                                text = connectionResult.reply,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary,
                                modifier = Modifier.testTag("connection_reply_text"),
                            )
                        }
                    }
                }
            }

            connectionResult is ConnectionResult.Failure -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(DangerWash)
                        .border(1.dp, SignalDanger.copy(alpha = 0.38f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = SignalDanger,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.error_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = SignalDanger,
                            )
                        }
                        Text(
                            text = connectionResult.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary,
                            modifier = Modifier.testTag("connection_error_text"),
                        )
                    }
                }
            }

            else -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.empty_response_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                        modifier = Modifier.testTag("empty_response_hint"),
                    )
                }
            }
        }

        if (connectionResult != null && connectionResult.details.isNotBlank() && !isTesting && connectionResult is ConnectionResult.Success) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = connectionResult.details,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = TextSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(InputSurface)
                    .padding(10.dp)
                    .testTag("connection_chain_details"),
            )
        }

        val liveLogs by ConnectionLogStore.entries.collectAsStateWithLifecycle()
        if (liveLogs.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = EmeraldSubtleBorder)
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "LIVE API TRACE (${liveLogs.size})",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextSecondary,
                )
                TextButton(
                    onClick = { ConnectionLogStore.clear() },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("clear_connection_log_button"),
                ) {
                    Text(
                        text = "Clear",
                        fontSize = 11.sp,
                        color = SignalDanger,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(InputSurface)
                    .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(8.dp))
                    .padding(10.dp)
                    .testTag("live_connection_log_list"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                liveLogs.take(12).forEach { entry ->
                    val isErr = entry.contains("FAIL") || entry.contains("✗") || entry.contains("ERROR")
                    Text(
                        text = entry,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = if (isErr) SignalDanger else TextSecondary,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrainTestPanel(
    brainInput: String,
    brainStatus: String?,
    isAskingBrain: Boolean,
    brainAction: DakshAction?,
    isFillerVoiceEnabled: Boolean,
    isListening: Boolean,
    voiceError: String?,
    ttsError: String?,
    onClearTtsError: () -> Unit,
    onBrainInputChanged: (String) -> Unit,
    onAskDakshClicked: () -> Unit,
    onToggleFillerVoice: (Boolean) -> Unit,
    onSpeakButtonClicked: () -> Unit,
) {
    val statusAccent = when {
        isListening -> SignalAmber
        brainStatus == GeminiBrainClient.STATUS_RETRYING -> SignalAmber
        brainStatus == GeminiBrainClient.STATUS_THINKING -> NeonMint
        else -> EmeraldBorder
    }

    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("brain_test_panel"),
        borderColor = if (isAskingBrain || isListening) statusAccent.copy(alpha = 0.48f) else EmeraldSubtleBorder,
        accentColor = if (isAskingBrain || isListening) statusAccent else EmeraldPrimary,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionHeader(title = stringResource(R.string.section_brain_test))

            if (brainStatus != null) {
                HudMetaBadge(
                    text = brainStatus.uppercase(),
                    accentColor = statusAccent,
                    textColor = statusAccent,
                    modifier = Modifier.testTag("brain_status_badge"),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val fillerDesc = stringResource(R.string.filler_switch_desc)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(InputSurface.copy(alpha = 0.72f))
                .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = if (isFillerVoiceEnabled) EmeraldPrimary else TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.filler_voice_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isFillerVoiceEnabled) TextPrimary else TextMuted,
                )
            }
            Switch(
                checked = isFillerVoiceEnabled,
                onCheckedChange = onToggleFillerVoice,
                modifier = Modifier
                    .semantics { contentDescription = fillerDesc }
                    .testTag("filler_voice_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = EmeraldPrimary,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = brainInput,
            onValueChange = onBrainInputChanged,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("brain_input"),
            placeholder = {
                Text(
                    text = stringResource(R.string.brain_input_placeholder),
                    fontSize = 13.sp,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = InputSurface,
                unfocusedContainerColor = InputSurface,
                focusedBorderColor = EmeraldPrimary,
                unfocusedBorderColor = EmeraldSubtleBorder,
                cursorColor = EmeraldPrimary,
            ),
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onSpeakButtonClicked,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("speak_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isListening) SignalAmber else EmeraldBorder,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (isListening) AmberWash else EmeraldGlowWash.copy(alpha = 0.45f),
                    contentColor = if (isListening) SignalAmber else NeonMint,
                ),
            ) {
                Icon(
                    imageVector = if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = stringResource(
                        if (isListening) R.string.stop_listening_desc else R.string.mic_content_desc,
                    ),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        if (isListening) R.string.listening_button else R.string.speak_button,
                    ),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Button(
                onClick = onAskDakshClicked,
                enabled = !isAskingBrain,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("ask_daksh_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldPrimary,
                    contentColor = VoidBlack,
                    disabledContainerColor = PanelElevated,
                    disabledContentColor = TextMuted,
                ),
            ) {
                if (isAskingBrain) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = statusAccent,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.ask_daksh_button),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        AnimatedVisibility(
            visible = voiceError != null || ttsError != null || brainStatus != null || brainAction != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (voiceError != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(DangerWash)
                            .border(1.dp, SignalDanger.copy(alpha = 0.38f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = SignalDanger,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = voiceError,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                            ),
                            color = TextPrimary,
                            modifier = Modifier.testTag("voice_error_text"),
                        )
                    }
                }

                if (ttsError != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AmberWash)
                            .border(1.dp, SignalAmber.copy(alpha = 0.44f), RoundedCornerShape(10.dp))
                            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = SignalAmber,
                            modifier = Modifier.size(16.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.tts_error_label),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    letterSpacing = 0.8.sp,
                                ),
                                color = SignalAmber,
                            )
                            Text(
                                text = ttsError,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                ),
                                color = TextPrimary,
                                modifier = Modifier.testTag("tts_error_log_text"),
                            )
                        }
                        IconButton(
                            onClick = onClearTtsError,
                            modifier = Modifier.testTag("clear_tts_error_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.clear_tts_error_desc),
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if ((isAskingBrain || isListening) && brainStatus != null) {
                    val wash = if (isListening || brainStatus == GeminiBrainClient.STATUS_RETRYING) {
                        AmberWash
                    } else {
                        EmeraldGlowWash
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(wash)
                            .border(1.dp, statusAccent.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = statusAccent,
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = brainStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusAccent,
                            modifier = Modifier.testTag("brain_status_text"),
                        )
                    }
                }

                if (brainAction != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(InputSurface)
                            .border(1.dp, EmeraldBorder, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FormattedDakshResponseText(
                            rawText = brainAction.replyHi,
                            textColor = TextPrimary,
                            accentColor = EmeraldPrimary,
                            baseStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                            ),
                            modifier = Modifier.testTag("brain_reply_text"),
                        )

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            HudMetaBadge(
                                text = "${stringResource(R.string.brain_action_label)}: ${brainAction.action}",
                                accentColor = EmeraldPrimary,
                                textColor = EmeraldPrimary,
                                modifier = Modifier.testTag("brain_action_badge"),
                            )
                            val targetDisplay = brainAction.target.ifBlank {
                                stringResource(R.string.brain_empty_target)
                            }
                            HudMetaBadge(
                                text = "${stringResource(R.string.brain_target_label)}: $targetDisplay",
                                accentColor = EmeraldBorder,
                                textColor = TextSecondary,
                                modifier = Modifier.testTag("brain_target_badge"),
                            )
                            if (brainAction.needsConfirm) {
                                HudMetaBadge(
                                    text = stringResource(R.string.brain_confirm_required),
                                    accentColor = SignalAmber,
                                    textColor = SignalAmber,
                                    modifier = Modifier.testTag("brain_confirm_badge"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayServicePanel(
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    hasPhoneContactsPermission: Boolean,
    hasCameraPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    isAccessibilityEnabledInSettings: Boolean = false,
    isServiceRunning: Boolean,
    recentTaskLog: TaskLogEntry?,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestPhoneContactsPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onTestCameraVision: () -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
) {
    val stateAccent = if (isServiceRunning) SignalEmerald else TealCyan

    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay_service_panel"),
        borderColor = if (isServiceRunning) SignalEmerald.copy(alpha = 0.42f) else EmeraldSubtleBorder,
        accentColor = stateAccent,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionHeader(
                title = stringResource(R.string.section_overlay),
                accentColor = stateAccent,
            )

            HudMetaBadge(
                text = stringResource(
                    if (isServiceRunning) R.string.service_running else R.string.service_stopped,
                ),
                accentColor = stateAccent,
                textColor = stateAccent,
                modifier = Modifier.testTag("overlay_service_status_badge"),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Clean ON/OFF Screen Bubble toggle switch (checks SYSTEM_ALERT_WINDOW first)
        val bubbleToggleDesc = stringResource(R.string.screen_bubble_toggle_desc)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(InputSurface.copy(alpha = 0.85f))
                .border(
                    width = 1.dp,
                    color = if (isServiceRunning) SignalEmerald.copy(alpha = 0.45f) else EmeraldSubtleBorder,
                    shape = RoundedCornerShape(10.dp),
                )
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Layers,
                    contentDescription = null,
                    tint = if (isServiceRunning) SignalEmerald else TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.screen_bubble_toggle_label),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = if (isServiceRunning) TextPrimary else TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = isServiceRunning,
                onCheckedChange = { enable ->
                    if (enable) onStartService() else onStopService()
                },
                modifier = Modifier
                    .semantics { contentDescription = bubbleToggleDesc }
                    .testTag("screen_bubble_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = EmeraldPrimary,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PermissionActionRow(
                icon = Icons.Rounded.Layers,
                label = stringResource(R.string.overlay_permission_button),
                granted = hasOverlayPermission,
                onClick = onRequestOverlayPermission,
                testTag = "overlay_permission_button",
            )
            PermissionActionRow(
                icon = Icons.Rounded.NotificationsNone,
                label = stringResource(R.string.notifications_permission_button),
                granted = hasNotificationPermission,
                onClick = onRequestNotificationPermission,
                testTag = "notifications_permission_button",
            )
            PermissionActionRow(
                icon = Icons.Rounded.Call,
                label = stringResource(R.string.phone_contacts_permission_button),
                granted = hasPhoneContactsPermission,
                onClick = onRequestPhoneContactsPermission,
                testTag = "phone_contacts_permission_button",
            )
            PermissionActionRow(
                icon = Icons.Rounded.CameraAlt,
                label = stringResource(R.string.camera_permission_button),
                granted = hasCameraPermission,
                onClick = onRequestCameraPermission,
                testTag = "camera_permission_button",
            )
            PermissionActionRow(
                icon = Icons.Rounded.AccessibilityNew,
                label = stringResource(R.string.accessibility_service_button),
                granted = isAccessibilityEnabled,
                onClick = onOpenAccessibilitySettings,
                testTag = "accessibility_service_button",
                deniedBadgeText = if (isAccessibilityEnabledInSettings && !isAccessibilityEnabled) {
                    stringResource(R.string.accessibility_reconnect_badge)
                } else {
                    stringResource(R.string.status_off)
                },
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = onTestCameraVision,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("test_camera_vision_button"),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            border = BorderStroke(1.dp, EmeraldBorder),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = EmeraldGlowWash.copy(alpha = 0.45f),
                contentColor = NeonMint,
            ),
        ) {
            Icon(
                imageVector = Icons.Rounded.CameraAlt,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.test_camera_vision_button),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onStartService,
                enabled = !isServiceRunning,
                modifier = Modifier
                    .weight(1.25f)
                    .heightIn(min = 48.dp)
                    .testTag("start_daksh_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SignalEmerald,
                    contentColor = VoidBlack,
                    disabledContainerColor = PanelElevated,
                    disabledContentColor = TextMuted,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.start_daksh_button),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 13.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            OutlinedButton(
                onClick = onStopService,
                enabled = isServiceRunning,
                modifier = Modifier
                    .weight(0.9f)
                    .heightIn(min = 48.dp)
                    .testTag("stop_daksh_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isServiceRunning) SignalDanger.copy(alpha = 0.7f) else EmeraldSubtleBorder,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (isServiceRunning) DangerWash else InputSurface,
                    contentColor = SignalDanger,
                    disabledContentColor = TextMuted,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.stop_daksh_button),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 13.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = EmeraldSubtleBorder)
        Spacer(modifier = Modifier.height(10.dp))

        RecentTaskLogLine(entry = recentTaskLog)
    }
}

@Composable
private fun RecentTaskLogLine(entry: TaskLogEntry?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(InputSurface.copy(alpha = 0.72f))
            .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("recent_task_log"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.recent_task_log_label),
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
            )
            if (entry != null) {
                val badgeColor = when (entry.status) {
                    TaskMemoryStore.STATUS_DONE,
                    TaskMemoryStore.STATUS_COMPLETED,
                    -> SignalEmerald
                    TaskMemoryStore.STATUS_PAUSED_CONFIRM,
                    TaskMemoryStore.STATUS_NEED_USER_INPUT,
                    -> SignalAmber
                    TaskMemoryStore.STATUS_RUNNING,
                    TaskMemoryStore.STATUS_THINKING,
                    TaskMemoryStore.STATUS_ACTING,
                    -> NeonMint
                    else -> SignalDanger
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudMetaBadge(
                        text = stringResource(R.string.task_step_badge, entry.currentStep),
                        accentColor = EmeraldBorder,
                        textColor = TextSecondary,
                    )
                    HudMetaBadge(
                        text = entry.status,
                        accentColor = badgeColor,
                        textColor = badgeColor,
                    )
                }
            }
        }
        Text(
            text = if (entry != null) {
                "${entry.goal} · ${entry.lastAction}"
            } else {
                stringResource(R.string.recent_task_empty)
            },
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
            ),
            color = if (entry != null) TextPrimary else TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("recent_task_log_text"),
        )
    }
}

@Composable
private fun PermissionActionRow(
    icon: ImageVector,
    label: String,
    granted: Boolean,
    onClick: () -> Unit,
    testTag: String,
    deniedBadgeText: String? = null,
) {
    val badgeColor = if (granted) SignalEmerald else SignalAmber
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(testTag),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (granted) SignalEmerald.copy(alpha = 0.35f) else EmeraldSubtleBorder,
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = InputSurface.copy(alpha = 0.75f),
            contentColor = TextPrimary,
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (granted) SignalEmerald else NeonMint,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
            ),
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        HudMetaBadge(
            text = if (granted) {
                stringResource(R.string.permission_granted)
            } else {
                deniedBadgeText ?: stringResource(R.string.permission_needed)
            },
            accentColor = badgeColor,
            textColor = badgeColor,
        )
    }
}

@Composable
private fun NotificationAlertPanel(
    isNotificationListenerEnabled: Boolean,
    autoReadNotifications: Boolean,
    onOpenNotificationListenerSettings: () -> Unit,
    onToggleAutoReadNotifications: (Boolean) -> Unit,
) {
    val badgeAccent = if (isNotificationListenerEnabled) SignalEmerald else SignalAmber
    val badgeText = stringResource(
        if (isNotificationListenerEnabled) R.string.permission_granted else R.string.status_off,
    )
    val switchDesc = stringResource(R.string.auto_read_notifications_desc)

    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("notification_alert_panel"),
        borderColor = if (isNotificationListenerEnabled) SignalEmerald.copy(alpha = 0.36f) else EmeraldSubtleBorder,
        accentColor = if (isNotificationListenerEnabled) SignalEmerald else EmeraldPrimary,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 3.dp, height = 14.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(badgeAccent),
                )
                Text(
                    text = stringResource(R.string.section_notification_alert),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            HudMetaBadge(
                text = "${stringResource(R.string.notification_access_label)} $badgeText",
                accentColor = badgeAccent,
                textColor = badgeAccent,
                modifier = Modifier.testTag("notification_listener_status_badge"),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = onOpenNotificationListenerSettings,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("open_notification_listener_settings_button"),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            border = BorderStroke(
                width = 1.dp,
                color = if (isNotificationListenerEnabled) SignalEmerald.copy(alpha = 0.42f) else EmeraldBorder,
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = EmeraldGlowWash.copy(alpha = 0.35f),
                contentColor = NeonMint,
            ),
        ) {
            Icon(
                imageVector = Icons.Rounded.NotificationsNone,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.open_notification_listener_button),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(InputSurface.copy(alpha = 0.78f))
                .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.auto_read_notifications_label),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (autoReadNotifications) TextPrimary else TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            )
            Switch(
                checked = autoReadNotifications,
                onCheckedChange = onToggleAutoReadNotifications,
                modifier = Modifier
                    .semantics { contentDescription = switchDesc }
                    .testTag("auto_read_notifications_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = EmeraldPrimary,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.notification_alert_caption),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
            ),
            color = TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("notification_alert_caption"),
        )
    }
}

@Composable
private fun PersonaGalleryLauncherButton(
    activePersona: PersonaConfig,
    onClick: () -> Unit,
) {
    val personaAccent = Color(activePersona.primaryColorHex)
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .testTag("choose_persona_button"),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        border = BorderStroke(1.2.dp, personaAccent.copy(alpha = 0.55f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = personaAccent.copy(alpha = 0.12f),
            contentColor = TextPrimary,
        ),
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = personaAccent,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.choose_persona_button),
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.SemiBold,
            ),
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(personaAccent.copy(alpha = 0.16f))
                .border(1.dp, personaAccent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(personaAccent),
            )
            Text(
                text = activePersona.hindiName,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = personaAccent,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LivePersonaModeSettingsCard(
    liveUiEnabled: Boolean,
    sessionLoggingEnabled: Boolean,
    useGeminiLiveAudio: Boolean,
    hasGeminiKey: Boolean,
    activePersona: PersonaConfig,
    onToggleLiveUiMode: (Boolean) -> Unit,
    onToggleSessionLogging: (Boolean) -> Unit,
    onToggleGeminiLiveAudio: (Boolean) -> Unit,
    onOpenChatHistory: () -> Unit,
    onOpenTaskLogs: () -> Unit,
) {
    val accent = Color(activePersona.primaryColorHex)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(InputSurface.copy(alpha = 0.86f))
            .border(
                width = 1.dp,
                color = if (liveUiEnabled) accent.copy(alpha = 0.55f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("live_persona_mode_settings_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Live Persona UI Mode (Jarvis 2.0)",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (liveUiEnabled) TextPrimary else TextSecondary,
                    )
                    Text(
                        text = "60fps full-screen voice mode · Daksh, Maya, Friday, Ultron, Rudra, Venom",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted,
                        maxLines = 2,
                    )
                }
            }
            Switch(
                checked = liveUiEnabled,
                onCheckedChange = onToggleLiveUiMode,
                modifier = Modifier
                    .semantics { contentDescription = "Toggle Live Persona UI Mode Jarvis 2.0" }
                    .testTag("live_persona_ui_mode_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accent,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        HorizontalDivider(thickness = 1.dp, color = EmeraldSubtleBorder.copy(alpha = 0.65f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = "Live Session Logging",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = TextSecondary,
                )
                Text(
                    text = "केवल संक्षिप्त सारांश सेव करें ताकि स्पीड तेज़ रहे (बंद = जीरो लॉग)",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 10.5.sp,
                    ),
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = sessionLoggingEnabled,
                onCheckedChange = onToggleSessionLogging,
                modifier = Modifier
                    .semantics { contentDescription = "Toggle Live Session Logging" }
                    .testTag("live_session_logging_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = EmeraldPrimary,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        HorizontalDivider(thickness = 1.dp, color = EmeraldSubtleBorder.copy(alpha = 0.65f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = "Use Gemini Live Real-Time Audio",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (useGeminiLiveAudio && hasGeminiKey) TextPrimary else TextSecondary,
                )
                Text(
                    text = if (hasGeminiKey) {
                        "Bidirectional WebSocket voice + barge-in (auto-fallback if unavailable)"
                    } else {
                        "Add a Gemini API key to enable (uses REST + TTS fallback)"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                    ),
                    color = TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = useGeminiLiveAudio,
                onCheckedChange = onToggleGeminiLiveAudio,
                modifier = Modifier
                    .semantics { contentDescription = "Toggle Use Gemini Live Real-Time Audio" }
                    .testTag("use_gemini_live_audio_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accent,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenChatHistory,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, EmeraldSubtleBorder),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("settings_shortcut_chat_history"),
            ) {
                Text(
                    text = "Chat History",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    maxLines = 1,
                )
            }
            OutlinedButton(
                onClick = onOpenTaskLogs,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, EmeraldSubtleBorder),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("settings_shortcut_task_logs"),
            ) {
                Text(
                    text = "Task Logs",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun CinematicOrbDanceToggleCard(
    enabled: Boolean,
    activePersona: PersonaConfig,
    onToggle: (Boolean) -> Unit,
) {
    val accent = Color(activePersona.primaryColorHex)
    val switchDesc = stringResource(R.string.cinematic_orb_dance_desc)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.78f))
            .border(
                width = 1.dp,
                color = if (enabled) accent.copy(alpha = 0.45f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("cinematic_orb_dance_card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = if (enabled) accent else TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.cinematic_orb_dance_label),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (enabled) TextPrimary else TextSecondary,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier
                    .semantics { contentDescription = switchDesc }
                    .testTag("cinematic_orb_dance_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accent,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }
        Text(
            text = stringResource(R.string.cinematic_orb_dance_caption),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 16.sp,
            ),
            color = TextMuted,
            modifier = Modifier.testTag("cinematic_orb_dance_caption"),
        )
    }
}

@Composable
private fun UserHonorificCard(
    value: String,
    activePersona: PersonaConfig,
    onValueChange: (String) -> Unit,
    onSaveClick: () -> Unit,
) {
    val accent = Color(activePersona.primaryColorHex)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.78f))
            .border(
                width = 1.dp,
                color = accent.copy(alpha = 0.38f),
                shape = RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("user_honorific_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.user_title_label),
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.SemiBold,
            ),
            color = TextPrimary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.user_title_placeholder),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                        ),
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent,
                    unfocusedBorderColor = EmeraldSubtleBorder,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = accent,
                    focusedContainerColor = VoidBlack.copy(alpha = 0.45f),
                    unfocusedContainerColor = VoidBlack.copy(alpha = 0.35f),
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("user_title_input"),
            )
            Button(
                onClick = onSaveClick,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = VoidBlack,
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("save_user_title_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Save,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.save_user_title_button),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        Text(
            text = stringResource(R.string.user_title_caption),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 16.sp,
            ),
            color = TextMuted,
            modifier = Modifier.testTag("user_title_caption"),
        )
    }
}

@Composable
private fun WhatsAppConfirmToggleCard(
    enabled: Boolean,
    activePersona: PersonaConfig,
    onToggle: (Boolean) -> Unit,
) {
    val accent = Color(activePersona.primaryColorHex)
    val switchDesc = stringResource(R.string.whatsapp_confirm_send_desc)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.78f))
            .border(
                width = 1.dp,
                color = if (enabled) accent.copy(alpha = 0.45f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("whatsapp_confirm_send_card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = if (enabled) accent else TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.whatsapp_confirm_send_label),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (enabled) TextPrimary else TextSecondary,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier
                    .semantics { contentDescription = switchDesc }
                    .testTag("whatsapp_confirm_send_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accent,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }
        Text(
            text = stringResource(R.string.whatsapp_confirm_send_caption),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 16.sp,
            ),
            color = TextMuted,
            modifier = Modifier.testTag("whatsapp_confirm_send_caption"),
        )
    }
}

@Composable
private fun VoiceBoostToggleCard(
    enabled: Boolean,
    activePersona: PersonaConfig,
    onToggle: (Boolean) -> Unit,
) {
    val accent = Color(activePersona.primaryColorHex)
    val switchDesc = stringResource(R.string.voice_boost_desc)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.78f))
            .border(
                width = 1.dp,
                color = if (enabled) accent.copy(alpha = 0.45f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("voice_boost_card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = if (enabled) accent else TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.voice_boost_label),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (enabled) TextPrimary else TextSecondary,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier
                    .semantics { contentDescription = switchDesc }
                    .testTag("voice_boost_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accent,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }
        Text(
            text = stringResource(R.string.voice_boost_caption),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 16.sp,
            ),
            color = TextMuted,
            modifier = Modifier.testTag("voice_boost_caption"),
        )
    }
}

@Composable
private fun HighAccuracyAudioToggleCard(
    enabled: Boolean,
    activePersona: PersonaConfig,
    onToggle: (Boolean) -> Unit,
) {
    val accent = Color(activePersona.primaryColorHex)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.78f))
            .border(
                width = 1.dp,
                color = if (enabled) accent.copy(alpha = 0.45f) else EmeraldSubtleBorder,
                shape = RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("high_accuracy_audio_card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = if (enabled) accent else TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "हाई-एक्यूरेसी ऑडियो मोड (Gemini)",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (enabled) TextPrimary else TextSecondary,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier
                    .semantics { contentDescription = "हाई-एक्यूरेसी ऑडियो मोड टॉगल" }
                    .testTag("high_accuracy_audio_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidBlack,
                    checkedTrackColor = accent,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PanelElevated,
                    uncheckedBorderColor = EmeraldSubtleBorder,
                ),
            )
        }
        Text(
            text = "चालू रखने पर छोटी ऑडियो क्लिप सीधे Gemini को भेजकर मिक्स हिंदी/भोजपुरी/इंग्लिश को सटीक समझा जाता है। बंद होने पर तेज़ लोकल SpeechRecognizer चलता है (0 कोटा)।",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 16.sp,
            ),
            color = TextMuted,
            modifier = Modifier.testTag("high_accuracy_audio_caption"),
        )
    }
}

@Composable
private fun ReferenceFacePhotoCard(
    activePersona: PersonaConfig,
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val accent = Color(activePersona.primaryColorHex)
    val savedPhotos by ReferencePhotoManager.photosFlow.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            ReferencePhotoManager.refresh(context)
        }
    }

    var targetSlot by remember { mutableStateOf(1) }
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = ReferencePhotoManager.saveFromUri(context, uri, targetSlot)
                if (saved != null) {
                    android.widget.Toast.makeText(
                        context,
                        "रेफरेंस फोटो लोकल प्राइवेट स्टोरेज में सेव हो गया ✅",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.78f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag("reference_face_photo_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "रेफरेंस फोटो (मेरा चेहरा)",
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = TextPrimary,
        )
        Text(
            text = "1–2 पर्सनल फोटो सिर्फ़ फोन के प्राइवेट स्टोरेज में सेव होते हैं — कहीं अपने आप अपलोड नहीं होते। फोटो प्रॉम्प्ट बनने पर आप खुद इन्हें Gemini या ChatGPT में भेज सकते हैं।",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                lineHeight = 16.sp,
            ),
            color = TextMuted,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (slot in 1..ReferencePhotoManager.MAX_PHOTOS) {
                val file = savedPhotos.firstOrNull { it.name == "face_$slot.jpg" }
                val previewBitmap = remember(file?.absolutePath, file?.lastModified()) {
                    file?.takeIf { it.exists() }?.let { f ->
                        runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull()
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PanelElevated.copy(alpha = 0.85f))
                        .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(12.dp))
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (previewBitmap != null && file != null) {
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = "रेफरेंस फोटो $slot",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(88.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(
                                onClick = {
                                    targetSlot = slot
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("बदलें", style = MaterialTheme.typography.labelSmall, color = accent)
                            }
                            TextButton(
                                onClick = { ReferencePhotoManager.deletePhoto(context, file.name) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("हटाएँ", style = MaterialTheme.typography.labelSmall, color = SignalDanger)
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                targetSlot = slot
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = "+ फोटो $slot चुनें",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoMemoryManagementCard(
    activePersona: PersonaConfig,
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val accent = Color(activePersona.primaryColorHex)
    val facts by AutoMemoryManager.factsFlow.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        AutoMemoryManager.warmUpIo(context)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.78f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag("auto_memory_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = "Auto Memory",
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Auto Memory",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                )
            }
            if (facts.isNotEmpty()) {
                TextButton(
                    onClick = {
                        scope.launch {
                            AutoMemoryManager.clearAllFactsIo(context)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("auto_memory_clear_all_button"),
                ) {
                    Text(
                        text = "Clear All",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = SignalDanger,
                    )
                }
            }
        }

        Text(
            text = "Non-sensitive user preferences, goals, and remembered facts are saved automatically for personalized replies. Passwords, OTPs, PINs, and financial details are never saved.",
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 16.sp),
            color = TextMuted,
        )

        if (facts.isEmpty()) {
            Text(
                text = "No saved memory facts yet.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                facts.forEach { fact ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(PanelElevated.copy(alpha = 0.85f))
                            .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
                            .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = fact.category,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = accent,
                            )
                            Text(
                                text = fact.factText,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary,
                            )
                        }
                        IconButton(
                            onClick = {
                                scope.launch {
                                    AutoMemoryManager.deleteFactIo(context, fact.id)
                                }
                            },
                            modifier = Modifier.testTag("auto_memory_delete_fact_${fact.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Delete memory fact",
                                tint = SignalDanger,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolsExtensionsPanel(
    toolsConfig: ToolsConfig,
    activePersona: PersonaConfig,
    searchQuery: String = "",
    onToggleTool: (DakshTool, Boolean) -> Unit,
) {
    val accent = Color(activePersona.primaryColorHex)
    val filteredTools = remember(searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            DakshTool.entries
        } else {
            DakshTool.entries.filter {
                it.labelHi.lowercase().contains(q) ||
                    it.captionHi.lowercase().contains(q) ||
                    it.name.lowercase().contains(q)
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(InputSurface.copy(alpha = 0.82f))
            .border(
                width = 1.dp,
                color = accent.copy(alpha = 0.32f),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .testTag("tools_extensions_panel"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Extension,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.section_tools_extensions),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                )
                Text(
                    text = stringResource(R.string.section_tools_subtitle),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        lineHeight = 15.sp,
                    ),
                    color = TextMuted,
                )
            }
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = EmeraldSubtleBorder,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        if (filteredTools.isEmpty()) {
            Text(
                text = "कोई टूल नहीं मिला — दूसरा नाम खोजें।",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextMuted,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }

        filteredTools.forEachIndexed { index, tool ->
            val enabled = toolsConfig.isEnabled(tool)
            val icon = when (tool) {
                DakshTool.GOOGLE_LIVE_SEARCH -> Icons.Rounded.Search
                DakshTool.YOUTUBE_CONTROL -> Icons.Rounded.PlayCircle
                DakshTool.WHATSAPP_TOOLS -> Icons.Rounded.Chat
                DakshTool.PHONE_CONTACTS_CALLING -> Icons.Rounded.Call
                DakshTool.CAMERA_SELFIE -> Icons.Rounded.CameraAlt
                DakshTool.ALARMS_TIMERS_CALENDAR -> Icons.Rounded.Alarm
                DakshTool.UNIVERSAL_APPS_PLAY_STORE -> Icons.Rounded.Apps
                DakshTool.GMAIL_TOOLS -> Icons.Rounded.Email
                DakshTool.WEB_BROWSER -> Icons.Rounded.Language
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (enabled) accent else TextMuted,
                        modifier = Modifier.size(19.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = tool.labelHi,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = NotoSansDevanagariFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.5.sp,
                                ),
                                color = if (enabled) TextPrimary else TextSecondary,
                                modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (enabled) "ON" else "OFF",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.sp,
                                ),
                                color = if (enabled) SignalEmerald else TextMuted,
                            )
                        }
                        Text(
                            text = tool.captionHi,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                            ),
                            color = TextMuted,
                        )
                    }
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { checked -> onToggleTool(tool, checked) },
                    modifier = Modifier
                        .semantics { contentDescription = tool.labelHi }
                        .testTag(tool.testTag),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = VoidBlack,
                        checkedTrackColor = accent,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = PanelElevated,
                        uncheckedBorderColor = EmeraldSubtleBorder,
                    ),
                )
            }

            if (index < filteredTools.lastIndex) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = EmeraldSubtleBorder.copy(alpha = 0.45f),
                )
            }
        }
    }
}



