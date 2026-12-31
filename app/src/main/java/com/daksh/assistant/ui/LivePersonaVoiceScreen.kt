package com.daksh.assistant.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.NotoSansDevanagariFontFamily
import com.daksh.assistant.ui.theme.SpaceGroteskFontFamily
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private data class LivePersonaTheme(
    val bgTop: Color,
    val bgCenter: Color,
    val bgBottom: Color,
    val primary: Color,
    val secondary: Color,
    val glow: Color,
    val pillBg: Color,
)

private fun liveThemeFor(personaId: String): LivePersonaTheme =
    when (personaId.lowercase()) {
        "maya" -> LivePersonaTheme(
            bgTop = Color(0xFF0A0310),
            bgCenter = Color(0xFF2B0738),
            bgBottom = Color(0xFF07020C),
            primary = Color(0xFFFF4DA6),
            secondary = Color(0xFFC026FF),
            glow = Color(0xFFFF9AD0),
            pillBg = Color(0xFF2B0C38),
        )
        "friday" -> LivePersonaTheme(
            bgTop = Color(0xFF020710),
            bgCenter = Color(0xFF062340),
            bgBottom = Color(0xFF01050C),
            primary = Color(0xFF00E5FF),
            secondary = Color(0xFF2979FF),
            glow = Color(0xFF8EF0FF),
            pillBg = Color(0xFF09223B),
        )
        "ultron" -> LivePersonaTheme(
            bgTop = Color(0xFF090102),
            bgCenter = Color(0xFF33040A),
            bgBottom = Color(0xFF050101),
            primary = Color(0xFFFF1E3C),
            secondary = Color(0xFF8E0018),
            glow = Color(0xFFFF7A7A),
            pillBg = Color(0xFF2B060B),
        )
        "rudra" -> LivePersonaTheme(
            bgTop = Color(0xFF0C0300),
            bgCenter = Color(0xFF381402),
            bgBottom = Color(0xFF060200),
            primary = Color(0xFFFF8C00),
            secondary = Color(0xFFFF3D00),
            glow = Color(0xFFFFDF6B),
            pillBg = Color(0xFF331503),
        )
        "venom" -> LivePersonaTheme(
            bgTop = Color(0xFF000000),
            bgCenter = Color(0xFF031A0B),
            bgBottom = Color(0xFF000000),
            primary = Color(0xFF00FF66),
            secondary = Color(0xFF0A4D24),
            glow = Color(0xFF7BFFAE),
            pillBg = Color(0xFF051C0E),
        )
        else -> LivePersonaTheme(
            bgTop = Color(0xFF04060A),
            bgCenter = Color(0xFF101724),
            bgBottom = Color(0xFF020406),
            primary = Color(0xFFF5F9FF),
            secondary = Color(0xFF7E96B8),
            glow = Color(0xFFFFFFFF),
            pillBg = Color(0xFF131A26),
        )
    }

private data class SpherePoint(val x: Float, val y: Float, val z: Float)
private data class ParticleSeed(val angle: Float, val radiusFactor: Float, val speed: Float, val size: Float, val phase: Float)

private fun generateFibonacciSphere(count: Int): List<SpherePoint> {
    val points = ArrayList<SpherePoint>(count)
    val goldenAngle = PI * (3.0 - sqrt(5.0))
    for (i in 0 until count) {
        val y = 1f - (i / (count - 1).toFloat()) * 2f
        val r = sqrt((1f - y * y).coerceAtLeast(0f))
        val theta = goldenAngle * i
        points.add(
            SpherePoint(
                x = (cos(theta) * r).toFloat(),
                y = y,
                z = (sin(theta) * r).toFloat(),
            ),
        )
    }
    return points
}

private fun generateParticleSeeds(count: Int): List<ParticleSeed> =
    List(count) { i ->
        val f = (i + 1).toFloat()
        ParticleSeed(
            angle = (f * 2.39996f) % (2f * PI.toFloat()),
            radiusFactor = 0.36f + ((i * 37) % 100) / 145f,
            speed = 0.35f + ((i * 19) % 100) / 120f,
            size = 1.6f + ((i * 23) % 10) * 0.34f,
            phase = ((i * 53) % 360) * (PI.toFloat() / 180f),
        )
    }

@Composable
fun LivePersonaVoiceScreen(
    uiState: DakshUiState,
    activePersona: PersonaConfig,
    onSelectPersona: (String) -> Unit,
    onToggleLiveOrSpeak: () -> Unit,
    onStopClicked: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val normalizedId = remember(activePersona.id) {
        val id = activePersona.id.lowercase()
        if (id == "jarvis") "daksh" else id
    }
    val theme = remember(normalizedId) { liveThemeFor(normalizedId) }
    val activeGender = remember(activePersona.id) { PersonaRegistry.getActiveVoiceGender() }
    val genderTag = if (activeGender == PersonaVoiceGender.FEMALE) "F" else "M"

    val animBgTop by animateColorAsState(theme.bgTop, tween(420), label = "live_bg_top")
    val animBgCenter by animateColorAsState(theme.bgCenter, tween(420), label = "live_bg_center")
    val animBgBottom by animateColorAsState(theme.bgBottom, tween(420), label = "live_bg_bottom")
    val animPrimary by animateColorAsState(theme.primary, tween(320), label = "live_primary")
    val animSecondary by animateColorAsState(theme.secondary, tween(320), label = "live_secondary")
    val animGlow by animateColorAsState(theme.glow, tween(320), label = "live_glow")

    val isActiveSession = uiState.isLiveMode || uiState.isListening || uiState.isAskingBrain || uiState.isSpeaking
    val statusText = when {
        uiState.isSpeaking -> "speaking"
        uiState.isAskingBrain -> "thinking"
        uiState.isListening -> "hearing you"
        uiState.isLiveMode -> "listening"
        else -> "listening"
    }
    val statusSubText = when {
        uiState.isSpeaking -> uiState.brainAction?.replyHi?.take(96).orEmpty()
        uiState.isAskingBrain -> uiState.brainStatus?.take(80).orEmpty()
        uiState.isListening -> uiState.brainInput.take(80)
        uiState.voiceError != null -> uiState.voiceError.take(90)
        else -> "Tap the orb or start to talk with ${activePersona.codeName.lowercase()}"
    }

    val smoothAmp by animateFloatAsState(
        targetValue = when {
            uiState.isSpeaking -> uiState.orbAmplitude.coerceIn(0.36f, 1f)
            uiState.isListening -> uiState.orbAmplitude.coerceIn(0.20f, 1f)
            uiState.isAskingBrain -> 0.62f
            uiState.isLiveMode -> 0.24f
            else -> 0.10f
        },
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
        label = "live_smooth_amp",
    )

    val energyBoost = when {
        uiState.isSpeaking -> 1.48f
        uiState.isAskingBrain -> 1.75f
        uiState.isListening -> 1.28f
        else -> 1.0f
    }

    val spherePoints = remember { generateFibonacciSphere(240) }
    val particles = remember { generateParticleSeeds(32) }
    val personaTabs = remember { PersonaRegistry.livePersonaPresets }

    val infiniteTransition = rememberInfiniteTransition(label = "live_persona_60fps")
    val continuousPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "live_continuous_phase",
    )
    val fastPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "live_fast_phase",
    )
    val breathe by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1450, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live_breathe",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(animBgTop, animBgCenter, animBgBottom),
                ),
            )
            .testTag("live_persona_screen"),
    ) {
        // Ambient cinematic bloom behind orb
        Canvas(modifier = Modifier.fillMaxSize()) {
            val haloRadius = size.minDimension * (0.52f + smoothAmp * 0.16f + breathe * 0.05f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        animPrimary.copy(alpha = 0.24f + smoothAmp * 0.20f),
                        animSecondary.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.44f),
                    radius = haloRadius,
                ),
                radius = haloRadius,
                center = Offset(size.width * 0.5f, size.height * 0.44f),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Minimalist top bar with active persona/voice-slot pill + top-right `settings` button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(theme.pillBg.copy(alpha = 0.72f))
                        .border(1.dp, animPrimary.copy(alpha = 0.28f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(animPrimary),
                    )
                    Text(
                        text = activePersona.codeName.lowercase(),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.4.sp,
                        ),
                        color = Color.White.copy(alpha = 0.94f),
                        maxLines = 1,
                    )
                    Text(
                        text = if (uiState.isGeminiLiveConnected) {
                            "· ${activePersona.hindiName} · $genderTag · LIVE"
                        } else {
                            "· ${activePersona.hindiName} · $genderTag"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = NotoSansDevanagariFontFamily,
                        ),
                        color = if (uiState.isGeminiLiveConnected) animPrimary else animGlow.copy(alpha = 0.84f),
                        maxLines = 1,
                    )
                }

                Surface(
                    onClick = onOpenSettings,
                    shape = RoundedCornerShape(999.dp),
                    color = theme.pillBg.copy(alpha = 0.78f),
                    border = BorderStroke(1.dp, animPrimary.copy(alpha = 0.34f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_persona_settings_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Settings",
                            tint = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "settings",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = SpaceGroteskFontFamily,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.8.sp,
                            ),
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                        )
                    }
                }
            }

            // Center 60fps Canvas stage
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                val orbSize = min(maxWidth.value, maxHeight.value * 0.68f).coerceIn(216f, 340f).dp
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(orbSize)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onToggleLiveOrSpeak,
                            )
                            .semantics {
                                contentDescription = "Toggle voice interaction with ${activePersona.codeName}"
                            }
                            .testTag("live_persona_orb"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Crossfade(
                            targetState = normalizedId,
                            animationSpec = tween(280),
                            label = "live_persona_canvas_fade",
                        ) { personaKey ->
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val phase = continuousPhase * energyBoost
                                val pulse = fastPhase * energyBoost
                                when (personaKey) {
                                    "maya" -> drawMayaHeart(
                                        phase = phase,
                                        pulse = pulse,
                                        breathe = breathe,
                                        amp = smoothAmp,
                                        primary = animPrimary,
                                        secondary = animSecondary,
                                        glow = animGlow,
                                        particles = particles,
                                    )
                                    "friday" -> drawFridayHud(
                                        phase = phase,
                                        pulse = pulse,
                                        breathe = breathe,
                                        amp = smoothAmp,
                                        primary = animPrimary,
                                        secondary = animSecondary,
                                        glow = animGlow,
                                    )
                                    "ultron" -> drawUltronPlasma(
                                        phase = phase,
                                        pulse = pulse,
                                        breathe = breathe,
                                        amp = smoothAmp,
                                        primary = animPrimary,
                                        secondary = animSecondary,
                                        glow = animGlow,
                                        particles = particles,
                                    )
                                    "rudra" -> drawRudraEnergy(
                                        phase = phase,
                                        pulse = pulse,
                                        breathe = breathe,
                                        amp = smoothAmp,
                                        primary = animPrimary,
                                        secondary = animSecondary,
                                        glow = animGlow,
                                        particles = particles,
                                    )
                                    "venom" -> drawVenomSymbiote(
                                        phase = phase,
                                        pulse = pulse,
                                        breathe = breathe,
                                        amp = smoothAmp,
                                        primary = animPrimary,
                                        secondary = animSecondary,
                                        glow = animGlow,
                                    )
                                    else -> drawDakshDotSphere(
                                        phase = phase,
                                        breathe = breathe,
                                        amp = smoothAmp,
                                        points = spherePoints,
                                        primary = animPrimary,
                                        secondary = animSecondary,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Real-time status label
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 2.8.sp,
                            fontSize = 18.sp,
                        ),
                        color = animGlow.copy(alpha = if (isActiveSession) 0.98f else 0.74f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("live_persona_status_text"),
                    )

                    if (statusSubText.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = statusSubText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = NotoSansDevanagariFontFamily,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            ),
                            color = Color.White.copy(alpha = 0.66f),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .widthIn(max = 320.dp)
                                .padding(horizontal = 8.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    // Pill-shaped `stop` / `start` button
                    Surface(
                        onClick = {
                            if (isActiveSession) {
                                onStopClicked()
                            } else {
                                onToggleLiveOrSpeak()
                            }
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = if (isActiveSession) {
                            animPrimary.copy(alpha = 0.18f)
                        } else {
                            theme.pillBg.copy(alpha = 0.88f)
                        },
                        border = BorderStroke(
                            width = 1.35.dp,
                            color = animPrimary.copy(alpha = if (isActiveSession) 0.90f else 0.48f),
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("live_persona_stop_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 32.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (isActiveSession) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = if (isActiveSession) "Stop listening" else "Start listening",
                                tint = animGlow,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (isActiveSession) "stop" else "start",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = SpaceGroteskFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 1.8.sp,
                                    fontSize = 14.sp,
                                ),
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Bottom persona switcher bar (`daksh`, `maya`, `friday`, `ultron`, `rudra`, `venom`)
            LivePersonaBottomBar(
                personas = personaTabs,
                selectedId = normalizedId,
                onSelectPersona = onSelectPersona,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp, top = 6.dp),
            )
        }
    }
}

@Composable
private fun LivePersonaBottomBar(
    personas: List<PersonaConfig>,
    selectedId: String,
    onSelectPersona: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color.Black.copy(alpha = 0.48f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag("live_persona_bottom_bar"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        personas.forEach { persona ->
            val isSelected = persona.id.equals(selectedId, ignoreCase = true)
            val theme = liveThemeFor(persona.id)
            Surface(
                onClick = { onSelectPersona(persona.id) },
                shape = RoundedCornerShape(999.dp),
                color = if (isSelected) theme.primary.copy(alpha = 0.24f) else Color.Transparent,
                border = if (isSelected) BorderStroke(1.dp, theme.primary.copy(alpha = 0.72f)) else null,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("live_persona_tab_${persona.id}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (isSelected) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(theme.primary),
                        )
                    }
                    Text(
                        text = persona.id.lowercase(),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 11.5.sp,
                            letterSpacing = 0.5.sp,
                        ),
                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.58f),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawStarSparkle(center: Offset, radius: Float, color: Color) {
    drawLine(
        color = color,
        start = Offset(center.x - radius, center.y),
        end = Offset(center.x + radius, center.y),
        strokeWidth = 1.2.dp.toPx(),
        cap = StrokeCap.Round,
    )
    drawLine(
        color = color,
        start = Offset(center.x, center.y - radius),
        end = Offset(center.x, center.y + radius),
        strokeWidth = 1.2.dp.toPx(),
        cap = StrokeCap.Round,
    )
    drawCircle(color = Color.White.copy(alpha = color.alpha), radius = radius * 0.25f, center = center)
}

private fun DrawScope.drawDakshDotSphere(
    phase: Float,
    breathe: Float,
    amp: Float,
    points: List<SpherePoint>,
    primary: Color,
    secondary: Color,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val radius = size.minDimension * (0.35f + amp * 0.055f + breathe * 0.018f)

    // Refined dual counter-tilted orbital rings
    rotate(degrees = (phase * 180f / PI.toFloat()) * 0.35f, pivot = Offset(cx, cy)) {
        drawOval(
            color = primary.copy(alpha = 0.16f + amp * 0.12f),
            topLeft = Offset(cx - radius * 1.24f, cy - radius * 0.38f),
            size = Size(radius * 2.48f, radius * 0.76f),
            style = Stroke(width = 1.dp.toPx()),
        )
    }
    rotate(degrees = -(phase * 180f / PI.toFloat()) * 0.28f + 62f, pivot = Offset(cx, cy)) {
        drawOval(
            color = secondary.copy(alpha = 0.14f + amp * 0.10f),
            topLeft = Offset(cx - radius * 1.18f, cy - radius * 0.44f),
            size = Size(radius * 2.36f, radius * 0.88f),
            style = Stroke(width = 1.dp.toPx()),
        )
    }

    // Crisp equatorial guide rim
    drawCircle(
        color = primary.copy(alpha = 0.09f + amp * 0.08f),
        radius = radius * 1.06f,
        center = Offset(cx, cy),
        style = Stroke(width = 1.dp.toPx()),
    )

    val rotY = phase
    val rotX = 0.32f + sin(phase * 0.5f) * 0.22f
    val cosY = cos(rotY)
    val sinY = sin(rotY)
    val cosX = cos(rotX)
    val sinX = sin(rotX)

    for (pt in points) {
        val wave = 1f + amp * 0.09f * sin(phase * 3f + pt.y * 5.2f + pt.x * 4f)
        val x1 = pt.x * wave
        val y1 = pt.y * wave
        val z1 = pt.z * wave

        val rx = x1 * cosY + z1 * sinY
        val rz = -x1 * sinY + z1 * cosY
        val ry = y1 * cosX - rz * sinX
        val fz = y1 * sinX + rz * cosX

        val depth = ((fz + 1.2f) / 2.4f).coerceIn(0f, 1f)
        val perspective = 1f / (1f - fz * 0.24f)
        val sx = cx + rx * radius * perspective
        val sy = cy + ry * radius * perspective
        val dotRadius = (0.9.dp.toPx() + depth * 2.7.dp.toPx()) * (0.92f + amp * 0.22f)
        val dotColor = if (depth > 0.48f) primary else secondary
        drawCircle(
            color = dotColor.copy(alpha = 0.12f + depth.pow(1.25f) * 0.86f),
            radius = dotRadius,
            center = Offset(sx, sy),
        )
    }
}

private fun DrawScope.drawMayaHeart(
    phase: Float,
    pulse: Float,
    breathe: Float,
    amp: Float,
    primary: Color,
    secondary: Color,
    glow: Color,
    particles: List<ParticleSeed>,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    // Realistic dual-lub-dub rhythmic pulse synced to voice amplitude
    val beat = (sin(pulse * 2f).coerceAtLeast(0f).pow(4) + 0.55f * sin(pulse * 2f - 0.85f).coerceAtLeast(0f).pow(4))
    val baseScale = size.minDimension * 0.0225f * (1f + amp * 0.14f + beat * 0.075f)

    // Floating starlight sparkles & bokeh particles
    for (i in particles.indices) {
        val p = particles[i]
        val drift = phase * p.speed + p.phase
        val r = size.minDimension * (p.radiusFactor * 0.72f + 0.045f * sin(drift * 2f))
        val px = cx + cos(p.angle + phase * 0.22f * p.speed) * r
        val py = cy + sin(p.angle * 1.15f + drift) * r * 0.84f
        val alpha = 0.24f + 0.56f * (0.5f + 0.5f * sin(drift * 2.6f))
        if (i % 4 == 0) {
            drawStarSparkle(Offset(px, py), (3.4f + amp * 2.2f).dp.toPx(), glow.copy(alpha = alpha))
        } else {
            drawCircle(
                color = if (p.phase > 3f) glow.copy(alpha = alpha) else secondary.copy(alpha = alpha),
                radius = p.size.dp.toPx() * (0.85f + amp * 0.35f),
                center = Offset(px, py),
            )
        }
    }

    val path = Path()
    val steps = 90
    for (i in 0..steps) {
        val t = (i / steps.toFloat()) * (2f * PI.toFloat())
        val hx = 16f * sin(t) * sin(t) * sin(t)
        val hy = -(13f * cos(t) - 5f * cos(2f * t) - 2f * cos(3f * t) - cos(4f * t))
        val px = cx + hx * baseScale
        val py = cy + hy * baseScale - baseScale * 1.2f
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    path.close()

    // Multi-layer soft bloom fill
    drawPath(
        path = path,
        brush = Brush.radialGradient(
            colors = listOf(glow.copy(alpha = 0.36f + amp * 0.25f), secondary.copy(alpha = 0.16f), Color.Transparent),
            center = Offset(cx, cy),
            radius = size.minDimension * 0.44f,
        ),
    )
    drawPath(
        path = path,
        color = secondary.copy(alpha = 0.28f + breathe * 0.18f),
        style = Stroke(width = 20.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawPath(
        path = path,
        color = primary.copy(alpha = 0.46f + beat * 0.25f),
        style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawPath(
        path = path,
        color = primary.copy(alpha = 0.92f),
        style = Stroke(width = 3.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawPath(
        path = path,
        color = Color.White.copy(alpha = 0.90f),
        style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

private fun DrawScope.drawFridayHud(
    phase: Float,
    pulse: Float,
    breathe: Float,
    amp: Float,
    primary: Color,
    secondary: Color,
    glow: Color,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val maxR = size.minDimension * 0.44f
    val degPhase = (phase * 180f / PI.toFloat())

    // Sweeping translucent radar cone
    rotate(degrees = degPhase * 1.4f, pivot = Offset(cx, cy)) {
        drawCircle(
            brush = Brush.sweepGradient(
                colors = listOf(Color.Transparent, primary.copy(alpha = 0.18f + amp * 0.14f), Color.Transparent, Color.Transparent),
                center = Offset(cx, cy),
            ),
            radius = maxR * 0.92f,
            center = Offset(cx, cy),
        )
    }

    // Outer sharp arc-reactor ring segments
    rotate(degrees = degPhase * 0.72f, pivot = Offset(cx, cy)) {
        val r = maxR * 0.96f
        val rectTopLeft = Offset(cx - r, cy - r)
        val rectSize = Size(r * 2f, r * 2f)
        for (i in 0 until 6) {
            drawArc(
                color = primary.copy(alpha = 0.55f + amp * 0.25f),
                startAngle = i * 60f + 8f,
                sweepAngle = 38f,
                useCenter = false,
                topLeft = rectTopLeft,
                size = rectSize,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Butt),
            )
        }
    }

    // Radial precision calibration ticks
    rotate(degrees = -degPhase * 0.45f, pivot = Offset(cx, cy)) {
        val tickCount = 48
        for (i in 0 until tickCount) {
            val angleRad = i * (2f * PI.toFloat() / tickCount)
            val major = i % 4 == 0
            val innerR = if (major) maxR * 0.72f else maxR * 0.79f
            val outerR = if (major) maxR * 0.87f else maxR * 0.85f
            drawLine(
                color = if (major) glow.copy(alpha = 0.82f) else secondary.copy(alpha = 0.44f),
                start = Offset(cx + cos(angleRad) * innerR, cy + sin(angleRad) * innerR),
                end = Offset(cx + cos(angleRad) * outerR, cy + sin(angleRad) * outerR),
                strokeWidth = if (major) 2.2.dp.toPx() else 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }

    // Counter-rotating dual reactor arc
    rotate(degrees = -degPhase * 1.65f, pivot = Offset(cx, cy)) {
        val r = maxR * 0.62f
        drawArc(
            color = primary.copy(alpha = 0.88f),
            startAngle = 0f,
            sweepAngle = 108f,
            useCenter = false,
            topLeft = Offset(cx - r, cy - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round),
        )
        drawArc(
            color = secondary.copy(alpha = 0.74f),
            startAngle = 165f,
            sweepAngle = 92f,
            useCenter = false,
            topLeft = Offset(cx - r, cy - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
        )
    }

    // Inner triangular arc-reactor frame
    rotate(degrees = degPhase * 0.35f, pivot = Offset(cx, cy)) {
        val triR = maxR * (0.44f + amp * 0.06f)
        val tri = Path()
        for (k in 0 until 3) {
            val a = (k * 120.0 + 90.0) * PI / 180.0
            val px = cx + (cos(a) * triR).toFloat()
            val py = cy + (sin(a) * triR).toFloat()
            if (k == 0) tri.moveTo(px, py) else tri.lineTo(px, py)
        }
        tri.close()
        drawPath(tri, primary.copy(alpha = 0.36f), style = Stroke(width = 6.dp.toPx(), join = StrokeJoin.Round))
        drawPath(tri, glow.copy(alpha = 0.90f), style = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Round))
    }

    // Bright electric-blue core
    val coreR = maxR * (0.28f + amp * 0.13f + breathe * 0.03f + 0.02f * sin(pulse * 2f))
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color.White, glow, primary.copy(alpha = 0.65f), secondary.copy(alpha = 0.16f), Color.Transparent),
            center = Offset(cx, cy),
            radius = coreR * 1.55f,
        ),
        radius = coreR * 1.55f,
        center = Offset(cx, cy),
    )
}

private fun DrawScope.drawUltronPlasma(
    phase: Float,
    pulse: Float,
    breathe: Float,
    amp: Float,
    primary: Color,
    secondary: Color,
    glow: Color,
    particles: List<ParticleSeed>,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    // Fierce heartbeat double-pulse
    val heartbeat = (sin(pulse * 2.2f).coerceAtLeast(0f).pow(5) + 0.65f * sin(pulse * 2.2f - 0.72f).coerceAtLeast(0f).pow(6))
    val baseR = size.minDimension * (0.31f + amp * 0.09f + heartbeat * 0.045f)
    val degPhase = (phase * 180f / PI.toFloat())

    // Sharp counter-rotating sci-fi targeting rings + crosshairs
    rotate(degrees = degPhase * 0.85f, pivot = Offset(cx, cy)) {
        val targetR = baseR * 1.38f
        for (i in 0 until 4) {
            drawArc(
                color = primary.copy(alpha = 0.58f + amp * 0.30f),
                startAngle = i * 90f + 16f,
                sweepAngle = 58f,
                useCenter = false,
                topLeft = Offset(cx - targetR, cy - targetR),
                size = Size(targetR * 2f, targetR * 2f),
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Square),
            )
            val rad = (i * 90.0) * PI / 180.0
            val rIn = targetR * 0.90f
            val rOut = targetR * 1.07f
            drawLine(
                color = glow.copy(alpha = 0.85f),
                start = Offset(cx + (cos(rad) * rIn).toFloat(), cy + (sin(rad) * rIn).toFloat()),
                end = Offset(cx + (cos(rad) * rOut).toFloat(), cy + (sin(rad) * rOut).toFloat()),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Square,
            )
        }
    }

    rotate(degrees = -degPhase * 1.25f, pivot = Offset(cx, cy)) {
        val r2 = baseR * 1.22f
        for (i in 0 until 8) {
            drawArc(
                color = secondary.copy(alpha = 0.72f),
                startAngle = i * 45f + 6f,
                sweepAngle = 22f,
                useCenter = false,
                topLeft = Offset(cx - r2, cy - r2),
                size = Size(r2 * 2f, r2 * 2f),
                style = Stroke(width = 3.6.dp.toPx(), cap = StrokeCap.Butt),
            )
        }
    }

    // Jagged electric plasma arcs erupting around perimeter
    val arcCount = 4
    for (b in 0 until arcCount) {
        val arcPath = Path()
        val startAngle = phase * 2.1f + b * (2f * PI.toFloat() / arcCount)
        val span = 0.92f + amp * 0.42f
        val segs = 12
        for (s in 0..segs) {
            val f = s / segs.toFloat()
            val a = startAngle + f * span
            val jag = if (s == 0 || s == segs) 0f else {
                sin(pulse * 11f + s * 3.7f + b * 2.9f) * (baseR * (0.09f + amp * 0.14f))
            }
            val rr = baseR * 1.07f + jag
            val px = cx + cos(a) * rr
            val py = cy + sin(a) * rr
            if (s == 0) arcPath.moveTo(px, py) else arcPath.lineTo(px, py)
        }
        drawPath(arcPath, primary.copy(alpha = 0.48f), style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Miter))
        drawPath(arcPath, glow.copy(alpha = 0.96f), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Miter))
    }

    // Multi-layered metallic dark crimson core
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF4A0810), Color(0xFF1F0205), Color(0xFF0A0102)),
            center = Offset(cx, cy),
            radius = baseR * 0.92f,
        ),
        radius = baseR * 0.92f,
        center = Offset(cx, cy),
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFFFFE5E5), primary, secondary.copy(alpha = 0.55f), Color.Transparent),
            center = Offset(cx, cy),
            radius = baseR * (0.72f + amp * 0.18f),
        ),
        radius = baseR * (0.72f + amp * 0.18f),
        center = Offset(cx, cy),
    )
    drawCircle(
        color = primary.copy(alpha = 0.88f),
        radius = baseR * 0.92f,
        center = Offset(cx, cy),
        style = Stroke(width = 2.2.dp.toPx()),
    )

    // Glowing red ember sparks
    for (i in 0 until min(18, particles.size)) {
        val p = particles[i]
        val a = p.angle + phase * p.speed * 1.45f
        val r = baseR * (1.14f + 0.28f * abs(sin(pulse * 1.2f + p.phase)))
        drawCircle(
            color = if (i % 3 == 0) Color(0xFFFFD6D6) else primary,
            radius = (1.5f + p.size * 0.45f).dp.toPx() * (0.85f + amp * 0.4f),
            center = Offset(cx + cos(a) * r, cy + sin(a) * r),
            alpha = 0.35f + 0.55f * breathe,
        )
    }
}

private fun DrawScope.drawRudraEnergy(
    phase: Float,
    pulse: Float,
    breathe: Float,
    amp: Float,
    primary: Color,
    secondary: Color,
    glow: Color,
    particles: List<ParticleSeed>,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val maxR = size.minDimension * (0.43f + amp * 0.06f)
    val degPhase = (phase * 180f / PI.toFloat())

    // Expanding fiery energy shockwaves radiating outward
    for (w in 0 until 2) {
        val waveP = ((pulse / (2f * PI.toFloat())) + w * 0.5f) % 1f
        val waveR = maxR * (0.40f + waveP * 0.72f)
        drawCircle(
            color = primary.copy(alpha = (1f - waveP) * (0.34f + amp * 0.28f)),
            radius = waveR,
            center = Offset(cx, cy),
            style = Stroke(width = (3.5f * (1f - waveP) + 0.8f).dp.toPx()),
        )
    }

    // Rotating 12-petal sacred geometric mandala ring
    rotate(degrees = degPhase * 0.42f, pivot = Offset(cx, cy)) {
        val petalCount = 12
        val innerR = maxR * 0.74f
        val outerR = maxR * 0.96f
        for (i in 0 until petalCount) {
            val a = i * (2f * PI.toFloat() / petalCount)
            val aL = a - 0.14f
            val aR = a + 0.14f
            val petal = Path().apply {
                moveTo(cx + cos(aL) * innerR, cy + sin(aL) * innerR)
                lineTo(cx + cos(a) * outerR, cy + sin(a) * outerR)
                lineTo(cx + cos(aR) * innerR, cy + sin(aR) * innerR)
            }
            drawPath(petal, primary.copy(alpha = 0.48f + amp * 0.24f), style = Stroke(width = 1.6.dp.toPx(), join = StrokeJoin.Round))
        }
    }

    // Dual counter-rotating sacred star-hexagram triangles
    for (dir in listOf(1f, -1f)) {
        rotate(degrees = degPhase * 0.6f * dir + (if (dir < 0f) 60f else 0f), pivot = Offset(cx, cy)) {
            val tri = Path()
            for (k in 0 until 3) {
                val a = (k * 120.0 - 90.0) * PI / 180.0
                val px = cx + (cos(a) * maxR * 0.80f).toFloat()
                val py = cy + (sin(a) * maxR * 0.80f).toFloat()
                if (k == 0) tri.moveTo(px, py) else tri.lineTo(px, py)
            }
            tri.close()
            drawPath(
                path = tri,
                color = if (dir > 0f) primary.copy(alpha = 0.72f + amp * 0.22f) else secondary.copy(alpha = 0.68f),
                style = Stroke(width = 2.4.dp.toPx(), join = StrokeJoin.Round),
            )
        }
    }

    // Sharp 3D-style glowing Trishul core
    val scale = maxR * (0.58f + amp * 0.08f + 0.025f * sin(pulse * 2f))
    val shaft = Path().apply {
        moveTo(cx, cy - scale * 1.02f)
        lineTo(cx, cy + scale * 0.88f)
    }
    val prongs = Path().apply {
        moveTo(cx - scale * 0.46f, cy - scale * 0.56f)
        quadraticTo(cx - scale * 0.48f, cy - scale * 0.06f, cx, cy - scale * 0.02f)
        quadraticTo(cx + scale * 0.48f, cy - scale * 0.06f, cx + scale * 0.46f, cy - scale * 0.56f)
    }
    val spearTip = Path().apply {
        moveTo(cx, cy - scale * 1.06f)
        lineTo(cx - scale * 0.09f, cy - scale * 0.74f)
        lineTo(cx, cy - scale * 0.66f)
        lineTo(cx + scale * 0.09f, cy - scale * 0.74f)
        close()
    }
    val damaru = Path().apply {
        moveTo(cx - scale * 0.16f, cy + scale * 0.20f)
        lineTo(cx + scale * 0.16f, cy + scale * 0.44f)
        lineTo(cx - scale * 0.16f, cy + scale * 0.44f)
        lineTo(cx + scale * 0.16f, cy + scale * 0.20f)
        close()
    }
    // Outer molten glow
    drawPath(shaft, secondary.copy(alpha = 0.50f), style = Stroke(width = 11.dp.toPx(), cap = StrokeCap.Round))
    drawPath(prongs, primary.copy(alpha = 0.48f), style = Stroke(width = 11.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    // Gold metallic mid layer
    drawPath(shaft, primary.copy(alpha = 0.96f), style = Stroke(width = 4.6.dp.toPx(), cap = StrokeCap.Round))
    drawPath(prongs, glow.copy(alpha = 0.96f), style = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(spearTip, glow)
    drawPath(damaru, primary.copy(alpha = 0.90f), style = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Round))
    // Crisp white specular spine
    drawPath(shaft, Color.White.copy(alpha = 0.92f), style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round))
    drawPath(prongs, Color.White.copy(alpha = 0.85f), style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round))

    // Glowing bindu diamond core
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color.White, glow, primary.copy(alpha = 0.30f), Color.Transparent),
            center = Offset(cx, cy - scale * 0.02f),
            radius = scale * 0.42f,
        ),
        radius = scale * 0.42f,
        center = Offset(cx, cy - scale * 0.02f),
    )

    // Rising fire embers & sparks
    for (i in 0 until min(18, particles.size)) {
        val p = particles[i]
        val lift = ((phase * 0.55f * p.speed + p.phase) % (2f * PI.toFloat())) / (2f * PI.toFloat())
        val ex = cx + cos(p.angle) * maxR * (0.35f + p.radiusFactor * 0.72f) + sin(pulse + p.phase) * 8.dp.toPx()
        val ey = cy + maxR * (0.85f - lift * 1.85f)
        val alpha = (1f - lift) * (0.5f + 0.45f * breathe)
        drawCircle(
            color = if (i % 2 == 0) glow else primary,
            radius = (1.6f + (1f - lift) * 2.2f).dp.toPx(),
            center = Offset(ex, ey),
            alpha = alpha.coerceIn(0f, 1f),
        )
    }
}

private fun DrawScope.drawVenomSymbiote(
    phase: Float,
    pulse: Float,
    breathe: Float,
    amp: Float,
    primary: Color,
    secondary: Color,
    glow: Color,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val baseR = size.minDimension * (0.29f + amp * 0.08f + breathe * 0.025f)
    val segments = 108

    // Aggressive dark smoke & venomous tendrils stretching outward during speech
    val tendrilCount = 9
    for (t in 0 until tendrilCount) {
        val baseAngle = t * (2f * PI.toFloat() / tendrilCount) + phase * 0.25f
        val reach = baseR * (1.18f + (0.26f + amp * 0.42f) * abs(sin(pulse * 0.85f + t * 1.7f)))
        val wiggle = sin(pulse * 1.4f + t * 2.1f) * 18.dp.toPx() * (0.4f + amp * 0.9f)
        val endX = cx + cos(baseAngle) * reach
        val endY = cy + sin(baseAngle) * reach
        val ctrlX = cx + cos(baseAngle) * (reach * 0.62f) - sin(baseAngle) * wiggle
        val ctrlY = cy + sin(baseAngle) * (reach * 0.62f) + cos(baseAngle) * wiggle

        val tendril = Path().apply {
            moveTo(cx + cos(baseAngle) * baseR * 0.58f, cy + sin(baseAngle) * baseR * 0.58f)
            quadraticTo(ctrlX, ctrlY, endX, endY)
        }
        drawPath(
            path = tendril,
            color = secondary.copy(alpha = 0.55f + amp * 0.30f),
            style = Stroke(width = (7.5f + amp * 4.5f).dp.toPx(), cap = StrokeCap.Round),
        )
        drawPath(
            path = tendril,
            color = primary.copy(alpha = 0.68f + amp * 0.28f),
            style = Stroke(width = (2.2f + amp * 1.6f).dp.toPx(), cap = StrokeCap.Round),
        )
    }

    // Spiky morphing liquid symbiote layers (toxic green #00FF66 + pitch black)
    val layers = listOf(
        Triple(1.18f, secondary.copy(alpha = 0.62f), 0.0f),
        Triple(1.03f, primary.copy(alpha = 0.42f), 1.6f),
        Triple(0.86f, Color(0xFF010804).copy(alpha = 0.96f), 3.1f),
    )
    for ((mult, color, offset) in layers) {
        val blob = Path()
        for (i in 0..segments) {
            val a = (i / segments.toFloat()) * (2f * PI.toFloat())
            val spike = abs(sin(a * 4f + phase + offset)).pow(3) * (0.09f + amp * 0.14f)
            val ripple = cos(a * 6f - pulse * 1.4f + offset) * (0.045f + amp * 0.06f)
            val r = baseR * mult * (1f + spike + ripple)
            val px = cx + cos(a) * r
            val py = cy + sin(a) * r
            if (i == 0) blob.moveTo(px, py) else blob.lineTo(px, py)
        }
        blob.close()
        drawPath(path = blob, color = color)
        if (mult == 1.03f) {
            drawPath(
                path = blob,
                color = primary.copy(alpha = 0.95f),
                style = Stroke(width = 2.8.dp.toPx(), join = StrokeJoin.Round),
            )
        }
        if (mult == 0.86f) {
            drawPath(
                path = blob,
                color = glow.copy(alpha = 0.82f),
                style = Stroke(width = 1.6.dp.toPx(), join = StrokeJoin.Round),
            )
        }
    }

    // Glossy toxic bioluminescent specular arcs inside dark symbiote
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(glow.copy(alpha = 0.56f + amp * 0.34f), primary.copy(alpha = 0.18f), Color.Transparent),
            center = Offset(cx - baseR * 0.18f, cy - baseR * 0.20f),
            radius = baseR * 0.62f,
        ),
        radius = baseR * 0.62f,
        center = Offset(cx - baseR * 0.18f, cy - baseR * 0.20f),
    )
}
