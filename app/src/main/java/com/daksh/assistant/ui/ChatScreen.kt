package com.daksh.assistant.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.memory.ChatHistoryEntry
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
    chats: List<ChatHistoryEntry>,
    streamingReply: String?,
    isStreaming: Boolean,
    chatInput: String = "",
    isChatListening: Boolean = false,
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    onClearChatsClicked: () -> Unit,
    onChatInputChanged: (String) -> Unit = {},
    onChatMicClicked: () -> Unit = {},
    onChatSendClicked: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val accentColor = remember(activePersona.secondaryColorHex) {
        Color(activePersona.secondaryColorHex)
    }

    // Store returns newest-first (DESC); show chronological oldest-top -> newest-bottom
    val chronological = remember(chats) { chats.asReversed() }
    val showLiveBubble = isStreaming &&
        !streamingReply.isNullOrBlank() &&
        chronological.lastOrNull()?.let { it.role != TaskMemoryStore.ROLE_ASSISTANT || it.text != streamingReply } != false

    val totalItems = chronological.size + if (showLiveBubble) 1 else 0

    LaunchedEffect(totalItems, streamingReply?.length) {
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 16.dp),
    ) {
        // Top Header Bar with Clear Chat action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.chat_screen_title),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.chat_screen_subtitle),
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 1.2.sp,
                        fontSize = 10.sp,
                    ),
                    color = accentColor.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(
                onClick = {
                    if (chats.isNotEmpty()) {
                        onClearChatsClicked()
                        Toast.makeText(
                            context,
                            context.getString(R.string.chat_cleared_toast),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                enabled = chats.isNotEmpty(),
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (chats.isNotEmpty()) InputSurface.copy(alpha = 0.9f) else Color.Transparent)
                    .border(
                        width = 1.dp,
                        color = if (chats.isNotEmpty()) EmeraldSubtleBorder else Color.Transparent,
                        shape = RoundedCornerShape(12.dp),
                    )
                    .testTag("chat_clear_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = stringResource(R.string.chat_clear_button),
                    tint = if (chats.isNotEmpty()) accentColor else TextMuted.copy(alpha = 0.45f),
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
                    LiveChatBubbleCard(
                        entry = entry,
                        accentColor = accentColor,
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
                            accentColor = accentColor,
                            isLive = true,
                            onCopy = { copyTextToClipboard(context, streamingReply) },
                        )
                    }
                }
            }
        }

        ChatBottomInputBar(
            input = chatInput,
            isListening = isChatListening,
            isSending = isStreaming,
            accentColor = accentColor,
            onInputChanged = onChatInputChanged,
            onMicClicked = onChatMicClicked,
            onSendClicked = onChatSendClicked,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 10.dp),
        )
    }
}

@Composable
private fun ChatBottomInputBar(
    input: String,
    isListening: Boolean,
    isSending: Boolean,
    accentColor: Color,
    onInputChanged: (String) -> Unit,
    onMicClicked: () -> Unit,
    onSendClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canSend = input.isNotBlank() && !isSending
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(InputSurface.copy(alpha = 0.96f))
            .border(
                width = 1.dp,
                color = if (isListening) SignalDanger.copy(alpha = 0.65f) else accentColor.copy(alpha = 0.35f),
                shape = RoundedCornerShape(22.dp),
            )
            .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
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

@Composable
private fun LiveChatBubbleCard(
    entry: ChatHistoryEntry,
    accentColor: Color,
    isLive: Boolean = false,
    onCopy: () -> Unit,
) {
    val isUser = entry.role == TaskMemoryStore.ROLE_USER
    val roleLabel = stringResource(
        if (isUser) R.string.chat_role_user else R.string.chat_role_assistant,
    )
    val timeLabel = remember(entry.timestamp, isLive) {
        if (isLive) {
            "LIVE"
        } else {
            runCatching {
                SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(entry.timestamp))
            }.getOrDefault("")
        }
    }
    val bubbleShape = RoundedCornerShape(
        topStart = 16.dp,
        topEnd = 16.dp,
        bottomStart = if (isUser) 16.dp else 4.dp,
        bottomEnd = if (isUser) 4.dp else 16.dp,
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = if (isUser) 300.dp else 360.dp)
                .clip(bubbleShape)
                .background(
                    if (isUser) EmeraldGlowWash.copy(alpha = 0.72f) else InputSurface.copy(alpha = 0.94f),
                )
                .border(
                    width = 1.dp,
                    color = if (isUser) EmeraldBorder else accentColor.copy(alpha = 0.28f),
                    shape = bubbleShape,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag(if (isLive) "chat_streaming_bubble" else "chat_live_item_${entry.id}"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = roleLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (isUser) NeonMint else accentColor,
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

                if (!isUser) {
                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.testTag(if (isLive) "chat_copy_streaming" else "chat_copy_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.chat_copy_button),
                            tint = accentColor.copy(alpha = 0.9f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (isUser) {
                Text(
                    text = entry.text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 14.5.sp,
                        lineHeight = 21.sp,
                    ),
                    color = TextPrimary,
                )
            } else {
                FormattedDakshResponseText(
                    rawText = entry.text,
                    textColor = TextPrimary,
                    accentColor = accentColor,
                    baseStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 14.5.sp,
                        lineHeight = 22.sp,
                    ),
                )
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
