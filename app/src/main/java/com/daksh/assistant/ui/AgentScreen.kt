package com.daksh.assistant.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daksh.assistant.agent.AgentRunStatus
import com.daksh.assistant.agent.AgentStepStatus
import com.daksh.assistant.agent.AgentTimelineStep
import com.daksh.assistant.agent.AgentTimelineUiState
import com.daksh.assistant.agent.ThinkingStatusStore
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.DangerWash
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.PanelSolid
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
fun AgentScreen(
    timelineState: AgentTimelineUiState,
    inlineReplyInput: String,
    isPromptListening: Boolean,
    isReplyListening: Boolean,
    voiceError: String? = null,
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    onPromptChanged: (String) -> Unit,
    onPromptMicClicked: () -> Unit,
    onStartClicked: () -> Unit,
    onStopClicked: () -> Unit,
    onInlineReplyChanged: (String) -> Unit,
    onInlineReplyMicClicked: () -> Unit,
    onInlineReplySubmit: () -> Unit,
    onQuickConfirmBlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val personaPrimary = Color(activePersona.primaryColorHex)
    val personaSecondary = Color(activePersona.secondaryColorHex)
    val isActiveRun = timelineState.runStatus == AgentRunStatus.RUNNING ||
        timelineState.runStatus == AgentRunStatus.WAITING_FOR_YOU
    val thinkingState by ThinkingStatusStore.state.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()
    LaunchedEffect(timelineState.steps.size) {
        if (timelineState.steps.isNotEmpty()) {
            listState.animateScrollToItem(timelineState.steps.lastIndex)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header: "ऑटो टास्क एजेंट" + subtle status chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.agent_header_title),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = personaPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.agent_header_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                AgentStatusChip(
                    status = timelineState.runStatus,
                    personaPrimary = personaPrimary,
                )
            }

            // Task Input Bar: multi-line prompt + Mic + START / STOP button
            HudPanel(
                borderColor = personaPrimary.copy(alpha = 0.34f),
                accentColor = personaPrimary,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        OutlinedTextField(
                            value = timelineState.taskPrompt,
                            onValueChange = onPromptChanged,
                            enabled = !isActiveRun,
                            minLines = 2,
                            maxLines = 4,
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.agent_prompt_placeholder),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = NotoSansDevanagariFontFamily,
                                    ),
                                    color = TextMuted,
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontSize = 14.sp,
                                color = TextPrimary,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = personaPrimary,
                                unfocusedBorderColor = EmeraldSubtleBorder,
                                disabledBorderColor = EmeraldSubtleBorder.copy(alpha = 0.5f),
                                focusedContainerColor = InputSurface,
                                unfocusedContainerColor = InputSurface,
                                disabledContainerColor = InputSurface.copy(alpha = 0.65f),
                                cursorColor = personaPrimary,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("agent_prompt_input"),
                        )

                        FilledTonalIconButton(
                            onClick = onPromptMicClicked,
                            enabled = !isActiveRun,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (isPromptListening) AmberWash else PanelElevated,
                                contentColor = if (isPromptListening) SignalAmber else personaPrimary,
                            ),
                            modifier = Modifier
                                .size(52.dp)
                                .border(
                                    width = 1.dp,
                                    color = if (isPromptListening) {
                                        SignalAmber.copy(alpha = 0.7f)
                                    } else {
                                        personaPrimary.copy(alpha = 0.35f)
                                    },
                                    shape = CircleShape,
                                )
                                .testTag("agent_prompt_mic_button"),
                        ) {
                            Icon(
                                imageVector = if (isPromptListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = stringResource(R.string.agent_mic_desc),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    if (!voiceError.isNullOrBlank()) {
                        Text(
                            text = voiceError,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                            ),
                            color = SignalDanger,
                        )
                    }

                    Button(
                        onClick = {
                            if (isActiveRun) onStopClicked() else onStartClicked()
                        },
                        enabled = isActiveRun || timelineState.taskPrompt.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isActiveRun) SignalDanger else personaPrimary,
                            contentColor = if (isActiveRun) TextPrimary else VoidBlack,
                            disabledContainerColor = PanelElevated,
                            disabledContentColor = TextMuted,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("agent_start_stop_button"),
                    ) {
                        Icon(
                            imageVector = if (isActiveRun) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (isActiveRun) R.string.agent_stop_button else R.string.agent_start_button,
                            ),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                            ),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            // Live autonomous thinking / progress trail pill
            LiveThinkingProgressPill(
                thinkingState = thinkingState,
                isStreaming = isActiveRun && !thinkingState.isActive,
                accentColor = personaPrimary,
            )

            // Inline Human-In-The-Loop Reply Box when paused for user decision or safety confirmation
            AnimatedVisibility(
                visible = timelineState.pendingQuestion != null,
                enter = fadeIn(tween(220)) + expandVertically(tween(220)),
                exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
            ) {
                val questionText = timelineState.pendingQuestion.orEmpty()
                val accentColor = if (timelineState.isBlockedSensitive) SignalDanger else SignalAmber
                val washColor = if (timelineState.isBlockedSensitive) DangerWash else AmberWash

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(PanelSolid.copy(alpha = 0.94f))
                        .background(washColor.copy(alpha = 0.45f))
                        .border(1.5.dp, accentColor.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                        .padding(14.dp)
                        .testTag("agent_inline_reply_box"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (timelineState.isBlockedSensitive) {
                                Icons.Rounded.Security
                            } else {
                                Icons.Rounded.QuestionAnswer
                            },
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(
                                if (timelineState.isBlockedSensitive) {
                                    R.string.agent_blocked_label
                                } else {
                                    R.string.agent_waiting_label
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = accentColor,
                        )
                    }

                    Text(
                        text = questionText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 21.sp,
                        ),
                        color = TextPrimary,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = inlineReplyInput,
                            onValueChange = onInlineReplyChanged,
                            singleLine = true,
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.agent_reply_placeholder),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = NotoSansDevanagariFontFamily,
                                    ),
                                    color = TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                color = TextPrimary,
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { onInlineReplySubmit() }),
                            shape = RoundedCornerShape(10.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = accentColor,
                                unfocusedBorderColor = accentColor.copy(alpha = 0.4f),
                                focusedContainerColor = InputSurface,
                                unfocusedContainerColor = InputSurface,
                                cursorColor = accentColor,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("agent_inline_reply_input"),
                        )

                        FilledTonalIconButton(
                            onClick = onInlineReplyMicClicked,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (isReplyListening) AmberWash else PanelElevated,
                                contentColor = if (isReplyListening) SignalAmber else accentColor,
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .border(
                                    width = 1.dp,
                                    color = accentColor.copy(alpha = 0.5f),
                                    shape = CircleShape,
                                )
                                .testTag("agent_inline_reply_mic_button"),
                        ) {
                            Icon(
                                imageVector = if (isReplyListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = stringResource(R.string.agent_reply_mic_desc),
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        FilledTonalIconButton(
                            onClick = onInlineReplySubmit,
                            enabled = inlineReplyInput.isNotBlank(),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = accentColor,
                                contentColor = VoidBlack,
                                disabledContainerColor = PanelElevated,
                                disabledContentColor = TextMuted,
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("agent_inline_reply_send_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = stringResource(R.string.agent_reply_send_button),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    if (timelineState.isBlockedSensitive) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = onQuickConfirmBlocked,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("agent_confirm_done_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = SignalEmerald,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.agent_confirm_done_button),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontFamily = NotoSansDevanagariFontFamily,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    color = SignalEmerald,
                                )
                            }
                        }
                    }
                }
            }

            // Timeline section label
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoFixHigh,
                        contentDescription = null,
                        tint = personaSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.agent_timeline_title),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = TextSecondary,
                    )
                }
                if (timelineState.steps.isNotEmpty()) {
                    HudMetaBadge(
                        text = timelineState.activeModelBadge,
                        accentColor = TealCyan,
                        textColor = NeonMint,
                    )
                }
            }

            // Live Step Timeline List
            if (timelineState.steps.isEmpty()) {
                AgentEmptyTimelineCard(personaPrimary = personaPrimary)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("agent_timeline_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(items = timelineState.steps, key = { it.id }) { step ->
                        AgentStepTimelineCard(
                            step = step,
                            personaPrimary = personaPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentStatusChip(
    status: AgentRunStatus,
    personaPrimary: Color,
    modifier: Modifier = Modifier,
) {
    val (accent, wash) = when (status) {
        AgentRunStatus.READY -> TextSecondary to PanelElevated
        AgentRunStatus.RUNNING -> personaPrimary to personaPrimary.copy(alpha = 0.16f)
        AgentRunStatus.WAITING_FOR_YOU -> SignalAmber to AmberWash
        AgentRunStatus.DONE -> SignalEmerald to EmeraldGlowWash
    }

    val animatedAccent by animateColorAsState(
        targetValue = accent,
        animationSpec = tween(240),
        label = "agent_status_accent",
    )
    val animatedWash by animateColorAsState(
        targetValue = wash,
        animationSpec = tween(240),
        label = "agent_status_wash",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "agent_chip_dot")
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (status == AgentRunStatus.RUNNING || status == AgentRunStatus.WAITING_FOR_YOU) {
            0.25f
        } else {
            1f
        },
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "agent_dot_alpha",
    )

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(animatedWash)
            .border(1.dp, animatedAccent.copy(alpha = 0.48f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .testTag("agent_status_chip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(animatedAccent.copy(alpha = dotAlpha)),
        )
        Text(
            text = status.badgeText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = animatedAccent,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun AgentStepTimelineCard(
    step: AgentTimelineStep,
    personaPrimary: Color,
) {
    val statusColor = when (step.status) {
        AgentStepStatus.RUNNING -> personaPrimary
        AgentStepStatus.COMPLETED -> SignalEmerald
        AgentStepStatus.NEED_USER_INPUT -> SignalAmber
        AgentStepStatus.BLOCKED -> SignalDanger
    }

    val modelBadgeAccent = when {
        step.modelBadge.contains("31B", ignoreCase = true) -> SignalAmber
        step.modelBadge.contains("3.8", ignoreCase = true) ||
            step.modelBadge.contains("Flash", ignoreCase = true) -> SignalDanger
        else -> TealCyan
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        InputSurface.copy(alpha = 0.94f),
                        PanelSolid.copy(alpha = 0.92f),
                    ),
                ),
            )
            .border(
                width = 1.dp,
                color = if (step.status == AgentStepStatus.RUNNING) {
                    personaPrimary.copy(alpha = 0.55f)
                } else {
                    statusColor.copy(alpha = 0.28f)
                },
                shape = RoundedCornerShape(14.dp),
            )
            .padding(14.dp)
            .testTag("agent_step_card_${step.stepNumber}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HudMetaBadge(
                    text = stringResource(R.string.task_step_badge, step.stepNumber),
                    accentColor = EmeraldBorder,
                    textColor = TextPrimary,
                )
                HudMetaBadge(
                    text = step.status.hindiLabel,
                    accentColor = statusColor,
                    textColor = statusColor,
                )
            }

            HudMetaBadge(
                text = step.modelBadge,
                accentColor = modelBadgeAccent,
                textColor = modelBadgeAccent,
            )
        }

        FormattedDakshResponseText(
            rawText = step.narration,
            textColor = TextPrimary,
            accentColor = personaPrimary,
            baseStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = NotoSansDevanagariFontFamily,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        )
    }
}

@Composable
private fun AgentEmptyTimelineCard(personaPrimary: Color) {
    HudPanel(
        borderColor = EmeraldSubtleBorder,
        accentColor = personaPrimary,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("agent_timeline_empty"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.RocketLaunch,
                contentDescription = null,
                tint = personaPrimary.copy(alpha = 0.78f),
                modifier = Modifier.size(34.dp),
            )
            val userTitle by UserPrefs.userTitleFlow.collectAsStateWithLifecycle()
            Text(
                text = stringResource(R.string.agent_timeline_empty_title, userTitle),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = TextPrimary,
            )
            Text(
                text = stringResource(R.string.agent_timeline_empty_subtitle),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = NotoSansDevanagariFontFamily,
                ),
                color = TextMuted,
            )
        }
    }
}
