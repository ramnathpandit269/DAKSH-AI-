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
import androidx.compose.foundation.layout.widthIn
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
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.daksh.assistant.media.PhotoPromptFlow
import com.daksh.assistant.media.ReferencePhotoManager
import com.daksh.assistant.ui.theme.InputSurface
import com.daksh.assistant.ui.theme.JetBrainsMonoFontFamily
import com.daksh.assistant.ui.theme.PanelElevated
import com.daksh.assistant.ui.theme.TextMuted
import com.daksh.assistant.ui.theme.TextPrimary
import com.daksh.assistant.ui.theme.TextSecondary
import com.daksh.assistant.ui.theme.VoidBlack
import com.example.R
import kotlinx.coroutines.delay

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

private sealed interface ResponseSegment {
    data class TextBlock(val lines: List<FormattedLine>) : ResponseSegment
    data class TableBlock(val headers: List<String>, val rows: List<List<String>>) : ResponseSegment
    data class CodeBlock(val language: String, val content: String) : ResponseSegment
}

private sealed interface FormattedLine {
    data class Heading(val text: String) : FormattedLine
    data class Bullet(val text: String) : FormattedLine
    data class NumberedItem(val number: String, val text: String) : FormattedLine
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
    val segments = remember(rawText) { parseResponseSegments(rawText) }
    val hasOnlySinglePlainParagraph = remember(segments) {
        segments.size == 1 &&
            segments[0] is ResponseSegment.TextBlock &&
            (segments[0] as ResponseSegment.TextBlock).lines.size == 1 &&
            (segments[0] as ResponseSegment.TextBlock).lines[0] is FormattedLine.Paragraph
    }

    if (hasOnlySinglePlainParagraph && centerPlainSingleLine) {
        val singleText = ((segments[0] as ResponseSegment.TextBlock).lines[0] as FormattedLine.Paragraph).text
        SelectionContainer(modifier = modifier) {
            Text(
                text = parseInlineBold(singleText),
                style = baseStyle,
                color = textColor,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    SelectionContainer(modifier = modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            segments.forEach { segment ->
                when (segment) {
                    is ResponseSegment.CodeBlock -> {
                        FencedCodeOrPromptCard(
                            language = segment.language,
                            content = segment.content,
                            accentColor = accentColor,
                        )
                    }

                    is ResponseSegment.TableBlock -> {
                        MarkdownTableCard(
                            headers = segment.headers,
                            rows = segment.rows,
                            textColor = textColor,
                            accentColor = accentColor,
                            baseStyle = baseStyle,
                        )
                    }

                    is ResponseSegment.TextBlock -> {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            segment.lines.forEach { item ->
                                when (item) {
                                    is FormattedLine.Heading -> {
                                        Text(
                                            text = parseInlineBold(item.text),
                                            style = baseStyle.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = ((baseStyle.fontSize.value.takeIf { !it.isNaN() } ?: 15f) + 1.5f).sp,
                                            ),
                                            color = accentColor,
                                            textAlign = TextAlign.Start,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 2.dp),
                                        )
                                    }

                                    is FormattedLine.Bullet -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.Top,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .padding(top = 8.dp)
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

                                    is FormattedLine.NumberedItem -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.Top,
                                        ) {
                                            Text(
                                                text = item.number,
                                                style = baseStyle.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                ),
                                                color = accentColor,
                                                modifier = Modifier.widthIn(min = 24.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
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
                                            textAlign = if (centerPlainSingleLine && hasOnlySinglePlainParagraph) TextAlign.Center else TextAlign.Start,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownTableCard(
    headers: List<String>,
    rows: List<List<String>>,
    textColor: Color,
    accentColor: Color,
    baseStyle: TextStyle,
) {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    val cellStyle = baseStyle.copy(
        fontSize = ((baseStyle.fontSize.value.takeIf { !it.isNaN() } ?: 14f) - 1.5f).coerceAtLeast(12f).sp,
        lineHeight = 18.sp,
    )
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(PanelElevated.copy(alpha = 0.85f))
            .border(1.dp, accentColor.copy(alpha = 0.35f), shape)
            .horizontalScroll(rememberScrollState()),
    ) {
        Column {
            if (headers.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .background(accentColor.copy(alpha = 0.14f))
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                ) {
                    for (col in 0 until colCount) {
                        val cellText = headers.getOrElse(col) { "" }
                        Text(
                            text = parseInlineBold(cellText),
                            style = cellStyle.copy(fontWeight = FontWeight.Bold),
                            color = accentColor,
                            modifier = Modifier
                                .widthIn(min = 96.dp, max = 210.dp)
                                .padding(horizontal = 8.dp),
                        )
                    }
                }
            }
            rows.forEachIndexed { rowIdx, rowCells ->
                val rowBg = if (rowIdx % 2 == 1) InputSurface.copy(alpha = 0.45f) else Color.Transparent
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(accentColor.copy(alpha = 0.16f))
                        .size(width = (colCount * 120).dp, height = 1.dp),
                )
                Row(
                    modifier = Modifier
                        .background(rowBg)
                        .padding(vertical = 7.dp, horizontal = 6.dp),
                ) {
                    for (col in 0 until colCount) {
                        val cellText = rowCells.getOrElse(col) { "" }
                        Text(
                            text = parseInlineBold(cellText),
                            style = cellStyle,
                            color = textColor,
                            modifier = Modifier
                                .widthIn(min = 96.dp, max = 210.dp)
                                .padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FencedCodeOrPromptCard(
    language: String,
    content: String,
    accentColor: Color,
) {
    val context = LocalContext.current
    var copied by remember(content) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2000L)
            copied = false
        }
    }

    val langLower = language.trim().lowercase()
    val isPhotoPrompt = langLower == PhotoPromptFlow.FENCE_PROMPT_ONLY ||
        langLower == PhotoPromptFlow.FENCE_PROMPT_WITH_FACE ||
        langLower == "prompt" ||
        langLower == "image_prompt"
    val includeFace = langLower == PhotoPromptFlow.FENCE_PROMPT_WITH_FACE
    val displayLabel = when (langLower) {
        PhotoPromptFlow.FENCE_PROMPT_WITH_FACE -> "IMAGE PROMPT + FACE"
        PhotoPromptFlow.FENCE_PROMPT_ONLY, "prompt", "image_prompt" -> "IMAGE PROMPT"
        "" -> "CODE"
        else -> language.trim().uppercase()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelElevated.copy(alpha = 0.96f))
            .border(1.dp, accentColor.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(InputSurface.copy(alpha = 0.9f))
                .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.5.sp,
                ),
                color = accentColor,
            )
            TextButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("DAKSH Block", content))
                    copied = true
                    Toast.makeText(context, "Copied ✅", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = if (copied) "Copied" else "Copy",
                    tint = if (copied) SignalEmerald else accentColor,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (copied) "Copied ✅" else if (isPhotoPrompt) "Copy Prompt" else "Copy",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = if (copied) SignalEmerald else TextPrimary,
                )
            }
        }

        Text(
            text = content,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = if (isPhotoPrompt) MaterialTheme.typography.bodySmall.fontFamily else JetBrainsMonoFontFamily,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
            ),
            color = TextPrimary,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (isPhotoPrompt) Modifier else Modifier.horizontalScroll(rememberScrollState()),
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )

        if (isPhotoPrompt) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        ReferencePhotoManager.sharePromptAndOptionalFace(
                            context = context,
                            targetPackage = ReferencePhotoManager.PKG_GEMINI,
                            targetAppName = "Gemini",
                            promptText = content,
                            includeSavedPhoto = includeFace,
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Gemini में खोलें",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                    )
                }
                OutlinedButton(
                    onClick = {
                        ReferencePhotoManager.sharePromptAndOptionalFace(
                            context = context,
                            targetPackage = ReferencePhotoManager.PKG_CHATGPT,
                            targetAppName = "ChatGPT",
                            promptText = content,
                            includeSavedPhoto = includeFace,
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, EmeraldBorder),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = NeonMint,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "ChatGPT में खोलें",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                    )
                }
            }
        }
    }
}

private fun parseResponseSegments(rawText: String): List<ResponseSegment> {
    if (!rawText.contains("```")) {
        return parseTextAndTableSegments(rawText)
    }

    val segments = mutableListOf<ResponseSegment>()
    val regex = Regex("```([a-zA-Z0-9_+-]*)\\s*\\n?([\\s\\S]*?)```")
    var cursor = 0
    for (match in regex.findAll(rawText)) {
        if (match.range.first > cursor) {
            val before = rawText.substring(cursor, match.range.first)
            segments.addAll(parseTextAndTableSegments(before))
        }
        val lang = match.groupValues[1].trim()
        val body = match.groupValues[2].trim('\n', '\r')
        if (body.isNotBlank()) {
            segments.add(ResponseSegment.CodeBlock(language = lang, content = body))
        }
        cursor = match.range.last + 1
    }
    if (cursor < rawText.length) {
        val after = rawText.substring(cursor)
        segments.addAll(parseTextAndTableSegments(after))
    }
    return segments
}

private val NUMBERED_LIST_REGEX = Regex("^(\\d+\\.)\\s+(.+)$")

private fun isMarkdownTableDivider(line: String): Boolean {
    val trimmed = line.trim()
    return trimmed.contains("|") &&
        trimmed.contains("-") &&
        trimmed.all { it == '|' || it == '-' || it == ':' || it == ' ' }
}

private fun isMarkdownTableRow(line: String): Boolean {
    val trimmed = line.trim()
    if (!trimmed.contains("|")) return false
    val pipeCount = trimmed.count { it == '|' }
    return pipeCount >= 2
}

private fun parseTableCells(line: String): List<String> {
    val trimmed = line.trim().removePrefix("|").removeSuffix("|")
    return trimmed.split("|").map { it.trim() }
}

private fun parseTextAndTableSegments(rawText: String): List<ResponseSegment> {
    val cleanedRaw = rawText
        .replace(Regex("```[a-zA-Z0-9_+-]*"), "")
        .replace("```", "")
        .trim()
    if (cleanedRaw.isEmpty()) return emptyList()

    val segments = mutableListOf<ResponseSegment>()
    val textLinesBuffer = mutableListOf<FormattedLine>()
    val rawLines = cleanedRaw.lines()
    var i = 0

    fun flushTextBuffer() {
        if (textLinesBuffer.isNotEmpty()) {
            segments.add(ResponseSegment.TextBlock(textLinesBuffer.toList()))
            textLinesBuffer.clear()
        }
    }

    while (i < rawLines.size) {
        val trimmed = rawLines[i].trim()
        if (trimmed.isEmpty()) {
            i++
            continue
        }
        if (isMarkdownTableRow(trimmed)) {
            val tableRawLines = mutableListOf<String>()
            while (i < rawLines.size) {
                val cand = rawLines[i].trim()
                if (isMarkdownTableRow(cand) || isMarkdownTableDivider(cand)) {
                    tableRawLines.add(cand)
                    i++
                } else {
                    break
                }
            }
            val dataRows = tableRawLines.filterNot { isMarkdownTableDivider(it) }.map { parseTableCells(it) }
            if (dataRows.size >= 2) {
                flushTextBuffer()
                segments.add(
                    ResponseSegment.TableBlock(
                        headers = dataRows.first(),
                        rows = dataRows.drop(1),
                    ),
                )
            } else {
                dataRows.forEach { cells ->
                    textLinesBuffer.add(FormattedLine.Paragraph(cells.joinToString(" • ")))
                }
            }
            continue
        }

        if (isMarkdownTableDivider(trimmed)) {
            i++
            continue
        }
        val numberedMatch = NUMBERED_LIST_REGEX.matchEntire(trimmed)
        when {
            trimmed.startsWith("#") -> {
                val heading = trimmed.trimStart('#').trim().replace("*", "")
                if (heading.isNotEmpty()) textLinesBuffer.add(FormattedLine.Heading(heading))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                val bullet = trimmed.drop(2).trim()
                if (bullet.isNotEmpty()) textLinesBuffer.add(FormattedLine.Bullet(bullet))
            }
            trimmed.startsWith("•") && trimmed.length > 1 -> {
                val bullet = trimmed.drop(1).trim()
                if (bullet.isNotEmpty()) textLinesBuffer.add(FormattedLine.Bullet(bullet))
            }
            numberedMatch != null -> {
                textLinesBuffer.add(
                    FormattedLine.NumberedItem(
                        number = numberedMatch.groupValues[1],
                        text = numberedMatch.groupValues[2].trim(),
                    ),
                )
            }
            else -> {
                textLinesBuffer.add(FormattedLine.Paragraph(trimmed))
            }
        }
        i++
    }
    flushTextBuffer()
    return segments
}

private fun cleanLatexToUnicode(input: String): String {
    if (!input.contains('$') && !input.contains('\\') && !input.contains('^')) return input
    var s = input
        .replace("$$", "")
        .replace("$", "")
        .replace("\\theta", "θ")
        .replace("\\alpha", "α")
        .replace("\\beta", "β")
        .replace("\\gamma", "γ")
        .replace("\\pi", "π")
        .replace("\\circ", "°")
        .replace("^°", "°")
        .replace("\\times", "×")
        .replace("\\div", "÷")
        .replace("\\pm", "±")
        .replace("\\neq", "≠")
        .replace("\\leq", "≤")
        .replace("\\geq", "≥")
        .replace("\\approx", "≈")
        .replace("\\infty", "∞")
        .replace("\\sqrt", "√")
        .replace("\\sin", "sin")
        .replace("\\cos", "cos")
        .replace("\\tan", "tan")
        .replace("\\cot", "cot")
        .replace("\\sec", "sec")
        .replace("\\csc", "csc")
        .replace("^2", "²")
        .replace("^3", "³")
        .replace("^{2}", "²")
        .replace("^{3}", "³")
    s = Regex("""\\frac\{([^}]+)\}\{([^}]+)\}""").replace(s) { "${it.groupValues[1]}/${it.groupValues[2]}" }
    s = Regex("""\\text\{([^}]+)\}""").replace(s) { it.groupValues[1] }
    s = s.replace("\\left", "").replace("\\right", "").replace("\\,", " ")
    return s
}

private fun parseInlineBold(text: String): AnnotatedString {
    val strippedCode = cleanLatexToUnicode(text.replace("`", ""))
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

