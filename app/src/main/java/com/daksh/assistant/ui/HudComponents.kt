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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

private sealed interface FormattedLine {
    data class Heading(val text: String) : FormattedLine
    data class Bullet(val text: String) : FormattedLine
    data class Paragraph(val text: String) : FormattedLine
}

@Composable
fun FormattedDakshResponseText(
    rawText: String,
    textColor: Color,
    accentColor: Color = NeonMint,
    baseStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    centerPlainSingleLine: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val lines = remember(rawText) { parseFormattedLines(rawText) }
    val hasStructuredFormatting = remember(lines) {
        lines.any { it is FormattedLine.Heading || it is FormattedLine.Bullet } || lines.size > 1
    }

    if (!hasStructuredFormatting && centerPlainSingleLine) {
        val singleText = (lines.firstOrNull() as? FormattedLine.Paragraph)?.text ?: rawText.trim()
        Text(
            text = parseInlineBold(singleText),
            style = baseStyle,
            color = textColor,
            textAlign = TextAlign.Center,
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        lines.forEach { item ->
            when (item) {
                is FormattedLine.Heading -> {
                    Text(
                        text = parseInlineBold(item.text),
                        style = baseStyle.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = ((baseStyle.fontSize.value.takeIf { !it.isNaN() } ?: 15f) + 1f).sp,
                        ),
                        color = accentColor,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is FormattedLine.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 7.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(accentColor),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = parseInlineBold(item.text),
                            style = baseStyle,
                            color = textColor,
                            textAlign = TextAlign.Start,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is FormattedLine.Paragraph -> {
                    Text(
                        text = parseInlineBold(item.text),
                        style = baseStyle,
                        color = textColor,
                        textAlign = if (centerPlainSingleLine && lines.size == 1) TextAlign.Center else TextAlign.Start,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun parseFormattedLines(rawText: String): List<FormattedLine> {
    val cleanedRaw = rawText
        .replace(Regex("```[a-zA-Z0-9]*"), "")
        .replace("```", "")
        .trim()
    if (cleanedRaw.isEmpty()) return emptyList()

    val result = mutableListOf<FormattedLine>()
    cleanedRaw.lines().forEach { rawLine ->
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return@forEach
        // Skip pure Markdown table divider rows like |---|---| while keeping all data rows
        if (trimmed.startsWith("|") && trimmed.all { it == '|' || it == '-' || it == ':' || it == ' ' }) {
            return@forEach
        }
        when {
            trimmed.startsWith("#") -> {
                val heading = trimmed.trimStart('#').trim().replace("*", "")
                if (heading.isNotEmpty()) result.add(FormattedLine.Heading(heading))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                val bullet = trimmed.drop(2).trim()
                if (bullet.isNotEmpty()) result.add(FormattedLine.Bullet(bullet))
            }
            trimmed.startsWith("•") && trimmed.length > 1 -> {
                val bullet = trimmed.drop(1).trim()
                if (bullet.isNotEmpty()) result.add(FormattedLine.Bullet(bullet))
            }
            else -> {
                result.add(FormattedLine.Paragraph(trimmed))
            }
        }
    }
    return result
}

private fun parseInlineBold(text: String): AnnotatedString {
    val strippedCode = text.replace("`", "")
    if (!strippedCode.contains("**")) {
        return AnnotatedString(strippedCode.replace("*", ""))
    }
    return buildAnnotatedString {
        var idx = 0
        while (idx < strippedCode.length) {
            val start = strippedCode.indexOf("**", idx)
            if (start == -1) {
                append(strippedCode.substring(idx).replace("*", ""))
                break
            }
            if (start > idx) {
                append(strippedCode.substring(idx, start).replace("*", ""))
            }
            val end = strippedCode.indexOf("**", start + 2)
            if (end == -1) {
                append(strippedCode.substring(start + 2).replace("*", ""))
                break
            }
            val boldSlice = strippedCode.substring(start + 2, end).replace("*", "")
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                append(boldSlice)
            }
            idx = end + 2
        }
    }
}

