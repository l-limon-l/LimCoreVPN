package com.limcore.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.ThemeMode
import java.util.Locale

// The Android app's palettes, unchanged (app/.../ui/theme/Theme.kt): keep both in sync.

private val LimCoreDark = darkColorScheme(
    primary = Color(0xFFE6E6E6),
    onPrimary = Color(0xFF1A1A1A),
    primaryContainer = Color(0xFF3A3A3A),
    onPrimaryContainer = Color(0xFFF0F0F0),
    secondary = Color(0xFFBDBDBD),
    onSecondary = Color(0xFF1A1A1A),
    secondaryContainer = Color(0xFF333333),
    onSecondaryContainer = Color(0xFFEDEDED),
    tertiary = Color(0xFFCFCFCF),
    background = Color(0xFF121212),
    onBackground = Color(0xFFE6E6E6),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFE6E6E6),
    surfaceVariant = Color(0xFF2A2A2A),
    onSurfaceVariant = Color(0xFFB8B8B8),
    surfaceContainerLowest = Color(0xFF0D0D0D),
    surfaceContainerLow = Color(0xFF1B1B1B),
    surfaceContainer = Color(0xFF1F1F1F),
    surfaceContainerHigh = Color(0xFF2A2A2A),
    surfaceContainerHighest = Color(0xFF353535),
    outline = Color(0xFF8A8A8A),
    outlineVariant = Color(0xFF3F3F3F),
    error = Color(0xFFFFB4AB),
)

private val LimCoreLight = lightColorScheme(
    primary = Color(0xFF1F1F1F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDDDDDD),
    onPrimaryContainer = Color(0xFF1B1B1B),
    secondary = Color(0xFF5C5C5C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0E0E0),
    onSecondaryContainer = Color(0xFF1B1B1B),
    tertiary = Color(0xFF5A5A5A),
    background = Color(0xFFFAFAFA),
    onBackground = Color(0xFF1B1B1B),
    surface = Color(0xFFFAFAFA),
    onSurface = Color(0xFF1B1B1B),
    surfaceVariant = Color(0xFFE8E8E8),
    onSurfaceVariant = Color(0xFF555555),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F3F3),
    surfaceContainer = Color(0xFFEEEEEE),
    surfaceContainerHigh = Color(0xFFE8E8E8),
    surfaceContainerHighest = Color(0xFFE2E2E2),
    outline = Color(0xFF7A7A7A),
    outlineVariant = Color(0xFFCACACA),
    error = Color(0xFFBA1A1A),
)

/** Delay quality colors; semantic, so they stay readable in a gray theme. */
data class PingColors(val good: Color, val medium: Color, val bad: Color)

private val PingDark = PingColors(good = Color(0xFF81C784), medium = Color(0xFFFFD54F), bad = Color(0xFFE57373))
private val PingLight = PingColors(good = Color(0xFF2E7D32), medium = Color(0xFFC77800), bad = Color(0xFFC62828))

val LocalPingColors = staticCompositionLocalOf { PingDark }

/** Russian UI (else English). */
val LocalRussian = staticCompositionLocalOf { true }

val MonoFamily = FontFamily.Monospace

/** The text in the UI language: every string exists in Russian and English. */
@Composable
fun tr(ru: String, en: String): String = if (LocalRussian.current) ru else en

fun isRussian(language: AppLanguage) = when (language) {
    AppLanguage.RUSSIAN -> true
    AppLanguage.ENGLISH -> false
    AppLanguage.AUTO -> Locale.getDefault().language in setOf("ru", "be", "uk", "kk")
}

@Composable
fun isDarkTheme(mode: ThemeMode) = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun LimCoreTheme(mode: ThemeMode, language: AppLanguage, scale: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val dark = isDarkTheme(mode)
    val scheme = if (dark) LimCoreDark else LimCoreLight
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalContentColor provides scheme.onBackground,
            LocalDensity provides Density(density.density * scale, density.fontScale),
            LocalPingColors provides if (dark) PingDark else PingLight,
            LocalRussian provides isRussian(language),
            // Right-click menus of text fields (copy, paste, select all) in the theme's colours.
            androidx.compose.foundation.LocalContextMenuRepresentation provides androidx.compose.foundation.DefaultContextMenuRepresentation(
                backgroundColor = scheme.surfaceContainerHigh,
                textColor = scheme.onSurface,
                itemHoverColor = scheme.onSurface.copy(alpha = 0.08f),
            ),
            content = content,
        )
    }
}
