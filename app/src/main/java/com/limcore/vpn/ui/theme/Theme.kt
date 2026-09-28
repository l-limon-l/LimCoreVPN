package com.limcore.vpn.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import com.limcore.vpn.data.ThemeMode

/** Colors of the "LimCore — Android" design (Material You, green). */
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

/** Light counterpart from the same green tonal palette. */
private val LimCoreLight = lightColorScheme(
    primary = Color(0xFF4C662B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCDEDA3),
    onPrimaryContainer = Color(0xFF354E16),
    secondaryContainer = Color(0xFFDCE7C8),
    onSecondaryContainer = Color(0xFF3F4A34),
    tertiary = Color(0xFF7A6700),
    background = Color(0xFFF9FAEF),
    onBackground = Color(0xFF1A1C16),
    surface = Color(0xFFF9FAEF),
    onSurface = Color(0xFF1A1C16),
    onSurfaceVariant = Color(0xFF44483D),
    surfaceContainerLow = Color(0xFFF3F4E9),
    surfaceContainer = Color(0xFFEEEFE3),
    surfaceContainerHigh = Color(0xFFE8E9DE),
    surfaceContainerHighest = Color(0xFFE2E3D8),
    outline = Color(0xFF75796C),
    outlineVariant = Color(0xFFC5C8BA),
    error = Color(0xFFBA1A1A),
)

/** Numbers, protocols and ids are set in a monospace face in the design. */
val MonoFamily = FontFamily.Monospace

@Composable
fun isDarkTheme(mode: ThemeMode) = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun LimCoreTheme(mode: ThemeMode = ThemeMode.DARK, fontScale: Float = 1f, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    MaterialTheme(colorScheme = if (isDarkTheme(mode)) LimCoreDark else LimCoreLight) {
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, density.fontScale * fontScale),
            content = content,
        )
    }
}
