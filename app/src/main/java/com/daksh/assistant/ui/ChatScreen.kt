package com.daksh.assistant.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daksh.assistant.agent.ThinkingStatusState
import com.daksh.assistant.agent.ThinkingStatusStore
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.db.ChatMessage
import com.daksh.assistant.data.db.ChatSession
import com.daksh.assistant.device.DeviceStatsReader
import com.daksh.assistant.memory.ChatHistoryEntry
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.notifications.ActiveWhatsAppChatState
import com.daksh.assistant.notifications.NotificationRadarService
import com.daksh.assistant.notifications.WhatsAppChatCoordinator
import com.daksh.assistant.scheduler.ScheduledActionManager
import com.daksh.assistant.voice.FillerVoiceEngine
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
    chats: List<ChatHistoryEntry>,
    sessions: List<ChatSession> = emptyList(),
    activeChatId: String? = null,
    sessionMessages: List<ChatMessage> = emptyList(),
    streamingReply: String?,
    isStreaming: Boolean,
    chatInput: String = "",
    pendingAttachment: ChatAttachment? = null,
    isChatListening: Boolean = false,
    usageAccessNeeded: Boolean = false,
    notificationAccessNeeded: Boolean = false,
    exactAlarmNeeded: Boolean = false,
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    onClearChatsClicked: () -> Unit,
    onNewChatClicked: () -> Unit = {},
    onSelectSession: (String) -> Unit = {},
    onDeleteSession: (String) -> Unit = {},
    onChatInputChanged: (String) -> Unit = {},
    onPickImageClicked: () -> Unit = {},
    onPickDocumentClicked: () -> Unit = {},
    onClearAttachmentClicked: () -> Unit = {},
    onChatMicClicked: () -> Unit = {},
    onChatSendClicked: () -> Unit = {},
    replayingMessageId: Long? = null,
    onReplayMessage: (Long, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val listState = rememberLazyListState()
    val thinkingState by ThinkingStatusStore.state.collectAsStateWithLifecycle()
    val waChatState by WhatsAppChatCoordinator.activeChat.collectAsStateWithLifecycle()
    val lastSpokenEngine by FillerVoiceEngine.lastSpokenEngineFlow.collectAsStateWithLifecycle()
    val lastSpokenEngineReason by FillerVoiceEngine.lastSpokenEngineReasonFlow.collectAsStateWithLifecycle()
    val waScope = rememberCoroutineScope()
    val accentColor = remember(activePersona.secondaryColorHex) {
        Color(activePersona.secondaryColorHex)
    }

    // Prefer Room sessionMessages when a Room session is active; fall back to legacy chats only before init
    val chronological = remember(sessionMessages, sessions, activeChatId, chats) {
        if (sessionMessages.isNotEmpty() || sessions.isNotEmpty() || activeChatId != null) {
            sessionMessages.map { msg ->
                ChatHistoryEntry(
                    id = msg.id,
                    role = msg.role,
                    text = msg.content,
                    timestamp = msg.timestamp,
                )
            }
        } else {
            chats.asReversed()
        }
    }
    val activeSessionTitle = remember(sessions, activeChatId) {
        sessions.firstOrNull { it.chatId == activeChatId }?.title
            ?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.chat_screen_title)
    }
    val showLiveBubble = isStreaming &&
        !streamingReply.isNullOrBlank() &&
        chronological.lastOrNull()?.let { it.role != TaskMemoryStore.ROLE_ASSISTANT || it.text != streamingReply } != false

    val totalItems = chronological.size + if (showLiveBubble) 1 else 0

    LaunchedEffect(totalItems, streamingReply?.length) {
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = modifier.fillMaxSize(),
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = PanelSolid,
                drawerContentColor = TextPrimary,
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .fillMaxHeight(),
            ) {
                ChatSessionsDrawerContent(
                    sessions = sessions,
                    activeChatId = activeChatId,
                    accentColor = accentColor,
                    onNewChat = {
                        onNewChatClicked()
                        scope.launch { drawerState.close() }
                    },
                    onSelectSession = { id ->
                        onSelectSession(id)
                        scope.launch { drawerState.close() }
                    },
                    onDeleteSession = onDeleteSession,
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 16.dp),
        ) {
            // Top Header Bar with Drawer Toggle, Active Title, New Chat, and Clear Chat
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = { scope.launch { drawerState.open() } },
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(InputSurface.copy(alpha = 0.9f))
                        .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(12.dp))
                        .testTag("chat_drawer_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Menu,
                        contentDescription = "Open saved chats",
                        tint = accentColor,
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeSessionTitle,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "ROOM MEMORY · ${sessions.size} CHATS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                letterSpacing = 0.8.sp,
                                fontSize = 9.5.sp,
                            ),
                            color = accentColor.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (lastSpokenEngine != FillerVoiceEngine.ActiveVoiceEngine.IDLE) {
                            val badgeColor = when (lastSpokenEngine) {
                                FillerVoiceEngine.ActiveVoiceEngine.ELEVENLABS -> NeonMint
                                FillerVoiceEngine.ActiveVoiceEngine.GEMINI_LIVE,
                                FillerVoiceEngine.ActiveVoiceEngine.GEMINI_TTS -> accentColor
                                FillerVoiceEngine.ActiveVoiceEngine.ANDROID_FALLBACK -> SignalAmber
                                FillerVoiceEngine.ActiveVoiceEngine.IDLE -> TextMuted
                            }
                            val badgeText = if (
                                lastSpokenEngine == FillerVoiceEngine.ActiveVoiceEngine.ANDROID_FALLBACK &&
                                lastSpokenEngineReason.isNotBlank()
                            ) {
                                "${lastSpokenEngine.label} · ${lastSpokenEngineReason.take(18)}"
                            } else {
                                lastSpokenEngine.label
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(badgeColor.copy(alpha = 0.14f))
                                    .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                    .testTag("active_voice_engine_badge"),
                            ) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = badgeColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onNewChatClicked,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(EmeraldGlowWash)
                        .border(1.dp, EmeraldBorder, RoundedCornerShape(12.dp))
                        .testTag("chat_new_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddComment,
                        contentDescription = "New chat",
                        tint = accentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }

                IconButton(
                    onClick = {
                        if (chronological.isNotEmpty()) {
                            onClearChatsClicked()
                            Toast.makeText(
                                context,
                                context.getString(R.string.chat_cleared_toast),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    enabled = chronological.isNotEmpty(),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (chronological.isNotEmpty()) InputSurface.copy(alpha = 0.9f) else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (chronological.isNotEmpty()) EmeraldSubtleBorder else Color.Transparent,
                            shape = RoundedCornerShape(12.dp),
                        )
                        .testTag("chat_clear_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = stringResource(R.string.chat_clear_button),
                        tint = if (chronological.isNotEmpty()) accentColor else TextMuted.copy(alpha = 0.45f),
                    )
                }
            }

            if (totalItems == 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 24.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(EmeraldGlowWash.copy(alpha = 0.55f))
                                .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(18.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Forum,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.chat_live_empty_title),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = TextPrimary,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.chat_live_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                lineHeight = 20.sp,
                            ),
                            color = TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("live_chat_list"),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(items = chronological, key = { it.id }) { entry ->
                        val msgModelLabel = if (entry.role == TaskMemoryStore.ROLE_ASSISTANT) {
                            remember(entry.id, entry.text, thinkingState.lastResponseModelLabel) {
                                ThinkingStatusStore.getModelLabelForReply(entry.text)
                            }
                        } else {
                            ""
                        }
                        LiveChatBubbleCard(
                            entry = entry,
                            personaName = activePersona.codeName,
                            modelBadgeLabel = msgModelLabel,
                            accentColor = accentColor,
                            isReplaying = replayingMessageId == entry.id,
                            onReplay = { onReplayMessage(entry.id, entry.text) },
                            onCopy = { copyTextToClipboard(context, entry.text) },
                        )
                    }

                    if (showLiveBubble && !streamingReply.isNullOrBlank()) {
                        item(key = "live_streaming_reply") {
                            LiveChatBubbleCard(
                                entry = ChatHistoryEntry(
                                    id = -1L,
                                    role = TaskMemoryStore.ROLE_ASSISTANT,
                                    text = streamingReply,
                                    timestamp = System.currentTimeMillis(),
                                ),
                                personaName = activePersona.codeName,
                                modelBadgeLabel = thinkingState.activeModelLabel,
                                accentColor = accentColor,
                                isLive = true,
                                isReplaying = false,
                                onReplay = {},
                                onCopy = { copyTextToClipboard(context, streamingReply) },
                            )
                        }
                    }
                }
            }

            if (usageAccessNeeded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(AmberWash)
                        .border(1.dp, SignalAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DataUsage,
                        contentDescription = null,
                        tint = SignalAmber,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "स्क्रीन टाइम के लिए Usage Access जरूरी है",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                        ),
                        color = TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { DeviceStatsReader.openUsageAccessSettings(context) },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SignalAmber,
                            contentColor = VoidBlack,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("grant_usage_access_button"),
                    ) {
                        Text(
                            text = "Usage Access अनुमति दें",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 1,
                        )
                    }
                }
            }

            if (notificationAccessNeeded) {
                PermissionActionBanner(
                    icon = Icons.Rounded.NotificationsActive,
                    message = "अनपढ़े मैसेज के लिए Notification Access चाहिए",
                    buttonLabel = "अनुमति दें",
                    testTag = "grant_notification_access_button",
                    onClick = { NotificationRadarService.openNotificationAccessSettings(context) },
                )
            }

            if (exactAlarmNeeded) {
                PermissionActionBanner(
                    icon = Icons.Rounded.Schedule,
                    message = "सटीक समय के लिए Exact Alarm अनुमति दें",
                    buttonLabel = "अनुमति दें",
                    testTag = "grant_exact_alarm_button",
                    onClick = { ScheduledActionManager.openExactAlarmSettings(context) },
                )
            }

            if (waChatState != null) {
                WhatsAppSmartChatCard(
                    state = waChatState!!,
                    accentColor = EmeraldPrimary,
                    onAskReply = {
                        if (chatInput.isNotBlank()) {
                            val msg = WhatsAppChatCoordinator.sendReplyOrFallbackToWhatsApp(context, chatInput)
                            onChatInputChanged("")
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        } else {
                            onChatMicClicked()
                        }
                    },
                    onAiDraftReply = {
                        waScope.launch {
                            WhatsAppChatCoordinator.draftSmartAiReply(context)
                        }
                    },
                    onDraftChanged = { WhatsAppChatCoordinator.updateDraftText(it) },
                    onSendDraft = { text ->
                        val msg = WhatsAppChatCoordinator.sendReplyOrFallbackToWhatsApp(context, text)
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    },
                    onCancelDraft = { WhatsAppChatCoordinator.clearDraft() },
                    onToggleAutoChat = { enabled ->
                        WhatsAppChatCoordinator.toggleAutoChatForActive(context, enabled)
                    },
                    onDismiss = { WhatsAppChatCoordinator.dismiss() },
                )
            }

            LiveThinkingProgressPill(
                thinkingState = thinkingState,
                isStreaming = isStreaming,
                accentColor = accentColor,
            )

            ChatBottomInputBar(
                input = chatInput,
                pendingAttachment = pendingAttachment,
                isListening = isChatListening,
                isSending = isStreaming,
                accentColor = accentColor,
                onInputChanged = onChatInputChanged,
                onPickImageClicked = onPickImageClicked,
                onPickDocumentClicked = onPickDocumentClicked,
                onClearAttachmentClicked = onClearAttachmentClicked,
                onMicClicked = onChatMicClicked,
                onSendClicked = onChatSendClicked,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 10.dp),
            )
        }
    }
}

@Composable
private fun PermissionActionBanner(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    message: String,
    buttonLabel: String,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AmberWash)
            .border(1.dp, SignalAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SignalAmber,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
            ),
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Button(
            onClick = onClick,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = SignalAmber,
                contentColor = VoidBlack,
            ),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier.testTag(testTag),
        ) {
            Text(
                text = buttonLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ChatSessionsDrawerContent(
    sessions: List<ChatSession>,
    activeChatId: String?,
    accentColor: Color,
    onNewChat: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "सेव की गई चैट्स",
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = TextPrimary,
        )
        Text(
            text = "AUTO-TITLED CHAT MEMORY",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.5.sp,
                letterSpacing = 1.sp,
            ),
            color = accentColor.copy(alpha = 0.8f),
        )

        Button(
            onClick = onNewChat,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = EmeraldPrimary,
                contentColor = VoidBlack,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("drawer_new_chat_button"),
        ) {
            Icon(
                imageVector = Icons.Rounded.AddComment,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "+ नई चैट",
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }

        HorizontalDivider(color = EmeraldSubtleBorder)

        if (sessions.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "अभी कोई पुरानी चैट नहीं है।",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                    ),
                    color = TextMuted,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = sessions, key = { it.chatId }) { session ->
                    val isSelected = session.chatId == activeChatId
                    val dateLabel = remember(session.updatedAt) {
                        runCatching {
                            SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(session.updatedAt))
                        }.getOrDefault("")
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) EmeraldGlowWash else PanelElevated.copy(alpha = 0.7f))
                            .border(
                                width = 1.dp,
                                color = if (isSelected) EmeraldPrimary else EmeraldSubtleBorder,
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { onSelectSession(session.chatId) }
                            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChatBubbleOutline,
                            contentDescription = null,
                            tint = if (isSelected) accentColor else TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = session.title.ifBlank { ChatSession.DEFAULT_TITLE },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = NotoSansDevanagariFontFamily,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (dateLabel.isNotBlank()) {
                                Text(
                                    text = dateLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = TextMuted,
                                )
                            }
                        }
                        IconButton(onClick = { onDeleteSession(session.chatId) }) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Delete chat",
                                tint = SignalDanger.copy(alpha = 0.8f),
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
private fun ChatBottomInputBar(
    input: String,
    pendingAttachment: ChatAttachment? = null,
    isListening: Boolean,
    isSending: Boolean,
    accentColor: Color,
    onInputChanged: (String) -> Unit,
    onPickImageClicked: () -> Unit,
    onPickDocumentClicked: () -> Unit,
    onClearAttachmentClicked: () -> Unit,
    onMicClicked: () -> Unit,
    onSendClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canSend = (input.isNotBlank() || pendingAttachment != null) && !isSending
    val pillShape = RoundedCornerShape(28.dp)
    var attachMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (pendingAttachment != null) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(PanelElevated.copy(alpha = 0.96f))
                    .border(1.dp, accentColor.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                    .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)
                    .testTag("chat_attachment_chip"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (pendingAttachment.isImage) Icons.Rounded.Image else Icons.Rounded.Description,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = pendingAttachment.displayName,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
                IconButton(
                    onClick = onClearAttachmentClicked,
                    modifier = Modifier.testTag("chat_attachment_remove"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Remove attachment",
                        tint = TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(pillShape)
                .background(PanelElevated.copy(alpha = 0.96f))
                .border(
                    width = 1.dp,
                    color = if (isListening) SignalDanger.copy(alpha = 0.72f) else accentColor.copy(alpha = 0.34f),
                    shape = pillShape,
                )
                .padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box {
                IconButton(
                    onClick = { attachMenuExpanded = true },
                    modifier = Modifier.testTag("chat_attach_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Attach photo or file",
                        tint = accentColor,
                        modifier = Modifier.size(22.dp),
                    )
                }
                DropdownMenu(
                    expanded = attachMenuExpanded,
                    onDismissRequest = { attachMenuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("फ़ोटो चुनें (Gallery)") },
                        leadingIcon = { Icon(Icons.Rounded.Image, contentDescription = null) },
                        onClick = {
                            attachMenuExpanded = false
                            onPickImageClicked()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("फ़ाइल / PDF चुनें") },
                        leadingIcon = { Icon(Icons.Rounded.AttachFile, contentDescription = null) },
                        onClick = {
                            attachMenuExpanded = false
                            onPickDocumentClicked()
                        },
                    )
                }
            }

            OutlinedTextField(
                value = input,
                onValueChange = onInputChanged,
                placeholder = {
                    Text(
                        text = stringResource(R.string.chat_input_placeholder),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontSize = 14.sp,
                        ),
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (canSend) onSendClicked()
                    },
                ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontSize = 14.5.sp,
                    color = TextPrimary,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    cursorColor = accentColor,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("chat_input_field"),
            )

            IconButton(
                onClick = onMicClicked,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        if (isListening) SignalDanger.copy(alpha = 0.22f) else accentColor.copy(alpha = 0.14f),
                    )
                    .testTag("chat_mic_button"),
            ) {
                Icon(
                    imageVector = if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = stringResource(R.string.chat_mic_desc),
                    tint = if (isListening) SignalDanger else accentColor,
                    modifier = Modifier.size(22.dp),
                )
            }

            IconButton(
                onClick = {
                    if (canSend) onSendClicked()
                },
                enabled = canSend,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        if (canSend) accentColor else TextMuted.copy(alpha = 0.18f),
                    )
                    .testTag("chat_send_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = stringResource(R.string.chat_send_desc),
                    tint = if (canSend) VoidBlack else TextMuted.copy(alpha = 0.6f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun LiveThinkingProgressPill(
    thinkingState: ThinkingStatusState,
    isStreaming: Boolean = false,
    accentColor: Color = NeonMint,
) {
    val visible = thinkingState.isActive || isStreaming
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        val text = when {
            thinkingState.isActive && thinkingState.compactTrailText.isNotBlank() ->
                thinkingState.compactTrailText
            else -> "समझ रहा हूँ..."
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(PanelElevated.copy(alpha = 0.94f))
                .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp)
                .testTag("live_thinking_progress_pill"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = accentColor,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.5.sp,
                ),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(accentColor.copy(alpha = 0.14f))
                    .border(1.dp, accentColor.copy(alpha = 0.40f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = thinkingState.activeModelLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = accentColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LiveChatBubbleCard(
    entry: ChatHistoryEntry,
    personaName: String,
    modelBadgeLabel: String = "",
    accentColor: Color,
    isLive: Boolean = false,
    isReplaying: Boolean = false,
    onReplay: () -> Unit = {},
    onCopy: () -> Unit,
) {
    val isUser = entry.role == TaskMemoryStore.ROLE_USER
    val timeLabel = remember(entry.timestamp, isLive) {
        if (isLive) {
            "LIVE"
        } else {
            runCatching {
                SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(entry.timestamp))
            }.getOrDefault("")
        }
    }

    if (isUser) {
        val userShape = RoundedCornerShape(
            topStart = 20.dp,
            topEnd = 20.dp,
            bottomStart = 20.dp,
            bottomEnd = 6.dp,
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 312.dp)
                    .clip(userShape)
                    .background(EmeraldGlowWash.copy(alpha = 0.78f))
                    .border(1.dp, EmeraldBorder, userShape)
                    .padding(start = 15.dp, end = 6.dp, top = 10.dp, bottom = 2.dp)
                    .testTag("chat_live_item_${entry.id}"),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SelectionContainer {
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontSize = 14.5.sp,
                            lineHeight = 21.sp,
                        ),
                        color = TextPrimary,
                        modifier = Modifier.padding(end = 9.dp),
                    )
                }
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (timeLabel.isNotBlank()) {
                        Text(
                            text = timeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = NeonMint.copy(alpha = 0.78f),
                        )
                    }
                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.testTag("chat_copy_user_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.chat_copy_button),
                            tint = NeonMint.copy(alpha = 0.85f),
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
    } else {
        // Gemini-style clean full-width AI response surface with sparkle header + Speaker & Copy actions
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(PanelSolid.copy(alpha = 0.56f))
                .border(1.dp, accentColor.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 4.dp)
                .testTag(if (isLive) "chat_streaming_bubble" else "chat_live_item_${entry.id}"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.16f))
                        .border(1.dp, accentColor.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = personaName,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                    ),
                    color = accentColor,
                )
                if (timeLabel.isNotBlank()) {
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = if (isLive) FontWeight.Bold else FontWeight.Normal,
                        ),
                        color = if (isLive) NeonMint else TextMuted,
                    )
                }
            }

            FormattedDakshResponseText(
                rawText = entry.text,
                textColor = TextPrimary,
                accentColor = accentColor,
                baseStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontSize = 15.sp,
                    lineHeight = 23.sp,
                ),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (modelBadgeLabel.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(accentColor.copy(alpha = 0.12f))
                            .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                            .testTag("chat_model_badge_${entry.id}"),
                    ) {
                        Text(
                            text = modelBadgeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = NeonMint,
                            maxLines = 1,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onReplay,
                        enabled = !isLive && entry.text.isNotBlank(),
                        modifier = Modifier.testTag(if (isLive) "chat_speak_streaming" else "chat_speak_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = if (isReplaying) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = if (isReplaying) "Stop speaking" else "Speak message aloud",
                            tint = when {
                                isLive -> TextMuted.copy(alpha = 0.35f)
                                isReplaying -> SignalDanger
                                else -> accentColor.copy(alpha = 0.9f)
                            },
                            modifier = Modifier.size(19.dp),
                        )
                    }

                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.testTag(if (isLive) "chat_copy_streaming" else "chat_copy_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.chat_copy_button),
                            tint = accentColor.copy(alpha = 0.85f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun copyTextToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("DAKSH", text))
    Toast.makeText(
        context,
        context.getString(R.string.chat_copied_toast),
        Toast.LENGTH_SHORT,
    ).show()
}

@Composable
private fun WhatsAppSmartChatCard(
    state: ActiveWhatsAppChatState,
    accentColor: Color,
    onAskReply: () -> Unit,
    onAiDraftReply: () -> Unit,
    onDraftChanged: (String) -> Unit,
    onSendDraft: (String) -> Unit,
    onCancelDraft: () -> Unit,
    onToggleAutoChat: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(PanelSolid.copy(alpha = 0.94f))
            .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(12.dp)
            .testTag("whatsapp_smart_chat_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val channelTitle = if (state.packageName == com.daksh.assistant.notifications.NotificationRadarStore.PKG_GMAIL) {
                "Gmail • ${state.senderName}"
            } else {
                "WhatsApp • ${state.senderName}"
            }
            Text(
                text = channelTitle,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = accentColor,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("whatsapp_smart_chat_dismiss"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss WhatsApp quick reply",
                    tint = TextMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (state.lastIncomingText.isNotBlank()) {
            Text(
                text = state.lastIncomingText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onAskReply,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("whatsapp_ask_reply_btn"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PanelElevated,
                    contentColor = TextPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "पूछकर रिप्लाई करो",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = onAiDraftReply,
                enabled = !state.isDrafting,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("whatsapp_ai_reply_btn"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor.copy(alpha = 0.22f),
                    contentColor = accentColor,
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = if (state.isDrafting) "बना रहा हूँ..." else "समझकर रिप्लाई (AI)",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (state.draftReplyText.isNotBlank()) {
            OutlinedTextField(
                value = state.draftReplyText,
                onValueChange = onDraftChanged,
                singleLine = false,
                maxLines = 3,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    color = TextPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("whatsapp_draft_input"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(
                    onClick = onCancelDraft,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = TextMuted)
                }
                Button(
                    onClick = { onSendDraft(state.draftReplyText) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("whatsapp_send_draft_btn"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = VoidBlack,
                    ),
                ) {
                    Text("Send", fontWeight = FontWeight.Bold)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (state.statusNote.isNotBlank()) state.statusNote else "Auto-Chat Mode (${state.senderName})",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextSecondary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Switch(
                checked = state.autoChatEnabled,
                onCheckedChange = onToggleAutoChat,
                modifier = Modifier.testTag("whatsapp_auto_chat_switch"),
            )
        }
    }
}
