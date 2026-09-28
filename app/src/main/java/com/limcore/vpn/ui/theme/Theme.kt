package com.limcore.vpn.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/** Colors of the "LimCore — Android" design (Material You, green, dark). */
private val LimCoreDark = darkColorScheme(
    primary = Color(0xFFB1D18A),
    onPrimary = Color(0xFF1F3701),
    primaryContainer = Color(0xFF354E16),
    onPrimaryContainer = Color(0xFFCDEDA3),
    secondaryContainer = Color(0xFF3F4A34),
    onSecondaryContainer = Color(0xFFDCE7C8),
    tertiary = Color(0xFFDDC67A),
    background = Color(0xFF12140E),
    onBackground = Color(0xFFE2E3D8),
    surface = Color(0xFF12140E),
    onSurface = Color(0xFFE2E3D8),
    onSurfaceVariant = Color(0xFFC5C8BA),
    surfaceContainerLow = Color(0xFF1A1C16),
    surfaceContainer = Color(0xFF1E201A),
    surfaceContainerHigh = Color(0xFF282B24),
    surfaceContainerHighest = Color(0xFF33362E),
    outline = Color(0xFF8F9285),
    outlineVariant = Color(0xFF44483D),
    error = Color(0xFFFFB4AB),
)

/** Numbers, protocols and ids are set in a monospace face in the design. */
val MonoFamily = FontFamily.Monospace

@Composable
fun LimCoreTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LimCoreDark, content = content)
}
