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
        uiState.isListening -> stringResource(R.string.home_listening_status, uiState.savedUserTitle)
        uiState.isAskingBrain && streamedReply != null -> streamedReply
        uiState.isSpeaking -> streamedReply ?: stringResource(R.string.home_speaking_status, uiState.savedUserTitle)
        uiState.brainStatus == GeminiBrainClient.STATUS_RETRYING -> stringResource(R.string.home_retrying_status)
        uiState.isAskingBrain -> stringResource(R.string.home_thinking_status, uiState.savedUserTitle)
        isLiveMode -> stringResource(R.string.home_live_status)
        streamedReply != null -> streamedReply
        uiState.brainInput.isNotBlank() -> uiState.brainInput
        else -> stringResource(R.string.home_ready_status, uiState.savedUserTitle)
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
                    FormattedDakshResponseText(
                        rawText = statusText,
                        textColor = statusColor,
                        accentColor = Color(activePersona.primaryColorHex),
                        baseStyle = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 17.sp,
                            lineHeight = 25.sp,
                        ),
                        centerPlainSingleLine = true,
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

            // Bottom Action Dock: TASK pill (weight 1f, 48dp) + 56dp circular Mic + LIVE pill (weight 1f, 48dp)
            val personaPrimary = Color(activePersona.primaryColorHex)
            val personaSecondary = Color(activePersona.secondaryColorHex)
            val personaAccent = Color(activePersona.accentColorHex)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .padding(bottom = 26.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TaskPillButton(
                    isActive = isTaskModeActive,
                    primaryColor = personaPrimary,
                    accentColor = personaAccent,
                    onClick = onTaskModeClicked,
                    modifier = Modifier.weight(1f),
                )

                GlowingMicDockButton(
                    isListening = uiState.isListening,
                    primaryColor = personaPrimary,
                    secondaryColor = personaSecondary,
                    accentColor = personaAccent,
                    onClick = onMicClicked,
                )

                LivePillButton(
                    isLiveMode = isLiveMode,
                    primaryColor = personaPrimary,
                    secondaryColor = personaSecondary,
                    accentColor = personaAccent,
                    onClick = onToggleLiveMode,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun GlowingMicDockButton(
    isListening: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    accentColor: Color,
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
            .size(64.dp)
            .scale(pulseScale),
    ) {
        // Soft outer halo ring matching active persona color
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            (if (isListening) SignalAmber else primaryColor).copy(alpha = 0.34f),
                            (if (isListening) SignalAmber else accentColor).copy(alpha = 0f),
                        ),
                    ),
                ),
        )

        // Clickable main round mic button (56dp >= 48dp touch target)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(
                    brush = if (isListening) {
                        Brush.linearGradient(listOf(SignalAmber, SignalAmber.copy(alpha = 0.85f)))
                    } else {
                        Brush.linearGradient(listOf(primaryColor, secondaryColor, accentColor))
                    },
                )
                .border(
                    width = 1.5.dp,
                    color = if (isListening) SignalAmber else secondaryColor,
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
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun LivePillButton(
    isLiveMode: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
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
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.height(48.dp),
    ) {
        if (isLiveMode) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(shape)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                primaryColor.copy(alpha = glowPulse * 0.42f),
                                secondaryColor.copy(alpha = glowPulse * 0.46f),
                                accentColor.copy(alpha = glowPulse * 0.42f),
                            ),
                        ),
                    ),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(shape)
                .background(
                    if (isLiveMode) {
                        Brush.horizontalGradient(listOf(primaryColor, secondaryColor))
                    } else {
                        Brush.horizontalGradient(
                            listOf(
                                PanelSolid,
                                primaryColor.copy(alpha = 0.10f),
                            ),
                        )
                    },
                )
                .border(
                    width = 1.5.dp,
                    color = if (isLiveMode) {
                        secondaryColor.copy(alpha = 0.6f + glowPulse * 0.4f)
                    } else {
                        primaryColor.copy(alpha = 0.48f)
                    },
                    shape = shape,
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp)
                .semantics { contentDescription = desc }
                .testTag("home_live_button"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = if (isLiveMode) VoidBlack.copy(alpha = 0.72f + dotAlpha * 0.28f) else secondaryColor,
                modifier = Modifier.size(16.dp),
            )

            Text(
                text = stringResource(R.string.live_button_label),
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = SpaceGroteskFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    letterSpacing = 0.6.sp,
                ),
                color = if (isLiveMode) VoidBlack else secondaryColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

@Composable
private fun TaskPillButton(
    isActive: Boolean,
    primaryColor: Color,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val desc = stringResource(
        if (isActive) R.string.task_button_active_desc else R.string.task_button_idle_desc,
    )
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(shape)
            .background(
                if (isActive) {
                    Brush.horizontalGradient(listOf(primaryColor, accentColor))
                } else {
                    Brush.horizontalGradient(
                        listOf(
                            primaryColor.copy(alpha = 0.10f),
                            PanelSolid,
                        ),
                    )
                },
            )
            .border(
                width = 1.5.dp,
                color = if (isActive) primaryColor else primaryColor.copy(alpha = 0.48f),
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp)
            .semantics { contentDescription = desc }
            .testTag("home_task_button"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoMode,
            contentDescription = null,
            tint = if (isActive) VoidBlack else primaryColor,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(R.string.task_button_label),
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = SpaceGroteskFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                letterSpacing = 0.6.sp,
            ),
            color = if (isActive) VoidBlack else primaryColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}
