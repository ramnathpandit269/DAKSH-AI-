package com.daksh.assistant.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SpaceGroteskFontFamily
import com.daksh.assistant.ui.theme.TealCyan
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R

@Composable
fun HomeTabScreen(
    uiState: DakshUiState,
    activePersona: PersonaConfig = PersonaRegistry.getActivePersona(),
    isLiveMode: Boolean,
    isTaskModeActive: Boolean = false,
    orbAmplitude: Float,
    onMicClicked: () -> Unit,
    onToggleLiveMode: () -> Unit,
    onTaskModeClicked: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val orbMode = when {
        uiState.voiceError != null -> OrbMode.ERROR
        uiState.isSpeaking -> OrbMode.SPEAKING
        uiState.isListening -> OrbMode.LISTENING
        uiState.isWakeBurst && uiState.cinematicOrbDance -> OrbMode.WAKE_BURST
        uiState.isAskingBrain ||
            uiState.brainStatus == GeminiBrainClient.STATUS_THINKING ||
            uiState.brainStatus == GeminiBrainClient.STATUS_RETRYING -> OrbMode.THINKING
        isLiveMode -> OrbMode.LIVE
        else -> OrbMode.IDLE
    }

    val streamedReply = uiState.brainAction?.replyHi?.takeIf { it.isNotBlank() }
    val statusText = when {
        uiState.voiceError != null -> uiState.voiceError
        uiState.isListening -> stringResource(R.string.home_listening_status)
        uiState.isAskingBrain && streamedReply != null -> streamedReply
        uiState.isSpeaking -> streamedReply ?: stringResource(R.string.home_speaking_status)
        uiState.brainStatus == GeminiBrainClient.STATUS_RETRYING -> stringResource(R.string.home_retrying_status)
        uiState.isAskingBrain -> stringResource(R.string.home_thinking_status)
        isLiveMode -> stringResource(R.string.home_live_status)
        streamedReply != null -> streamedReply
        uiState.brainInput.isNotBlank() -> uiState.brainInput
        else -> stringResource(R.string.home_ready_status)
    }

    val statusColor = when {
        uiState.voiceError != null -> SignalDanger
        uiState.isListening -> SignalAmber
        uiState.isSpeaking -> NeonMint
        uiState.brainStatus == GeminiBrainClient.STATUS_RETRYING -> SignalAmber
        uiState.isAskingBrain -> NeonMint
        isLiveMode -> EmeraldPrimary
        else -> TextPrimary
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Minimal, clutter-free top brand mark
            Column(
                modifier = Modifier.padding(top = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = activePersona.hindiName,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 26.sp,
                        ),
                        color = Color(activePersona.primaryColorHex),
                    )
                    Text(
                        text = activePersona.codeName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            letterSpacing = 3.sp,
                        ),
                        color = TextSecondary,
                    )
                }

                // Keep API setup strictly inside Settings; Home always shows clean READY/online state.
                val homePillState = if (uiState.reactorState == ReactorState.KEY_REQUIRED) {
                    ReactorState.READY
                } else {
                    uiState.reactorState
                }
                StatusPill(
                    reactorState = homePillState,
                    modifier = Modifier.testTag("home_status_pill"),
                )
            }

            // Centerpiece 3D Rotating Emerald Orb + minimal status line directly below
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Daksh3DOrb(
                    mode = orbMode,
                    amplitude = orbAmplitude,
                    persona = activePersona,
                    cinematicDanceEnabled = uiState.cinematicOrbDance,
                    lowBatteryMode = false,
                    modifier = Modifier
                        .fillMaxWidth(0.76f)
                        .widthIn(max = 290.dp)
                        .aspectRatio(1f)
                        .testTag("daksh_3d_orb"),
                )

                Spacer(modifier = Modifier.height(14.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 156.dp)
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 17.sp,
                            lineHeight = 25.sp,
                        ),
                        color = statusColor,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .testTag("home_status_text"),
                    )
                }

                AnimatedVisibility(
                    visible = uiState.brainInput.isNotBlank() &&
                        statusText != uiState.brainInput &&
                        uiState.voiceError == null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Text(
                        text = "\"${uiState.brainInput}\"",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                        ),
                        color = TextMuted,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(top = 8.dp, start = 16.dp, end = 16.dp)
                            .testTag("home_transcript_text"),
                    )
                }
            }

            // Bottom Action Dock: Compact TASK pill + Round glowing Mic button + LIVE pill button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 26.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TaskPillButton(
                    isActive = isTaskModeActive,
                    onClick = onTaskModeClicked,
                )

                Spacer(modifier = Modifier.width(12.dp))

                GlowingMicDockButton(
                    isListening = uiState.isListening,
                    onClick = onMicClicked,
                )

                Spacer(modifier = Modifier.width(12.dp))

                LivePillButton(
                    isLiveMode = isLiveMode,
                    onClick = onToggleLiveMode,
                )
            }
        }
    }
}

@Composable
private fun GlowingMicDockButton(
    isListening: Boolean,
    onClick: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "mic_pulse")
    val pulseScale by infinite.animateFloat(
        initialValue = 1f,
        targetValue = if (isListening) 1.09f else 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isListening) 550 else 1800),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "mic_scale",
    )

    val desc = stringResource(
        if (isListening) R.string.stop_listening_desc else R.string.mic_content_desc,
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(76.dp)
            .scale(pulseScale),
    ) {
        // Soft outer halo ring
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            (if (isListening) SignalAmber else EmeraldPrimary).copy(alpha = 0.34f),
                            (if (isListening) SignalAmber else TealCyan).copy(alpha = 0f),
                        ),
                    ),
                ),
        )

        // Clickable main round mic button (64dp >= 48dp touch target)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(
                    brush = if (isListening) {
                        Brush.linearGradient(listOf(SignalAmber, SignalAmber.copy(alpha = 0.85f)))
                    } else {
                        Brush.linearGradient(listOf(EmeraldPrimary, NeonMint, TealCyan))
                    },
                )
                .border(
                    width = 1.5.dp,
                    color = if (isListening) SignalAmber else NeonMint,
                    shape = CircleShape,
                )
                .clickable(onClick = onClick)
                .semantics { contentDescription = desc }
                .testTag("home_mic_button"),
        ) {
            Icon(
                imageVector = if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = null,
                tint = VoidBlack,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

@Composable
private fun LivePillButton(
    isLiveMode: Boolean,
    onClick: () -> Unit,
) {
    val desc = stringResource(
        if (isLiveMode) R.string.live_button_active_desc else R.string.live_button_idle_desc,
    )
    val infinite = rememberInfiniteTransition(label = "live_dot")
    val dotAlpha by infinite.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(650),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live_dot_alpha",
    )
    val glowPulse by infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live_glow_pulse",
    )

    val shape = RoundedCornerShape(999.dp)
    Box(contentAlignment = Alignment.Center) {
        if (isLiveMode) {
            Box(
                modifier = Modifier
                    .height(66.dp)
                    .width(142.dp)
                    .clip(shape)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                EmeraldPrimary.copy(alpha = glowPulse * 0.45f),
                                NeonMint.copy(alpha = glowPulse * 0.5f),
                                TealCyan.copy(alpha = glowPulse * 0.45f),
                            ),
                        ),
                    ),
            )
        }

        Row(
            modifier = Modifier
                .heightIn(min = 56.dp)
                .clip(shape)
                .background(
                    if (isLiveMode) {
                        Brush.horizontalGradient(listOf(EmeraldPrimary, NeonMint))
                    } else {
                        Brush.horizontalGradient(listOf(PanelSolid, PanelSolid))
                    },
                )
                .border(
                    width = 1.5.dp,
                    color = if (isLiveMode) NeonMint.copy(alpha = 0.6f + glowPulse * 0.4f) else EmeraldBorder,
                    shape = shape,
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .semantics { contentDescription = desc }
                .testTag("home_live_button"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isLiveMode) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(VoidBlack.copy(alpha = dotAlpha)),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = NeonMint,
                    modifier = Modifier.size(20.dp),
                )
            }

            Text(
                text = stringResource(R.string.live_button_label),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = SpaceGroteskFontFamily,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                ),
                color = if (isLiveMode) VoidBlack else NeonMint,
            )
        }
    }
}

@Composable
private fun TaskPillButton(
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val desc = stringResource(
        if (isActive) R.string.task_button_active_desc else R.string.task_button_idle_desc,
    )
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(
                if (isActive) {
                    Brush.horizontalGradient(listOf(EmeraldPrimary, NeonMint))
                } else {
                    Brush.horizontalGradient(listOf(PanelSolid, PanelSolid))
                },
            )
            .border(
                width = 1.5.dp,
                color = if (isActive) NeonMint else EmeraldBorder,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { contentDescription = desc }
            .testTag("home_task_button"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoMode,
            contentDescription = null,
            tint = if (isActive) VoidBlack else NeonMint,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(R.string.task_button_label),
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = SpaceGroteskFontFamily,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp,
            ),
            color = if (isActive) VoidBlack else NeonMint,
            maxLines = 1,
        )
    }
}
