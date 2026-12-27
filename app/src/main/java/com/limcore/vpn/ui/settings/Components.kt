package com.limcore.vpn.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.ui.AppSwitch
import com.limcore.vpn.ui.LocalWideAppLayout
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.morph.MorphIcon
import com.limcore.vpn.ui.theme.LocalGradients
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.ui.theme.appBackground
import kotlin.math.roundToInt

@Composable
fun ScreenTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    val wide = LocalWideAppLayout.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .appBackground()
            .statusBarsPadding()
            .heightIn(min = if (wide) 56.dp else 64.dp)
            .padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(LucideIcons.ArrowLeft, stringResource(R.string.back)) }
        Spacer(Modifier.width(8.dp))
        Text(
            title,
            fontSize = if (wide) 18.sp else 22.sp,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/** A scrolling settings page with the design's top bar. */
@Composable
fun SettingsPage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .appBackground(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ScreenTopBar(title, onBack)
        Column(
            Modifier
                .then(if (LocalWideAppLayout.current) Modifier.widthIn(max = 760.dp) else Modifier)
                .fillMaxWidth().weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            content = content,
        )
    }
}

/** Section title above its card, in the accent color (or the accent gradient). */
@Composable
fun SectionTitle(text: String) {
    val gradient = LocalGradients.current.accent
    Text(
        text,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        style = if (gradient != null) LocalTextStyle.current.copy(brush = gradient) else LocalTextStyle.current,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 22.dp, bottom = 10.dp),
    )
}

/**
 * Rounded card of rows with thin separators that start at the text (not the card edge),
 * as in Telegram-style settings.
 */
@Composable
fun SettingsGroup(content: @Composable () -> Unit) {
    DividedRows(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer),
        content,
    )
}

/** Rows stacked vertically with separators between them that start at the text. */
@Composable
private fun DividedRows(modifier: Modifier, content: @Composable () -> Unit) {
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    // Row boundaries from the last layout, read when drawing the separators.
    val boundaries = remember { FloatArrayHolder() }
    Layout(
        content = content,
        modifier = modifier.drawWithContent {
            drawContent()
            val inset = 20.dp.toPx()
            val stroke = 1.dp.toPx()
            boundaries.values.forEach { y ->
                drawLine(divider, Offset(inset, y), Offset(size.width, y), strokeWidth = stroke)
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = placeables.sumOf { it.height }
        val lines = FloatArray((placeables.size - 1).coerceAtLeast(0))
        layout(constraints.maxWidth, height) {
            var y = 0
            placeables.forEachIndexed { index, placeable ->
                placeable.placeRelative(0, y)
                y += placeable.height
                if (index < lines.size) lines[index] = y.toFloat()
            }
            boundaries.values = lines
        }
    }
}

/**
 * Rows that a switch reveals: they slide open on a spring and fade in, and fold away
 * when it's turned off. Used inside a [SettingsGroup].
 */
@Composable
fun ExpandableRows(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) +
            fadeIn(tween(220, delayMillis = 60)),
        exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)) + fadeOut(tween(140)),
    ) {
        DividedRows(Modifier.fillMaxWidth(), content)
    }
}

/** Like [ExpandableRows] for whole blocks outside a group (titles, groups, hints). */
@Composable
fun ExpandableBlock(visible: Boolean, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) +
            fadeIn(tween(220, delayMillis = 60)),
        exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)) + fadeOut(tween(140)),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/** Plain holder so layout can hand values to drawing without triggering recomposition. */
private class FloatArrayHolder {
    var values: FloatArray = FloatArray(0)
}

@Composable
private fun RowContainer(
    onClick: (() -> Unit)?,
    quiet: Boolean = false,
    checked: Boolean? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(
                when {
                    onClick == null -> Modifier
                    checked != null -> Modifier.toggleable(checked, role = Role.Switch) { onClick() }
                    // Clickable without showing it: no ripple (the secret taps in About).
                    quiet -> Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
                    else -> Modifier.clickable(onClick = onClick)
                },
            )
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = if (checked == null) 16.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun RowTitle(title: String, subtitle: String?, color: Color, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = 16.sp, color = color)
        if (subtitle != null) {
            Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Use the space left by the row's accessories, including in the tablet detail pane. */
@Composable
private fun RowScope.SettingPair(
    title: String,
    subtitle: String? = null,
    color: Color = MaterialTheme.colorScheme.onSurface,
    singleLineTitle: Boolean = false,
    value: (@Composable (stacked: Boolean) -> Unit)? = null,
) {
    val heading: @Composable (Modifier) -> Unit = { modifier ->
        if (singleLineTitle) {
            Text(title, fontSize = 16.sp, color = color, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = modifier)
        } else {
            RowTitle(title, subtitle, color, modifier)
        }
    }
    if (value == null) {
        heading(Modifier.weight(1f))
        return
    }
    BoxWithConstraints(Modifier.weight(1f)) {
        if (maxWidth.value < 280 * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                heading(Modifier.fillMaxWidth())
                value(true)
            }
        } else {
            val valueWidth = maxWidth * 0.5f
            Row(verticalAlignment = Alignment.CenterVertically) {
                heading(Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Box(Modifier.widthIn(max = valueWidth)) { value(false) }
            }
        }
    }
}

/** Title, optional current value and a chevron when it opens something. */
@Composable
fun NavigationRow(
    title: String,
    value: String? = null,
    subtitle: String? = null,
    danger: Boolean = false,
    monoValue: Boolean = false,
    /** For a URL or the like as the title: one line, shortened in the middle. */
    singleLineTitle: Boolean = false,
    /** Taps count but nothing shows it: no chevron, no ripple. */
    quiet: Boolean = false,
    send: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    RowContainer(onClick, quiet) {
        if (value == null) {
            SettingPair(title, subtitle, color, singleLineTitle)
        } else {
            SettingPair(title, subtitle, color, singleLineTitle) { stacked ->
                SelectionContainer {
                    Text(
                        value,
                        fontSize = 14.sp,
                        fontFamily = if (monoValue) MonoFamily else null,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = if (stacked) TextAlign.Start else TextAlign.End,
                        maxLines = if (stacked) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (onClick != null && !quiet) {
            Spacer(Modifier.width(8.dp))
            Icon(
                if (send) LucideIcons.Send else LucideIcons.ChevronRight,
                null,
                Modifier.size(20.dp),
                tint = if (danger) color else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    RowContainer({ onChange(!checked) }, checked = checked) {
        RowTitle(title, subtitle, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        AppSwitch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

/** A row whose value opens a menu of options (the design's ⌃⌄ selector). */
@Composable
fun <T> ChoiceRow(title: String, options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    RowContainer({ open = true }) {
        SettingPair(title) {
            Box {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AnimatedContent(
                        targetState = selected,
                        modifier = Modifier.weight(1f, fill = false),
                        transitionSpec = {
                            (slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220))) togetherWith
                                (slideOutVertically(tween(180)) { -it / 2 } + fadeOut(tween(150)))
                        },
                        label = "choice",
                    ) { Text(label(it), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Spacer(Modifier.width(4.dp))
                    MorphIcon(
                        if (open) LucideIcons.ChevronsDownUp else LucideIcons.ChevronsUpDown,
                        null,
                        size = 18.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    options.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(label(option)) },
                            trailingIcon = if (option == selected) {
                                { Icon(LucideIcons.Check, null, Modifier.size(18.dp)) }
                            } else {
                                null
                            },
                            onClick = {
                                open = false
                                onSelect(option)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Segmented buttons inside a row (fragmentation type, font size, per-app mode). */
@Composable
fun <T> SegmentedRow(title: String?, options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null) Text(title, fontSize = 16.sp)
        Segmented(options, selected, label, onSelect)
    }
}

/** Keep a segmented control when its labels fit. Otherwise show full-width options. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    if (options.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val index = options.indexOf(selected).coerceAtLeast(0)
    val labels = options.map { label(it) }
    val measurer = rememberTextMeasurer()
    val minStyle = LocalTextStyle.current.merge(fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val segment = ((maxWidth - 8.dp) / options.size).coerceAtLeast(0.dp)
        val available = with(LocalDensity.current) { (segment - 16.dp).roundToPx() }
        val stack = segment < 48.dp || LocalDensity.current.fontScale > 1.4f ||
            labels.any { measurer.measure(it, style = minStyle, maxLines = 1, softWrap = false).size.width > available }
        if (stack) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                options.forEachIndexed { i, option ->
                    val active = i == index
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(selected = active, role = Role.RadioButton) { onSelect(option) }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = active, onClick = null)
                        Text(labels[i], fontSize = 15.sp)
                    }
                }
            }
            return@BoxWithConstraints
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(CircleShape)
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), CircleShape)
                .padding(4.dp),
        ) {
            val thumb by animateDpAsState(
                segment * index,
                spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow),
                label = "segment",
            )
            Box(
                Modifier
                    .offset { IntOffset(thumb.roundToPx(), 0) }
                    .width(segment)
                    .fillMaxHeight()
                    .shadow(2.dp, CircleShape)
                    .background(colors.secondaryContainer, CircleShape),
            )
            Row(Modifier.fillMaxSize().selectableGroup()) {
                options.forEachIndexed { i, option ->
                    val active = i == index
                    val textColor by animateColorAsState(
                        if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        label = "segmentText",
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .selectable(selected = active, role = Role.RadioButton) { onSelect(option) }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            labels[i],
                            maxLines = 1,
                            color = { textColor },
                            style = LocalTextStyle.current.merge(
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                textAlign = TextAlign.Center,
                            ),
                            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 14.sp, stepSize = 0.5.sp),
                        )
                    }
                }
            }
        }
    }
}

/** A setting whose value is a short code-like string, edited in a dialog (e.g. "50-100"). */
@Composable
fun ValueChipRow(title: String, subtitle: String?, value: String, onClick: () -> Unit) {
    RowContainer(onClick) {
        SettingPair(title, subtitle) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text(
                    value,
                    fontFamily = MonoFamily,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** Short explanation card, like the per-app mode hint in the design. */
@Composable
fun InfoCard(text: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(LucideIcons.Info, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Read-only values remain legible. [trailing] is shown next to the value. */
@Composable
fun ValueRow(
    title: String,
    value: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)?,
) {
    RowContainer(onClick) {
        SettingPair(title, subtitle) { stacked ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                trailing?.invoke()
                Text(
                    value,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = if (stacked) TextAlign.Start else TextAlign.End,
                    maxLines = if (stacked) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * A seconds slider: the range ends small and gray at the sides under the track, the
 * current value between them in a small pill, so it can't be mistaken for a limit.
 */
@Composable
fun SecondsSliderRow(value: Int, range: IntRange, onChange: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Slider(
            value = value.coerceIn(range).toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.seconds_long, range.first), fontSize = 12.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Surface(color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer, shape = RoundedCornerShape(50)) {
                AnimatedContent(value, label = "seconds") { seconds ->
                    Text(
                        stringResource(R.string.seconds_long, seconds),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
            Text(
                stringResource(R.string.seconds_long, range.last),
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
