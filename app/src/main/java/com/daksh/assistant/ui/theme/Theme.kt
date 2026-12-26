package com.daksh.assistant.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DakshDarkColorScheme = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = VoidBlack,
    primaryContainer = PanelElevated,
    onPrimaryContainer = NeonMint,
    secondary = NeonMint,
    onSecondary = VoidBlack,
    secondaryContainer = DeepTeal,
    onSecondaryContainer = TextPrimary,
    tertiary = TealCyan,
    onTertiary = VoidBlack,
    background = VoidBlack,
    onBackground = TextPrimary,
    surface = PanelSolid,
    onSurface = TextPrimary,
    surfaceVariant = PanelElevated,
    onSurfaceVariant = TextSecondary,
    outline = EmeraldBorder,
    outlineVariant = EmeraldSubtleBorder,
    error = SignalDanger,
    onError = TextPrimary,
    errorContainer = DangerWash,
    onErrorContainer = SignalDanger,
)

private val DakshShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun DakshTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DakshDarkColorScheme,
        typography = DakshTypography,
        shapes = DakshShapes,
        content = content,
    )
}
