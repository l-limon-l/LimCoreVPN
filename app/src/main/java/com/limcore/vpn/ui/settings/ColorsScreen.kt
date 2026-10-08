package com.limcore.vpn.ui.settings

import kotlin.math.roundToInt
import androidx.compose.material3.Slider
import com.limcore.vpn.ui.theme.gradientLine
import androidx.compose.ui.draw.rotate
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ColorGroup
import com.limcore.vpn.data.ColorRole
import com.limcore.vpn.data.PaletteBase
import com.limcore.vpn.data.ThemeColors
import com.limcore.vpn.data.ThemePalette
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.ui.theme.PingColors
import com.limcore.vpn.ui.theme.colorOf
import com.limcore.vpn.ui.theme.colorScheme
import com.limcore.vpn.ui.theme.gradients
import com.limcore.vpn.ui.theme.isDarkTheme
import com.limcore.vpn.ui.theme.pingColors
import kotlinx.serialization.json.Json

private val colorsJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
}

/** What the color picker is open for. */
private sealed interface Picking {
    data class Role(val role: ColorRole) : Picking
    data object Seed : Picking

    /** A custom mix: its first color, then [MixEnd] for the second. */
    data object MixStart : Picking
    data class MixEnd(val start: Int) : Picking
}

/**
 * Colors of the dark and the light theme, each customized on its own: a palette (neutral,
 * an accent, a two-color mix, wallpaper colors), gradients and any single color, with a preview.
 */
@Composable
fun ColorsScreen(settings: AppSettings, onBack: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val colors by settings.themeColors.state.collectAsStateWithLifecycle()
    val themeMode by settings.theme.state.collectAsStateWithLifecycle()
    val systemDark = isDarkTheme(themeMode)
    var editDark by rememberSaveable { mutableStateOf(systemDark) }
    var picking by remember { mutableStateOf<Picking?>(null) }
    var confirmResetAll by remember { mutableStateOf(false) }
    val palette = colors.palette(editDark)
    val scheme = colorScheme(palette, editDark)
    val ping = pingColors(palette, editDark)
    // Defaults of the edited theme: its palette without the user's single colors.
    val bare = palette.copy(overrides = emptyMap())
    val defaultScheme = colorScheme(bare, editDark)
    val defaultPing = pingColors(bare, editDark)
    val overrides = palette.overrides
    val importFailed = stringResource(R.string.colors_import_failed)
    val imported = stringResource(R.string.colors_imported)
    val copied = stringResource(R.string.copied)
    val setPalette: (ThemePalette) -> Unit = { settings.themeColors.set(colors.withPalette(editDark, it)) }

    SettingsPage(stringResource(R.string.colors), onBack) {
        Spacer(Modifier.height(8.dp))
        PalettePreview(palette, scheme, ping, editDark)
        Spacer(Modifier.height(12.dp))
        Box(Modifier.padding(horizontal = 12.dp)) {
            Segmented(listOf(true, false), editDark, { stringResource(if (it) R.string.theme_dark else R.string.theme_light) }) {
                editDark = it
            }
        }
        HintText(stringResource(if (editDark) R.string.colors_editing_dark else R.string.colors_editing_light))

        SectionTitle(stringResource(R.string.palette))
        PaletteChooser(palette, editDark, onSelect = setPalette, onCustom = { picking = Picking.Seed })

        SectionTitle(stringResource(R.string.gradients))
        MixChooser(palette, onSelect = setPalette, onCustom = { picking = Picking.MixStart })
        Spacer(Modifier.height(12.dp))
        SettingsGroup {
            // The accent gradient runs to a mix's second color: with one color there's nothing to run to.
            if (palette.isMix) {
                SwitchRow(stringResource(R.string.gradient_accent), palette.gradientAccent, stringResource(R.string.gradient_accent_hint)) {
                    setPalette(palette.copy(gradientAccent = it))
                }
            }
            SwitchRow(stringResource(R.string.gradient_background), palette.gradientBackground) {
                setPalette(palette.copy(gradientBackground = it))
            }
        }
        ExpandableBlock(palette.gradientBackground) {
            Spacer(Modifier.height(12.dp))
            AngleChooser(palette, scheme, onSelect = setPalette)
        }

        ColorGroup.entries.forEach { group ->
            SectionTitle(stringResource(groupLabel(group)))
            SettingsGroup {
                ColorRole.entries.filter { it.group == group }.forEach { role ->
                    ColorRow(
                        title = stringResource(roleLabel(role)),
                        color = scheme.colorOf(role, ping),
                        changed = role in overrides,
                    ) { picking = Picking.Role(role) }
                }
            }
        }

        SectionTitle(stringResource(R.string.colors_manage))
        SettingsGroup {
            NavigationRow(stringResource(if (editDark) R.string.colors_copy_to_light else R.string.colors_copy_to_dark)) {
                settings.themeColors.set(colors.withPalette(!editDark, palette))
                onMessage(copied)
            }
            NavigationRow(stringResource(R.string.export_to_clipboard)) {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("LimCore", colorsJson.encodeToString(ThemeColors.serializer(), colors)))
                onMessage(copied)
            }
            NavigationRow(stringResource(R.string.import_from_clipboard)) {
                val text = context.getSystemService(ClipboardManager::class.java)
                    .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                val parsed = text?.let { runCatching { colorsJson.decodeFromString(ThemeColors.serializer(), it.trim()) }.getOrNull() }
                if (parsed == null) {
                    onMessage(importFailed)
                } else {
                    settings.themeColors.set(parsed)
                    onMessage(imported)
                }
            }
            NavigationRow(stringResource(R.string.colors_reset_theme)) { setPalette(ThemePalette()) }
            NavigationRow(stringResource(R.string.colors_reset_all), danger = true) { confirmResetAll = true }
        }
    }

    when (val p = picking) {
        is Picking.Role -> ColorPickerDialog(
            title = stringResource(roleLabel(p.role)),
            initial = scheme.colorOf(p.role, ping),
            onPick = {
                setPalette(palette.withColor(p.role, it.toArgb()))
                picking = null
            },
            onReset = if (p.role in overrides) {
                {
                    setPalette(palette.withColor(p.role, null))
                    picking = null
                }
            } else {
                null
            },
            onDismiss = { picking = null },
            default = defaultScheme.colorOf(p.role, defaultPing),
        )
        Picking.Seed -> ColorPickerDialog(
            title = stringResource(R.string.palette_accent),
            initial = Color(palette.seed),
            onPick = {
                setPalette(palette.plain(PaletteBase.TINTED, seed = it.copy(alpha = 1f).toArgb()))
                picking = null
            },
            onReset = null,
            onDismiss = { picking = null },
            showAlpha = false,
        )
        Picking.MixStart -> ColorPickerDialog(
            title = stringResource(R.string.gradient_first),
            initial = Color(palette.seed),
            onPick = { picking = Picking.MixEnd(it.copy(alpha = 1f).toArgb()) },
            onReset = null,
            onDismiss = { picking = null },
            showAlpha = false,
        )
        is Picking.MixEnd -> ColorPickerDialog(
            title = stringResource(R.string.gradient_second),
            initial = Color(palette.seed2 ?: palette.seed),
            onPick = {
                setPalette(palette.withMix(p.start, it.copy(alpha = 1f).toArgb()))
                picking = null
            },
            onReset = null,
            onDismiss = { picking = null },
            showAlpha = false,
        )
        null -> Unit
    }
    if (confirmResetAll) {
        ConfirmDialog(
            title = stringResource(R.string.colors_reset_all_confirm),
            onConfirm = {
                settings.themeColors.set(ThemeColors())
                confirmResetAll = false
            },
            onDismiss = { confirmResetAll = false },
            confirmLabel = R.string.reset,
        )
    }
}

/**
 * A one-color palette. Coming from a mix it also turns the accent gradient off, the way picking a
 * mix turned it on: on one color it would run into a tertiary the user never chose.
 */
private fun ThemePalette.plain(base: PaletteBase, seed: Int = this.seed) = copy(
    base = base,
    seed = seed,
    seed2 = null,
    gradientAccent = gradientAccent && (seed2 == null || this.base != PaletteBase.TINTED),
)

/** A two-color mix; turning one on from a plain palette also turns its gradients on. */
private fun ThemePalette.withMix(start: Int, end: Int) = copy(
    base = PaletteBase.TINTED,
    seed = start,
    seed2 = end,
    gradientAccent = gradientAccent || seed2 == null,
    gradientBackground = gradientBackground || seed2 == null,
)

/** The edited theme's colors on a few real components, whatever theme the app shows now. */
@Composable
private fun PalettePreview(palette: ThemePalette, scheme: ColorScheme, ping: PingColors, dark: Boolean) {
    val shape = RoundedCornerShape(24.dp)
    var box by remember { mutableStateOf(Size.Zero) }
    val gradients = gradients(palette, scheme, dark, box)
    MaterialTheme(colorScheme = scheme) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(shape)
                .onSizeChanged { box = Size(it.width.toFloat(), it.height.toFloat()) }
                .then(if (gradients.background != null) Modifier.background(gradients.background) else Modifier.background(scheme.background))
                .border(1.dp, scheme.outlineVariant, shape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "LimCore",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.primary,
                style = gradients.accent?.let { LocalTextStyle.current.copy(brush = it) } ?: LocalTextStyle.current,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(scheme.surfaceContainer)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(scheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) { Icon(LucideIcons.Globe, null, Modifier.size(18.dp), tint = scheme.onPrimaryContainer) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.colors_preview_server), fontSize = 15.sp, color = scheme.onSurface)
                    Text("VLESS · Reality", fontSize = 12.sp, fontFamily = MonoFamily, color = scheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ping.good to "42", ping.medium to "310", ping.bad to "900").forEach { (color, ms) ->
                        Text(ms, fontSize = 12.sp, fontFamily = MonoFamily, color = color)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // The connected power button in miniature.
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .then(if (gradients.accent != null) Modifier.background(gradients.accent) else Modifier.background(scheme.primary)),
                    contentAlignment = Alignment.Center,
                ) { Icon(LucideIcons.ShieldCheck, null, Modifier.size(20.dp), tint = scheme.onPrimary) }
                Button(onClick = {}) { Text(stringResource(R.string.connect)) }
                Spacer(Modifier.weight(1f))
                Switch(checked = true, onCheckedChange = null)
            }
        }
    }
}

/** Neutral, wallpaper, the ready accents and a custom accent, as round swatches. */
@Composable
private fun PaletteChooser(palette: ThemePalette, dark: Boolean, onSelect: (ThemePalette) -> Unit, onCustom: () -> Unit) {
    val context = LocalContext.current
    val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val solid = palette.base == PaletteBase.TINTED && palette.seed2 == null
    val customSeed = solid && palette.seed !in ThemePalette.SEEDS
    val selectedName = when {
        palette.base == PaletteBase.NEUTRAL -> stringResource(R.string.palette_neutral)
        palette.base == PaletteBase.DYNAMIC -> stringResource(R.string.palette_wallpaper)
        palette.seed2 != null -> stringResource(R.string.palette_mix)
        customSeed -> stringResource(R.string.palette_custom)
        else -> stringResource(R.string.palette_accent_named, hex(Color(palette.seed), alpha = false))
    }
    SwatchCard(selectedName) {
        Swatch(
            selected = palette.base == PaletteBase.NEUTRAL,
            fill = { drawHalves(Color(0xFF1F1F1F), Color(0xFFE6E6E6)) },
        ) { onSelect(palette.plain(PaletteBase.NEUTRAL)) }
        if (dynamicAvailable) {
            val wallpaper = remember(dark) {
                if (dark) dynamicDarkColorScheme(context).primary else dynamicLightColorScheme(context).primary
            }
            Swatch(
                selected = palette.base == PaletteBase.DYNAMIC,
                fill = { drawRect(wallpaper) },
                icon = LucideIcons.Image,
                iconTint = if (wallpaper.luminance() > 0.5f) Color.Black else Color.White,
            ) { onSelect(palette.plain(PaletteBase.DYNAMIC)) }
        }
        ThemePalette.SEEDS.forEach { seed ->
            Swatch(
                selected = solid && palette.seed == seed,
                fill = { drawRect(Color(seed)) },
            ) { onSelect(palette.plain(PaletteBase.TINTED, seed = seed)) }
        }
        val customColor = if (customSeed) Color(palette.seed) else MaterialTheme.colorScheme.surfaceContainerHighest
        Swatch(
            selected = customSeed,
            fill = { drawRect(customColor) },
            icon = LucideIcons.Pencil,
            iconTint = if (customColor.luminance() > 0.5f) Color.Black else MaterialTheme.colorScheme.onSurface,
            onClick = onCustom,
        )
    }
}

/** Ready two-color mixes and a custom one, as diagonal gradient swatches. */
@Composable
private fun MixChooser(palette: ThemePalette, onSelect: (ThemePalette) -> Unit, onCustom: () -> Unit) {
    val mix = palette.seed2?.takeIf { palette.base == PaletteBase.TINTED }?.let { palette.seed to it }
    val customMix = mix != null && mix !in ThemePalette.MIXES
    val selectedName = if (mix != null) {
        "${hex(Color(mix.first), alpha = false)} → ${hex(Color(mix.second), alpha = false)}"
    } else {
        stringResource(R.string.gradients_none)
    }
    SwatchCard(selectedName) {
        ThemePalette.MIXES.forEach { (a, b) ->
            Swatch(
                selected = mix == (a to b),
                fill = { drawRect(Brush.linearGradient(listOf(Color(a), Color(b)), Offset.Zero, Offset(size.width, size.height))) },
            ) { onSelect(palette.withMix(a, b)) }
        }
        val customFill = if (customMix) {
            Brush.linearGradient(listOf(Color(mix!!.first), Color(mix.second)))
        } else {
            Brush.linearGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.surfaceContainerHighest))
        }
        Swatch(
            selected = customMix,
            fill = { drawRect(customFill) },
            icon = LucideIcons.Pencil,
            iconTint = if (customMix) Color.White else MaterialTheme.colorScheme.onSurface,
            onClick = onCustom,
        )
    }
}

/**
 * The background gradient's direction on a slider, any angle: a swatch shaded that way with an
 * arrow along it, and the screens behind follow as it moves.
 */
@Composable
private fun AngleChooser(palette: ThemePalette, scheme: ColorScheme, onSelect: (ThemePalette) -> Unit) {
    val ends = listOf(scheme.primary, scheme.tertiary)
    val colors = MaterialTheme.colorScheme
    var angle by remember(palette.backgroundAngle) { mutableFloatStateOf(palette.backgroundAngle.toFloat()) }
    Row(
        Modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .drawBehind {
                    val (start, end) = gradientLine(angle.roundToInt(), size)
                    drawRect(Brush.linearGradient(ends, start, end))
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(LucideIcons.ArrowUp, null, Modifier.size(20.dp).rotate(angle), tint = scheme.onPrimary)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.gradient_angle, angle.roundToInt()), fontSize = 13.sp, color = colors.onSurfaceVariant)
            Slider(
                value = angle,
                onValueChange = {
                    angle = it
                    onSelect(palette.copy(backgroundAngle = it.roundToInt() % 360))
                },
                valueRange = 0f..359f,
            )
        }
    }
}

/** A card with a scrolling row of swatches and the chosen one's name under it. */
@Composable
private fun SwatchCard(caption: String, swatches: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(vertical = 14.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) { swatches() }
        Text(
            caption,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp),
        )
    }
}

@Composable
private fun Swatch(
    selected: Boolean,
    fill: DrawScope.() -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconTint: Color = Color.White,
    /** Turns [icon] by this many degrees and keeps it when selected (the ring shows the choice). */
    iconRotation: Float? = null,
    onClick: () -> Unit,
) {
    val ring = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .drawBehind {
                if (selected) drawCircle(ring, style = Stroke(2.dp.toPx()))
            }
            .padding(if (selected) 5.dp else 2.dp)
            .clip(CircleShape)
            .drawBehind(fill),
        contentAlignment = Alignment.Center,
    ) {
        when {
            icon != null && iconRotation != null -> Icon(icon, null, Modifier.size(18.dp).rotate(iconRotation), tint = iconTint)
            selected -> Icon(LucideIcons.Check, null, Modifier.size(18.dp), tint = iconTint.takeIf { icon != null } ?: Color.White)
            icon != null -> Icon(icon, null, Modifier.size(18.dp), tint = iconTint)
        }
    }
}

private fun DrawScope.drawHalves(left: Color, right: Color) {
    drawRect(left, size = Size(size.width / 2, size.height))
    drawRect(right, topLeft = Offset(size.width / 2, 0f), size = Size(size.width / 2, size.height))
}

/** A color: swatch, name, hex; a dot marks one the user changed. */
@Composable
private fun ColorRow(title: String, color: Color, changed: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, color = colors.onSurface)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hex(color), fontSize = 12.sp, fontFamily = MonoFamily, color = colors.onSurfaceVariant)
                if (changed) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primary))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.color_changed), fontSize = 12.sp, color = colors.primary)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        ColorChip(color, Modifier.size(36.dp))
    }
}

/** A color over a checkerboard, so transparency shows. */
@Composable
private fun ColorChip(color: Color, modifier: Modifier) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .drawBehind {
                if (color.alpha < 1f) drawChecker()
                drawRect(color)
            }
            .border(1.dp, outline, RoundedCornerShape(10.dp)),
    )
}

private fun DrawScope.drawChecker() {
    val cell = 6.dp.toPx()
    drawRect(Color.White)
    var y = 0f
    var row = 0
    while (y < size.height) {
        var x = if (row % 2 == 0) 0f else cell
        while (x < size.width) {
            drawRect(Color(0xFFCCCCCC), Offset(x, y), Size(cell, cell))
            x += cell * 2
        }
        y += cell
        row++
    }
}

/**
 * HSV picker: saturation/value square, hue and alpha bars, hex field; [default] is shown
 * next to the current color, [onReset] brings it back.
 */
@Composable
private fun ColorPickerDialog(
    title: String,
    initial: Color,
    onPick: (Color) -> Unit,
    onReset: (() -> Unit)?,
    onDismiss: () -> Unit,
    default: Color? = null,
    showAlpha: Boolean = true,
) {
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) } }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var value by remember { mutableFloatStateOf(hsv[2]) }
    var alpha by remember { mutableFloatStateOf(if (showAlpha) initial.alpha else 1f) }
    val current = Color.hsv(hue, sat, value, alpha)
    var hexText by remember { mutableStateOf(hex(current, showAlpha).removePrefix("#")) }
    fun changed() {
        hexText = hex(Color.hsv(hue, sat, value, alpha), showAlpha).removePrefix("#")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val hueColor = Color.hsv(hue, 1f, 1f)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .drawBehind {
                            drawRect(hueColor)
                            drawRect(Brush.horizontalGradient(listOf(Color.White, Color.Transparent)))
                            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                            thumb(Offset(sat * size.width, (1 - value) * size.height))
                        }
                        .dragInput { pos, size ->
                            sat = (pos.x / size.width).coerceIn(0f, 1f)
                            value = 1 - (pos.y / size.height).coerceIn(0f, 1f)
                            changed()
                        },
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .drawBehind {
                            drawRect(Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }))
                            thumb(Offset(hue / 360f * size.width, size.height / 2))
                        }
                        .dragInput { pos, size ->
                            hue = (pos.x / size.width).coerceIn(0f, 1f) * 359.9f
                            changed()
                        },
                )
                if (showAlpha) {
                    val opaque = Color.hsv(hue, sat, value)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .drawBehind {
                                drawChecker()
                                drawRect(Brush.horizontalGradient(listOf(opaque.copy(alpha = 0f), opaque)))
                                thumb(Offset(alpha * size.width, size.height / 2))
                            }
                            .dragInput { pos, size ->
                                alpha = (pos.x / size.width).coerceIn(0f, 1f)
                                changed()
                            },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.size(width = 64.dp, height = 44.dp).clip(RoundedCornerShape(10.dp))) {
                        if (default != null) ColorChip(default, Modifier.weight(1f).fillMaxHeight())
                        ColorChip(current, Modifier.weight(1f).fillMaxHeight())
                    }
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(
                        value = hexText,
                        onValueChange = { text ->
                            val clean = text.removePrefix("#").filter { it.isLetterOrDigit() }.take(if (showAlpha) 8 else 6)
                            hexText = clean
                            parseHex(clean)?.let { c ->
                                val parsed = FloatArray(3)
                                android.graphics.Color.colorToHSV(c.toArgb(), parsed)
                                hue = parsed[0]
                                sat = parsed[1]
                                value = parsed[2]
                                alpha = if (showAlpha) c.alpha else 1f
                            }
                        },
                        prefix = { Text("#", fontFamily = MonoFamily) },
                        singleLine = true,
                        isError = parseHex(hexText) == null,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = MonoFamily),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (default != null) {
                    Text(
                        stringResource(R.string.color_default, hex(default)),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(current) }, enabled = parseHex(hexText) != null) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            Row {
                if (onReset != null) TextButton(onClick = onReset) { Text(stringResource(R.string.reset)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

private fun DrawScope.thumb(center: Offset) {
    val r = 9.dp.toPx()
    drawCircle(Color.Black.copy(alpha = 0.35f), r + 1.5.dp.toPx(), center, style = Stroke(1.dp.toPx()))
    drawCircle(Color.White, r, center, style = Stroke(3.dp.toPx()))
}

/** Reports the pointer position (and the element size) from the first touch until it lifts. */
private fun Modifier.dragInput(onPosition: (Offset, IntSize) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        onPosition(down.position, size)
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            change.consume()
            onPosition(change.position, size)
        }
    }
}

/** #RRGGBB, or #AARRGGBB when the color isn't opaque. */
private fun hex(color: Color, alpha: Boolean = true): String {
    val argb = color.toArgb()
    return if (alpha && color.alpha < 1f) "#%08X".format(argb) else "#%06X".format(argb and 0xFFFFFF)
}

private fun parseHex(text: String): Color? {
    val clean = text.removePrefix("#")
    if (clean.length != 6 && clean.length != 8) return null
    val v = clean.toLongOrNull(16) ?: return null
    return Color(if (clean.length == 6) (0xFF000000 or v).toInt() else v.toInt())
}

private fun groupLabel(group: ColorGroup) = when (group) {
    ColorGroup.ACCENT -> R.string.color_group_accent
    ColorGroup.SURFACES -> R.string.color_group_surfaces
    ColorGroup.TEXT -> R.string.color_group_text
    ColorGroup.LINES -> R.string.color_group_lines
    ColorGroup.STATUS -> R.string.color_group_status
}

private fun roleLabel(role: ColorRole) = when (role) {
    ColorRole.PRIMARY -> R.string.color_primary
    ColorRole.ON_PRIMARY -> R.string.color_on_primary
    ColorRole.PRIMARY_CONTAINER -> R.string.color_primary_container
    ColorRole.ON_PRIMARY_CONTAINER -> R.string.color_on_primary_container
    ColorRole.INVERSE_PRIMARY -> R.string.color_inverse_primary
    ColorRole.SECONDARY -> R.string.color_secondary
    ColorRole.ON_SECONDARY -> R.string.color_on_secondary
    ColorRole.SECONDARY_CONTAINER -> R.string.color_secondary_container
    ColorRole.ON_SECONDARY_CONTAINER -> R.string.color_on_secondary_container
    ColorRole.TERTIARY -> R.string.color_tertiary
    ColorRole.ON_TERTIARY -> R.string.color_on_tertiary
    ColorRole.TERTIARY_CONTAINER -> R.string.color_tertiary_container
    ColorRole.ON_TERTIARY_CONTAINER -> R.string.color_on_tertiary_container
    ColorRole.BACKGROUND -> R.string.color_background
    ColorRole.SURFACE -> R.string.color_surface
    ColorRole.SURFACE_VARIANT -> R.string.color_surface_variant
    ColorRole.SURFACE_CONTAINER_LOWEST -> R.string.color_surface_container_lowest
    ColorRole.SURFACE_CONTAINER_LOW -> R.string.color_surface_container_low
    ColorRole.SURFACE_CONTAINER -> R.string.color_surface_container
    ColorRole.SURFACE_CONTAINER_HIGH -> R.string.color_surface_container_high
    ColorRole.SURFACE_CONTAINER_HIGHEST -> R.string.color_surface_container_highest
    ColorRole.INVERSE_SURFACE -> R.string.color_inverse_surface
    ColorRole.ON_BACKGROUND -> R.string.color_on_background
    ColorRole.ON_SURFACE -> R.string.color_on_surface
    ColorRole.ON_SURFACE_VARIANT -> R.string.color_on_surface_variant
    ColorRole.INVERSE_ON_SURFACE -> R.string.color_inverse_on_surface
    ColorRole.OUTLINE -> R.string.color_outline
    ColorRole.OUTLINE_VARIANT -> R.string.color_outline_variant
    ColorRole.ERROR -> R.string.color_error
    ColorRole.ON_ERROR -> R.string.color_on_error
    ColorRole.ERROR_CONTAINER -> R.string.color_error_container
    ColorRole.ON_ERROR_CONTAINER -> R.string.color_on_error_container
    ColorRole.PING_GOOD -> R.string.color_ping_good
    ColorRole.PING_MEDIUM -> R.string.color_ping_medium
    ColorRole.PING_BAD -> R.string.color_ping_bad
}
