package com.limcore.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.ui.morph.MorphIcon

val CardShape = RoundedCornerShape(8.dp)

/** One set of sizes for every screen, so rows, fields and buttons line up. */
object Ui {
    /** A settings row without a subtitle; controls inside it are centred. */
    val RowHeight = 48.dp

    /** Text fields, combo boxes and number boxes inside rows. */
    val ControlHeight = 32.dp
    val ControlShape = RoundedCornerShape(6.dp)

    /** Square icon-only buttons and the icon in them. */
    val IconButton = 32.dp
    val IconSize = 18.dp

    /** Big buttons (dialogs, empty states, ping). */
    val ButtonHeight = 36.dp
}

/** A settings page: its title (with the parent as a breadcrumb, as in Happ) above scrolling content. */
@Composable
fun Page(
    title: String,
    parent: String? = null,
    onParent: () -> Unit = {},
    scroll: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    // Each page hands its blocks their entrance order (see Modifier.entrance).
    val stagger = remember { Stagger() }
    Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
            if (parent != null) {
                Text(
                    parent,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onParent).pointerHoverIcon(PointerIcon.Hand),
                )
                Text("  ›  ", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                title,
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (parent != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            actions()
        }
        val body = Modifier.fillMaxWidth().weight(1f)
        val scrollState = rememberScrollState()
        Column(if (scroll) body.smoothWheel(scrollState).verticalScroll(scrollState) else body) {
            androidx.compose.runtime.CompositionLocalProvider(LocalStagger provides stagger) { content() }
            if (scroll) Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun SectionLabel(text: String, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().entrance().padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** Rows in one card, separated by thin lines. */
@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .entrance()
            .clip(CardShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), CardShape),
        content = content,
    )
}

@Composable
fun RowDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

@Composable
fun Hint(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.entrance().padding(top = 8.dp, start = 2.dp),
    )
}

@Composable
private fun SettingRow(onClick: (() -> Unit)?, content: @Composable RowScope.() -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Ui.RowHeight)
            .background(
                androidx.compose.animation.animateColorAsState(
                    if (hovered && onClick != null) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                    androidx.compose.animation.core.tween(160),
                ).value,
            )
            .hoverable(interaction)
            .then(if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun RowTitle(title: String, subtitle: String?, modifier: Modifier, danger: Boolean = false, enabled: Boolean = true) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val color = when {
            danger -> MaterialTheme.colorScheme.error
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            else -> MaterialTheme.colorScheme.onSurface
        }
        Text(title, fontSize = 14.sp, color = color)
        if (subtitle != null) Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Title, optional value and a chevron when it opens something. */
@Composable
fun NavRow(title: String, value: String? = null, subtitle: String? = null, danger: Boolean = false, onClick: (() -> Unit)? = null) {
    SettingRow(onClick) {
        RowTitle(title, subtitle, Modifier.weight(1f), danger)
        if (value != null) {
            Spacer(Modifier.width(12.dp))
            SelectionContainer(Modifier.widthIn(max = 420.dp)) {
                Text(value, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            Icon(LucideIcons.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A switch with Happ's "Вкл./Выкл." label next to it. */
@Composable
fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingRow(if (enabled) ({ onChange(!checked) }) else null) {
        RowTitle(title, subtitle, Modifier.weight(1f), enabled = enabled)
        Text(
            if (checked) tr("Вкл.", "On") else tr("Выкл.", "Off"),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 10.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.height(24.dp),
            colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary),
            // ✕ flows into ✓ as the switch turns on (as on Android).
            thumbContent = { MorphIcon(if (checked) LucideIcons.Check else LucideIcons.X, null, size = SwitchDefaults.IconSize) },
        )
    }
}

/** A value picked from a menu, shown in a box on the right (Happ's combo box). */
@Composable
fun <T> DropdownRow(
    title: String,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    SettingRow(null) {
        RowTitle(title, subtitle, Modifier.weight(1f), enabled = enabled)
        Dropdown(options, selected, label, enabled = enabled, onSelect = onSelect)
    }
}

@Composable
fun <T> Dropdown(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier.width(210.dp),
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(Ui.ControlHeight)
                .clip(Ui.ControlShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = if (enabled) 1f else 0.5f))
                .clickable(enabled = enabled) { open = true }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label(selected),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            MorphIcon(if (open) LucideIcons.ChevronUp else LucideIcons.ChevronDown, null, size = 14.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AppMenu(open, onDismiss = { open = false }, modifier = Modifier.widthIn(min = 160.dp)) {
            options.forEach { option ->
                MenuItem(label(option), selected = option == selected) {
                    open = false
                    onSelect(option)
                }
            }
        }
    }
}

/** A short text or number edited in place (ports, URLs); [onCommit] runs on each valid change. */
@Composable
fun TextRow(
    title: String,
    value: String,
    subtitle: String? = null,
    width: Int = 210,
    numeric: Boolean = false,
    placeholder: String = "",
    enabled: Boolean = true,
    onCommit: (String) -> Unit,
) {
    SettingRow(null) {
        RowTitle(title, subtitle, Modifier.weight(1f), enabled = enabled)
        InlineField(value, Modifier.width(width.dp), numeric, placeholder, enabled, onCommit = onCommit)
    }
}

@Composable
fun InlineField(
    value: String,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    placeholder: String = "",
    enabled: Boolean = true,
    /** No box of its own: the caller draws the frame (number fields with steppers). */
    bare: Boolean = false,
    onCommit: (String) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value) }
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = text,
        onValueChange = { new ->
            if (numeric && new.any { !it.isDigit() }) return@BasicTextField
            text = new
            onCommit(new)
        },
        enabled = enabled,
        singleLine = true,
        textStyle = TextStyle(color = if (enabled) colors.onSurface else colors.onSurfaceVariant, fontSize = 13.sp),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
        modifier = if (bare) {
            modifier.height(Ui.ControlHeight)
        } else {
            modifier
                .height(Ui.ControlHeight)
                .clip(Ui.ControlShape)
                .background(colors.surfaceContainerLowest)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(6.dp))
        },
        decorationBox = { inner ->
            Box(Modifier.fillMaxSize().padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Text(placeholder, fontSize = 13.sp, color = colors.onSurfaceVariant, maxLines = 1)
                inner()
            }
        },
    )
}

/** The design's main button (neutral: near-white on dark, near-black on light). */
@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(Ui.ButtonHeight).pointerHoverIcon(PointerIcon.Hand),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 22.dp),
        colors = ButtonDefaults.buttonColors(),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontSize = 14.sp)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        modifier
            .height(Ui.ButtonHeight)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, fontSize = 14.sp)
    }
}

@Composable
fun IconAction(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButtonBox(description, enabled, onClick) {
        Icon(
            icon,
            description,
            Modifier.size(Ui.IconSize),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.4f),
        )
    }
}

/** The square, hover-tinted frame every icon-only button uses. */
@Composable
fun IconButtonBox(description: String, enabled: Boolean = true, onClick: () -> Unit, content: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fill by androidx.compose.animation.animateColorAsState(
        if (hovered && enabled) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f) else androidx.compose.ui.graphics.Color.Transparent,
        androidx.compose.animation.core.tween(120),
    )
    Box(
        Modifier
            .size(Ui.IconButton)
            .clip(Ui.ControlShape)
            .background(fill)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClickLabel = description, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * The app's context menus: a compact card with 32 dp rows, icons on one line, a hover tint
 * and destructive items in red. Every "⋯" and right-click menu uses it.
 */
@Composable
fun AppMenu(expanded: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = modifier.widthIn(min = 180.dp).padding(horizontal = 4.dp),
        shape = RoundedCornerShape(10.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 8.dp,
        tonalElevation = 0.dp,
        content = content,
    )
}

@Composable
fun MenuItem(
    text: String,
    icon: ImageVector? = null,
    danger: Boolean = false,
    /** For choices: an accent bar marks the current one (in place of an icon). */
    selected: Boolean? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fill by androidx.compose.animation.animateColorAsState(
        if (hovered && enabled) colors.onSurface.copy(alpha = 0.08f) else androidx.compose.ui.graphics.Color.Transparent,
        androidx.compose.animation.core.tween(100),
    )
    val content = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        danger -> colors.error
        else -> colors.onSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(Ui.ControlShape)
            .background(fill)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            selected != null -> Box(
                Modifier.width(3.dp).height(14.dp).clip(RoundedCornerShape(2.dp))
                    .background(if (selected) colors.primary else androidx.compose.ui.graphics.Color.Transparent),
            )
            icon != null -> Icon(icon, null, Modifier.size(16.dp), tint = if (danger || !enabled) content else colors.onSurfaceVariant)
        }
        if (selected != null || icon != null) Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 13.sp, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A thin line between groups of menu items. */
@Composable
fun MenuDivider() = HorizontalDivider(Modifier.padding(vertical = 4.dp, horizontal = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)

/** A small caption above a group of menu items. */
@Composable
fun MenuLabel(text: String) = Text(
    text,
    fontSize = 11.sp,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 2.dp),
)

@Composable
fun TextAction(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One choice of a radio list (Happ lists ping types, per-app modes and sorting like this). */
@Composable
fun RadioRow(title: String, selected: Boolean, subtitle: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Ui.RowHeight)
            .background(colors.surfaceContainer)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A ring that fills from the middle when chosen.
        val fill by androidx.compose.animation.core.animateFloatAsState(
            if (selected) 1f else 0f,
            androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 600f),
        )
        Box(
            Modifier
                .size(18.dp)
                .border(1.5.dp, if (selected) colors.primary else colors.outline.copy(alpha = if (enabled) 1f else 0.4f), androidx.compose.foundation.shape.CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(9.dp * fill).clip(androidx.compose.foundation.shape.CircleShape).background(colors.primary))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
        }
    }
}

/** A whole number with up/down steppers, like Happ's port and interval boxes. */
@Composable
fun NumberRow(title: String, value: Int, range: IntRange, subtitle: String? = null, enabled: Boolean = true, onChange: (Int) -> Unit) {
    SettingRow(null) {
        RowTitle(title, subtitle, Modifier.weight(1f), enabled = enabled)
        Row(
            Modifier
                .height(Ui.ControlHeight)
                .clip(Ui.ControlShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InlineField(value.toString(), Modifier.width(64.dp), numeric = true, enabled = enabled, bare = true) { text ->
                text.toIntOrNull()?.takeIf { it in range }?.let(onChange)
            }
            Column(Modifier.padding(end = 4.dp)) {
                Icon(
                    LucideIcons.ChevronUp, null,
                    Modifier.size(width = 18.dp, height = 14.dp).clickable(enabled = enabled && value < range.last) { onChange(value + 1) },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    LucideIcons.ChevronDown, null,
                    Modifier.size(width = 18.dp, height = 14.dp).clickable(enabled = enabled && value > range.first) { onChange(value - 1) },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A value picked on a slider with the number beside it (Happ's request timeout). */
@Composable
fun SliderRow(title: String, value: Int, range: IntRange, suffix: String, onChange: (Int) -> Unit) {
    SettingRow(null) {
        RowTitle(title, null, Modifier.weight(1f))
        androidx.compose.material3.Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1,
            modifier = Modifier.width(160.dp),
        )
        Text("$value $suffix", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(56.dp).padding(start = 10.dp))
    }
}

/** Rows a switch reveals right under it, unfolding with the switch (Happ's fragmentation, mux). */
@Composable
fun Unfold(visible: Boolean, content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(320, easing = Motion.Arrive)) +
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 80)),
        exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(220, easing = Motion.Leave)) +
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

