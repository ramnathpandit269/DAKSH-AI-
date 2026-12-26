package com.daksh.assistant.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.daksh.assistant.ui.theme.AmberWash
import com.daksh.assistant.ui.theme.DangerWash
import com.daksh.assistant.ui.theme.EmeraldBorder
import com.daksh.assistant.ui.theme.EmeraldGlowWash
import com.daksh.assistant.ui.theme.EmeraldPrimary
import com.daksh.assistant.ui.theme.EmeraldSubtleBorder
import com.daksh.assistant.ui.theme.NeonMint
import com.daksh.assistant.ui.theme.PanelSolid
import com.daksh.assistant.ui.theme.SignalAmber
import com.daksh.assistant.ui.theme.SignalDanger
import com.daksh.assistant.ui.theme.SignalEmerald
import com.daksh.assistant.ui.theme.TealCyan
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R

@Composable
fun HudBackground(
    modifier: Modifier = Modifier,
    showGrid: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VoidBlack)
            .drawBehind {
                val width = size.width
                val height = size.height

                // Center emerald atmospheric halo
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            EmeraldPrimary.copy(alpha = 0.11f),
                            NeonMint.copy(alpha = 0.04f),
                            Color.Transparent,
                        ),
                        center = Offset(width * 0.5f, height * 0.34f),
                        radius = width * 0.78f,
                    ),
                    center = Offset(width * 0.5f, height * 0.34f),
                    radius = width * 0.78f,
                )

                // Deep teal-cyan secondary glow near bottom edge
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            TealCyan.copy(alpha = 0.12f),
                            Color.Transparent,
                        ),
                        center = Offset(width * 0.82f, height * 0.86f),
                        radius = width * 0.65f,
                    ),
                    center = Offset(width * 0.82f, height * 0.86f),
                    radius = width * 0.65f,
                )

                if (showGrid) {
                    val gridStep = 36.dp.toPx()
                    val gridColor = NeonMint.copy(alpha = 0.035f)
                    var x = 0f
                    while (x <= width) {
                        drawLine(
                            color = gridColor,
                            start = Offset(x, 0f),
                            end = Offset(x, height),
                            strokeWidth = 1f,
                        )
                        x += gridStep
                    }
                    var y = 0f
                    while (y <= height) {
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(width, y),
                            strokeWidth = 1f,
                        )
                        y += gridStep
                    }
                }
            },
    ) {
        content()
    }
}

@Composable
fun HudPanel(
    modifier: Modifier = Modifier,
    borderColor: Color = EmeraldSubtleBorder,
    accentColor: Color = EmeraldPrimary,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(PanelSolid.copy(alpha = 0.86f))
            .border(width = 1.dp, color = borderColor, shape = shape)
            .drawWithContent {
                drawContent()
                val bracketLen = 14.dp.toPx()
                val stroke = 2.dp.toPx()
                val color = accentColor.copy(alpha = 0.78f)
                val inset = stroke / 2f

                // Top-left corner bracket
                drawLine(color, Offset(inset, inset), Offset(bracketLen, inset), stroke)
                drawLine(color, Offset(inset, inset), Offset(inset, bracketLen), stroke)

                // Bottom-right corner bracket
                val r = size.width - inset
                val b = size.height - inset
                drawLine(color, Offset(r - bracketLen, b), Offset(r, b), stroke)
                drawLine(color, Offset(r, b - bracketLen), Offset(r, b), stroke)
            }
            .padding(16.dp),
        content = content,
    )
}

@Composable
fun StatusPill(
    reactorState: ReactorState,
    modifier: Modifier = Modifier,
) {
    val (labelRes, accent, wash) = when (reactorState) {
        ReactorState.KEY_REQUIRED -> Triple(R.string.status_no_key, SignalAmber, AmberWash)
        ReactorState.READY -> Triple(R.string.status_online, NeonMint, EmeraldGlowWash)
        ReactorState.TESTING -> Triple(R.string.status_testing, SignalAmber, AmberWash)
        ReactorState.CONNECTED -> Triple(R.string.status_connected, SignalEmerald, EmeraldGlowWash)
        ReactorState.ERROR -> Triple(R.string.status_error, SignalDanger, DangerWash)
    }

    val animatedAccent by animateColorAsState(
        targetValue = accent,
        animationSpec = tween(250),
        label = "status_accent",
    )
    val animatedWash by animateColorAsState(
        targetValue = wash,
        animationSpec = tween(250),
        label = "status_wash",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "status_dot")
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (reactorState == ReactorState.TESTING) 500 else 1400),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dot_alpha",
    )

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(animatedWash)
            .border(1.dp, animatedAccent.copy(alpha = 0.44f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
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
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = animatedAccent,
        )
    }
}

@Composable
fun HudMetaBadge(
    text: String,
    accentColor: Color = EmeraldBorder,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = textColor,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.42f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
