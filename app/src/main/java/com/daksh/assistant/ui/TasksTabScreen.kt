package com.daksh.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daksh.assistant.memory.ChatHistoryEntry
import com.daksh.assistant.memory.TaskLogEntry
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.scheduler.ScheduledAction
import com.daksh.assistant.scheduler.ScheduledActionManager
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TasksSection {
    CHAT_HISTORY,
    TASK_LOG,
}

@Composable
fun TasksTabScreen(
    tasks: List<TaskLogEntry>,
    chats: List<ChatHistoryEntry> = emptyList(),
    pendingScheduledActions: List<ScheduledAction> = emptyList(),
    onCancelScheduledAction: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedSection by rememberSaveable { mutableStateOf(TasksSection.CHAT_HISTORY) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 580.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Compact screen header
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.tasks_screen_title),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = EmeraldPrimary,
                )
                Text(
                    text = stringResource(R.string.tasks_screen_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                )
            }

            // Compact "शेड्यूल किए गए काम" section for pending AlarmManager actions
            if (pendingScheduledActions.isNotEmpty()) {
                ScheduledActionsSection(
                    items = pendingScheduledActions,
                    onCancel = onCancelScheduledAction,
                )
            }

            // Segmented toggle between "चैट हिस्ट्री" and "टास्क लॉग"
            TasksSectionToggle(
                selected = selectedSection,
                onSelect = { selectedSection = it },
            )

            when (selectedSection) {
                TasksSection.CHAT_HISTORY -> {
                    if (chats.isEmpty()) {
                        EmptySectionPanel(
                            icon = Icons.Rounded.ChatBubbleOutline,
                            title = stringResource(R.string.chat_empty_title),
                            subtitle = stringResource(R.string.chat_empty_subtitle),
                            testTag = "chat_history_empty_state",
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("chat_history_list"),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(bottom = 16.dp),
                        ) {
                            items(items = chats, key = { it.id }) { entry ->
                                ChatHistoryCard(entry = entry)
                            }
                        }
                    }
                }

                TasksSection.TASK_LOG -> {
                    if (tasks.isEmpty()) {
                        EmptySectionPanel(
                            icon = Icons.Rounded.History,
                            title = stringResource(R.string.tasks_empty_title),
                            subtitle = stringResource(R.string.tasks_empty_subtitle),
                            testTag = "tasks_empty_state",
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("tasks_list"),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(bottom = 16.dp),
                        ) {
                            items(items = tasks, key = { it.id }) { entry ->
                                TaskLogCard(entry = entry)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduledActionsSection(
    items: List<ScheduledAction>,
    onCancel: (Long) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.88f))
            .border(1.dp, EmeraldBorder, RoundedCornerShape(14.dp))
            .padding(12.dp)
            .testTag("scheduled_actions_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = null,
                tint = NeonMint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "शेड्यूल किए गए काम (${items.size})",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = NeonMint,
            )
        }
        items.forEach { action ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PanelSolid.copy(alpha = 0.85f))
                    .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(10.dp))
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                    .testTag("scheduled_item_${action.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = action.displayLabel,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${action.type.labelHi} • ${ScheduledActionManager.formatTimeHi(action.triggerAtMillis)}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                        ),
                        color = SignalAmber,
                        maxLines = 1,
                    )
                }
                TextButton(
                    onClick = { onCancel(action.id) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cancel_scheduled_${action.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "रद्द करें",
                        tint = SignalDanger,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = SignalDanger,
                    )
                }
            }
        }
    }
}

@Composable
private fun TasksSectionToggle(
    selected: TasksSection,
    onSelect: (TasksSection) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PanelSolid.copy(alpha = 0.85f))
            .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(14.dp))
            .padding(4.dp)
            .testTag("tasks_section_toggle"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ToggleSegmentButton(
            label = stringResource(R.string.tasks_tab_chat_history),
            isSelected = selected == TasksSection.CHAT_HISTORY,
            onClick = { onSelect(TasksSection.CHAT_HISTORY) },
            testTag = "toggle_chat_history",
            modifier = Modifier.weight(1f),
        )
        ToggleSegmentButton(
            label = stringResource(R.string.tasks_tab_task_log),
            isSelected = selected == TasksSection.TASK_LOG,
            onClick = { onSelect(TasksSection.TASK_LOG) },
            testTag = "toggle_task_log",
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ToggleSegmentButton(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (isSelected) EmeraldPrimary else PanelSolid.copy(alpha = 0f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(testTag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (isSelected) VoidBlack else TextSecondary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EmptySectionPanel(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    testTag: String,
) {
    HudPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = NeonMint.copy(alpha = 0.7f),
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextMuted,
            )
        }
    }
}

@Composable
private fun ChatHistoryCard(entry: ChatHistoryEntry) {
    val isUser = entry.role == TaskMemoryStore.ROLE_USER
    val timeLabel = formatTaskTime(entry.timestamp)
    val roleLabel = stringResource(
        if (isUser) R.string.chat_role_user else R.string.chat_role_assistant,
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(
                    RoundedCornerShape(
                        topStart = 14.dp,
                        topEnd = 14.dp,
                        bottomStart = if (isUser) 14.dp else 4.dp,
                        bottomEnd = if (isUser) 4.dp else 14.dp,
                    ),
                )
                .background(if (isUser) EmeraldGlowWash.copy(alpha = 0.75f) else InputSurface.copy(alpha = 0.94f))
                .border(
                    width = 1.dp,
                    color = if (isUser) EmeraldBorder else EmeraldSubtleBorder,
                    shape = RoundedCornerShape(
                        topStart = 14.dp,
                        topEnd = 14.dp,
                        bottomStart = if (isUser) 14.dp else 4.dp,
                        bottomEnd = if (isUser) 4.dp else 14.dp,
                    ),
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("chat_item_${entry.id}"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                    color = if (isUser) NeonMint else EmeraldPrimary,
                )
                if (timeLabel.isNotBlank()) {
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = TextMuted,
                    )
                }
            }
            if (isUser) {
                Text(
                    text = entry.text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    ),
                    color = TextPrimary,
                )
            } else {
                FormattedDakshResponseText(
                    rawText = entry.text,
                    textColor = TextPrimary,
                    accentColor = EmeraldPrimary,
                    baseStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = NotoSansDevanagariFontFamily,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    ),
                )
            }
        }
    }
}

@Composable
private fun TaskLogCard(entry: TaskLogEntry) {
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

    val timeLabel = formatTaskTime(entry.updatedAt)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InputSurface.copy(alpha = 0.9f))
            .border(1.dp, EmeraldSubtleBorder, RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag("task_item_${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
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
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
            )
        }

        Text(
            text = entry.goal,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            ),
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(modifier = Modifier.height(1.dp))

        Text(
            text = entry.lastAction,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = NotoSansDevanagariFontFamily,
            ),
            color = TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatTaskTime(timestampMs: Long): String = try {
    SimpleDateFormat("HH:mm · dd MMM", Locale.getDefault()).format(Date(timestampMs))
} catch (_: Exception) {
    ""
}
