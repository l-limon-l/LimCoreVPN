package com.limcore.vpn.ui.theme

import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.abs
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.core.graphics.ColorUtils
import com.limcore.vpn.data.ColorRole
import com.limcore.vpn.data.PaletteBase
import com.limcore.vpn.data.ThemeColors
import com.limcore.vpn.data.ThemeMode
import com.limcore.vpn.data.ThemePalette

/** Neutral dark theme: plain grays, near-white accent. */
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

/** Neutral light theme: plain grays, near-black accent. */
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

/** Numbers, protocols and ids are set in a monospace face in the design. */
val MonoFamily = FontFamily.Monospace

@Composable
fun isDarkTheme(mode: ThemeMode) = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun LimCoreTheme(
    mode: ThemeMode = ThemeMode.DARK,
    fontScale: Float = 1f,
    colors: ThemeColors = ThemeColors(),
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val dark = isDarkTheme(mode)
    val palette = colors.palette(dark)
    val scheme = colorScheme(palette, dark)
    val window = LocalWindowInfo.current.containerSize
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            // Text and icons outside a Surface/Scaffold would otherwise default to black.
            LocalContentColor provides scheme.onBackground,
            LocalDensity provides Density(density.density, density.fontScale * fontScale),
            LocalPingColors provides pingColors(palette, dark),
            LocalGradients provides gradients(palette, scheme, dark, Size(window.width.toFloat(), window.height.toFloat())),
            content = content,
        )
    }
}

/** Optional gradients of the palette; null where the user keeps plain colors. */
@Immutable
class Gradients(val accent: Brush?, val background: Brush?)

val LocalGradients = staticCompositionLocalOf { Gradients(null, null) }

/**
 * The accent runs from primary to tertiary. The background is tinted by the accent where it
 * starts and the tertiary color where it ends, in the palette's direction; it spans the whole
 * [window] from its top left corner, so every screen root and its top bar draw the same
 * continuous gradient.
 */
fun gradients(palette: ThemePalette, scheme: ColorScheme, dark: Boolean, window: Size): Gradients {
    // Only a two-color mix has a tertiary the user chose: a one-color palette keeps a flat accent
    // even if the switch was left on.
    val accent = if (palette.hasAccentGradient) Brush.linearGradient(listOf(scheme.primary, scheme.tertiary)) else null
    val background = if (palette.gradientBackground && window.height > 0f) {
        val amount = if (dark) 0.16f else 0.12f
        val (start, end) = gradientLine(palette.backgroundAngle, window)
        Brush.linearGradient(
            0f to lerp(scheme.background, scheme.primary, amount),
            0.45f to scheme.background,
            1f to lerp(scheme.background, scheme.tertiary, amount),
            start = start,
            end = end,
        )
    } else {
        null
    }
    return Gradients(accent, background)
}

/** Start and end of a CSS linear-gradient at [degrees] over [box]: corners reach the end colors. */
fun gradientLine(degrees: Int, box: Size): Pair<Offset, Offset> {
    val rad = Math.toRadians(degrees.toDouble())
    val dx = sin(rad).toFloat()
    val dy = -cos(rad).toFloat()
    val half = (abs(box.width * dx) + abs(box.height * dy)) / 2f
    val center = Offset(box.width / 2f, box.height / 2f)
    return Offset(center.x - dx * half, center.y - dy * half) to Offset(center.x + dx * half, center.y + dy * half)
}

/**
 * A screen's background: the palette's gradient when it has one. The gradient is laid over the
 * window, so a screen that doesn't start at its corner (beside the landscape rail, sliding in)
 * shows its part of the same gradient instead of a box of its own.
 */
fun Modifier.appBackground(): Modifier = composed {
    val brush = LocalGradients.current.background
    if (brush == null) return@composed background(MaterialTheme.colorScheme.background)
    val window = LocalWindowInfo.current.containerSize
    var origin by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { origin = it.positionInWindow() }.drawBehind {
        clipRect {
            translate(-origin.x, -origin.y) {
                drawRect(brush, size = Size(window.width.toFloat().coerceAtLeast(size.width), window.height.toFloat().coerceAtLeast(size.height)))
            }
        }
    }
}

/** The colors [palette] gives in the dark or light theme, the user's single colors applied. */
@Composable
fun colorScheme(palette: ThemePalette, dark: Boolean): ColorScheme {
    val context = LocalContext.current
    return palette.overrides.entries.fold(baseScheme(context, palette, dark)) { scheme, (role, argb) ->
        scheme.with(role, Color(argb))
    }
}

fun pingColors(palette: ThemePalette, dark: Boolean): PingColors {
    val base = if (dark) PingDark else PingLight
    val overrides = palette.overrides
    return PingColors(
        good = overrides[ColorRole.PING_GOOD]?.let { Color(it) } ?: base.good,
        medium = overrides[ColorRole.PING_MEDIUM]?.let { Color(it) } ?: base.medium,
        bad = overrides[ColorRole.PING_BAD]?.let { Color(it) } ?: base.bad,
    )
}

/** The color [role] has in this scheme and [ping] (what the editor shows). */
fun ColorScheme.colorOf(role: ColorRole, ping: PingColors): Color = when (role) {
    ColorRole.PRIMARY -> primary
    ColorRole.ON_PRIMARY -> onPrimary
    ColorRole.PRIMARY_CONTAINER -> primaryContainer
    ColorRole.ON_PRIMARY_CONTAINER -> onPrimaryContainer
    ColorRole.INVERSE_PRIMARY -> inversePrimary
    ColorRole.SECONDARY -> secondary
    ColorRole.ON_SECONDARY -> onSecondary
    ColorRole.SECONDARY_CONTAINER -> secondaryContainer
    ColorRole.ON_SECONDARY_CONTAINER -> onSecondaryContainer
    ColorRole.TERTIARY -> tertiary
    ColorRole.ON_TERTIARY -> onTertiary
    ColorRole.TERTIARY_CONTAINER -> tertiaryContainer
    ColorRole.ON_TERTIARY_CONTAINER -> onTertiaryContainer
    ColorRole.BACKGROUND -> background
    ColorRole.SURFACE -> surface
    ColorRole.SURFACE_VARIANT -> surfaceVariant
    ColorRole.SURFACE_CONTAINER_LOWEST -> surfaceContainerLowest
    ColorRole.SURFACE_CONTAINER_LOW -> surfaceContainerLow
    ColorRole.SURFACE_CONTAINER -> surfaceContainer
    ColorRole.SURFACE_CONTAINER_HIGH -> surfaceContainerHigh
    ColorRole.SURFACE_CONTAINER_HIGHEST -> surfaceContainerHighest
    ColorRole.INVERSE_SURFACE -> inverseSurface
    ColorRole.ON_BACKGROUND -> onBackground
    ColorRole.ON_SURFACE -> onSurface
    ColorRole.ON_SURFACE_VARIANT -> onSurfaceVariant
    ColorRole.INVERSE_ON_SURFACE -> inverseOnSurface
    ColorRole.OUTLINE -> outline
    ColorRole.OUTLINE_VARIANT -> outlineVariant
    ColorRole.ERROR -> error
    ColorRole.ON_ERROR -> onError
    ColorRole.ERROR_CONTAINER -> errorContainer
    ColorRole.ON_ERROR_CONTAINER -> onErrorContainer
    ColorRole.PING_GOOD -> ping.good
    ColorRole.PING_MEDIUM -> ping.medium
    ColorRole.PING_BAD -> ping.bad
}

private fun ColorScheme.with(role: ColorRole, c: Color): ColorScheme = when (role) {
    ColorRole.PRIMARY -> copy(primary = c)
    ColorRole.ON_PRIMARY -> copy(onPrimary = c)
    ColorRole.PRIMARY_CONTAINER -> copy(primaryContainer = c)
    ColorRole.ON_PRIMARY_CONTAINER -> copy(onPrimaryContainer = c)
    ColorRole.INVERSE_PRIMARY -> copy(inversePrimary = c)
    ColorRole.SECONDARY -> copy(secondary = c)
    ColorRole.ON_SECONDARY -> copy(onSecondary = c)
    ColorRole.SECONDARY_CONTAINER -> copy(secondaryContainer = c)
    ColorRole.ON_SECONDARY_CONTAINER -> copy(onSecondaryContainer = c)
    ColorRole.TERTIARY -> copy(tertiary = c)
    ColorRole.ON_TERTIARY -> copy(onTertiary = c)
    ColorRole.TERTIARY_CONTAINER -> copy(tertiaryContainer = c)
    ColorRole.ON_TERTIARY_CONTAINER -> copy(onTertiaryContainer = c)
    ColorRole.BACKGROUND -> copy(background = c)
    ColorRole.SURFACE -> copy(surface = c)
    ColorRole.SURFACE_VARIANT -> copy(surfaceVariant = c)
    ColorRole.SURFACE_CONTAINER_LOWEST -> copy(surfaceContainerLowest = c)
    ColorRole.SURFACE_CONTAINER_LOW -> copy(surfaceContainerLow = c)
    ColorRole.SURFACE_CONTAINER -> copy(surfaceContainer = c)
    ColorRole.SURFACE_CONTAINER_HIGH -> copy(surfaceContainerHigh = c)
    ColorRole.SURFACE_CONTAINER_HIGHEST -> copy(surfaceContainerHighest = c)
    ColorRole.INVERSE_SURFACE -> copy(inverseSurface = c)
    ColorRole.ON_BACKGROUND -> copy(onBackground = c)
    ColorRole.ON_SURFACE -> copy(onSurface = c)
    ColorRole.ON_SURFACE_VARIANT -> copy(onSurfaceVariant = c)
    ColorRole.INVERSE_ON_SURFACE -> copy(inverseOnSurface = c)
    ColorRole.OUTLINE -> copy(outline = c)
    ColorRole.OUTLINE_VARIANT -> copy(outlineVariant = c)
    ColorRole.ERROR -> copy(error = c)
    ColorRole.ON_ERROR -> copy(onError = c)
    ColorRole.ERROR_CONTAINER -> copy(errorContainer = c)
    ColorRole.ON_ERROR_CONTAINER -> copy(onErrorContainer = c)
    ColorRole.PING_GOOD, ColorRole.PING_MEDIUM, ColorRole.PING_BAD -> this
}

private fun baseScheme(context: Context, palette: ThemePalette, dark: Boolean): ColorScheme = when (palette.base) {
    PaletteBase.NEUTRAL -> if (dark) LimCoreDark else LimCoreLight
    PaletteBase.TINTED -> tintedScheme(palette.seed, palette.seed2, dark)
    PaletteBase.DYNAMIC -> when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> if (dark) LimCoreDark else LimCoreLight
        dark -> dynamicDarkColorScheme(context)
        else -> dynamicLightColorScheme(context)
    }
}

/**
 * A palette around one accent: the accent at a readable lightness, surfaces of its hue
 * with little saturation, a tertiary color from [seed2] or a bit further round the hue circle.
 */
private fun tintedScheme(seed: Int, seed2: Int?, dark: Boolean): ColorScheme {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(seed, hsl)
    val h = hsl[0]
    val s = hsl[1].coerceIn(0f, 0.9f)
    val hsl2 = FloatArray(3).also { if (seed2 != null) ColorUtils.colorToHSL(seed2, it) }
    val t = if (seed2 != null) hsl2[0] else (h + 40f) % 360f
    val ts = if (seed2 != null) hsl2[1].coerceIn(0f, 0.9f) else s * 0.5f
    fun c(hue: Float, sat: Float, light: Float) = Color.hsl(hue, sat.coerceIn(0f, 1f), light)
    return if (dark) {
        darkColorScheme(
            primary = c(h, s, 0.72f),
            onPrimary = c(h, s, 0.14f),
            primaryContainer = c(h, s * 0.5f, 0.27f),
            onPrimaryContainer = c(h, s * 0.8f, 0.9f),
            inversePrimary = c(h, s, 0.4f),
            secondary = c(h, s * 0.25f, 0.74f),
            onSecondary = c(h, s * 0.25f, 0.15f),
            secondaryContainer = c(h, s * 0.2f, 0.25f),
            onSecondaryContainer = c(h, s * 0.25f, 0.9f),
            tertiary = c(t, ts, 0.74f),
            onTertiary = c(t, ts, 0.15f),
            tertiaryContainer = c(t, ts * 0.7f, 0.26f),
            onTertiaryContainer = c(t, ts, 0.9f),
            background = c(h, s * 0.15f, 0.07f),
            onBackground = c(h, s * 0.1f, 0.91f),
            surface = c(h, s * 0.15f, 0.07f),
            onSurface = c(h, s * 0.1f, 0.91f),
            surfaceVariant = c(h, s * 0.12f, 0.18f),
            onSurfaceVariant = c(h, s * 0.1f, 0.74f),
            surfaceContainerLowest = c(h, s * 0.15f, 0.05f),
            surfaceContainerLow = c(h, s * 0.13f, 0.1f),
            surfaceContainer = c(h, s * 0.13f, 0.12f),
            surfaceContainerHigh = c(h, s * 0.12f, 0.165f),
            surfaceContainerHighest = c(h, s * 0.1f, 0.21f),
            inverseSurface = c(h, s * 0.1f, 0.9f),
            inverseOnSurface = c(h, s * 0.12f, 0.15f),
            outline = c(h, s * 0.08f, 0.56f),
            outlineVariant = c(h, s * 0.1f, 0.27f),
            error = Color(0xFFFFB4AB),
        )
    } else {
        lightColorScheme(
            primary = c(h, s, 0.4f),
            onPrimary = Color.White,
            primaryContainer = c(h, s * 0.7f, 0.88f),
            onPrimaryContainer = c(h, s, 0.15f),
            inversePrimary = c(h, s, 0.78f),
            secondary = c(h, s * 0.2f, 0.4f),
            onSecondary = Color.White,
            secondaryContainer = c(h, s * 0.3f, 0.89f),
            onSecondaryContainer = c(h, s * 0.25f, 0.13f),
            tertiary = c(t, ts * 0.9f, 0.4f),
            onTertiary = Color.White,
            tertiaryContainer = c(t, ts, 0.89f),
            onTertiaryContainer = c(t, ts * 0.9f, 0.14f),
            background = c(h, s * 0.25f, 0.98f),
            onBackground = c(h, s * 0.12f, 0.11f),
            surface = c(h, s * 0.25f, 0.98f),
            onSurface = c(h, s * 0.12f, 0.11f),
            surfaceVariant = c(h, s * 0.18f, 0.91f),
            onSurfaceVariant = c(h, s * 0.08f, 0.34f),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = c(h, s * 0.25f, 0.965f),
            surfaceContainer = c(h, s * 0.22f, 0.945f),
            surfaceContainerHigh = c(h, s * 0.2f, 0.925f),
            surfaceContainerHighest = c(h, s * 0.18f, 0.9f),
            inverseSurface = c(h, s * 0.1f, 0.18f),
            inverseOnSurface = c(h, s * 0.2f, 0.95f),
            outline = c(h, s * 0.06f, 0.48f),
            outlineVariant = c(h, s * 0.12f, 0.8f),
            error = Color(0xFFBA1A1A),
        )
    }
}
