package com.limcore.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.ui.settings.SettingsRoute
import com.limcore.desktop.ui.settings.SettingsScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Top-level sections of the navigation rail, top to bottom as in Happ. */
enum class Section { SERVERS, SETTINGS, STATISTICS, LOGS, ABOUT }

@Composable
fun MainWindowContent(app: DesktopApp) {
    // The full-window "paste" card greets only the very first launch; it's marked as seen at
    // once, so a later start without servers opens the app itself.
    var onboarding by remember {
        val data = app.repository.data.value
        mutableStateOf(!app.desktop.onboarded.value && data.profiles.isEmpty() && data.subscriptions.isEmpty())
    }
    LaunchedEffect(Unit) { if (onboarding) app.desktop.onboarded.set(true) }
    var section by remember { mutableStateOf(Section.SERVERS) }
    var settingsRoute by remember { mutableStateOf<SettingsRoute>(SettingsRoute.Main) }
    var adding by remember { mutableStateOf(false) }
    val message by app.message.collectAsState()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Leaving the first-run card: it recedes while the app surfaces behind it.
        AnimatedContent(
            targetState = onboarding,
            transitionSpec = {
                (fadeIn(tween(420, delayMillis = 120, easing = Motion.Arrive)) + scaleIn(tween(520, delayMillis = 80, easing = Motion.Arrive), initialScale = 1.03f)) togetherWith
                    (fadeOut(tween(220, easing = Motion.Leave)) + scaleOut(tween(260, easing = Motion.Leave), targetScale = 0.92f))
            },
        ) { first ->
            if (first) {
                // The very first screen, as in Happ: just the paste card.
                AddScreen(
                    onSubmit = {
                        app.import(it)
                        onboarding = false
                    },
                    onSkip = { onboarding = false },
                )
            } else {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(app, section, onAdd = { adding = true }) {
                        if (it == Section.SETTINGS && section == Section.SETTINGS) settingsRoute = SettingsRoute.Main
                        section = it
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        AnimatedContent(
                            targetState = section,
                            transitionSpec = { sectionTransition(if (targetState.ordinal > initialState.ordinal) 1 else -1) },
                        ) { current ->
                            when (current) {
                                Section.SERVERS -> ServersScreen(app, onAdd = { adding = true })
                                Section.SETTINGS -> SettingsScreen(app, settingsRoute, navigate = { settingsRoute = it }) { exit ->
                                    section = when (exit) {
                                        com.limcore.desktop.ui.settings.SettingsExit.LOGS -> Section.LOGS
                                        com.limcore.desktop.ui.settings.SettingsExit.ABOUT -> Section.ABOUT
                                    }
                                }
                                Section.STATISTICS -> StatisticsScreen(app)
                                Section.LOGS -> LogsScreen(app)
                                Section.ABOUT -> AboutScreen(app)
                            }
                        }
                    }
                }
            }
        }

        ServerEditorDialog(app)

        AddConfigDialog(
            visible = adding,
            onDismiss = { adding = false },
            onAddSubscription = { url, options ->
                adding = false
                section = Section.SERVERS
                app.addSubscription(url, options)
            },
            onAddConfig = { text ->
                adding = false
                section = Section.SERVERS
                app.import(text)
            },
        )

        // Notices spring up from the bottom edge and sink back.
        AnimatedVisibility(
            visible = message != null,
            enter = slideInVertically(spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)) { it * 2 } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(220, easing = Motion.Leave)) { it * 2 } + fadeOut(tween(180)),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
        ) {
            var shown by remember { mutableStateOf("") }
            message?.let { shown = it }
            Toast(shown)
        }
        LaunchedEffect(message) {
            if (message != null) {
                delay(3500)
                app.consumeMessage()
            }
        }
    }
}

private val RailItemHeight = 46.dp

/**
 * Happ's side panel: icons only, or icons with labels once the arrow at the top unfolds it
 * (the arrow then turns to point back). One highlight glides between the items; its edge
 * bar stretches toward where it's going and pulls its tail after it.
 */
@Composable
private fun NavigationRail(app: DesktopApp, current: Section, onAdd: () -> Unit, onSelect: (Section) -> Unit) {
    val expanded by app.desktop.railExpanded.state.collectAsState()
    val width by animateDpAsState(if (expanded) 190.dp else 64.dp, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
    val arrowTurn by animateFloatAsState(if (expanded) 180f else 0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow))
    val colors = MaterialTheme.colorScheme
    // Top of every item inside the rail, measured as it's laid out.
    val tops = remember { mutableStateMapOf<Section, Float>() }
    var railTop by remember { mutableStateOf(0f) }
    val density = LocalDensity.current
    val itemHeight = with(density) { RailItemHeight.toPx() }

    Box(
        Modifier
            .width(width)
            .fillMaxHeight()
            .background(colors.surfaceContainerLow)
            .onGloballyPositioned { railTop = it.positionInRoot().y },
    ) {
        tops[current]?.let { target -> SlidingHighlight(target - railTop, itemHeight) }
        Column(Modifier.fillMaxSize().padding(vertical = 12.dp, horizontal = 8.dp)) {
            RailItem(
                LucideIcons.ArrowRight,
                if (expanded) tr("Свернуть панель", "Collapse") else tr("Развернуть панель", "Expand"),
                selected = false,
                expanded = expanded,
                showLabel = false,
                iconRotation = arrowTurn,
            ) { app.desktop.railExpanded.set(!expanded) }
            Spacer(Modifier.height(6.dp))
            // The plus opens the add window over the current page, as in Happ.
            RailItem(LucideIcons.SquarePlus, tr("Добавить", "Add"), selected = false, expanded = expanded, onClick = onAdd)
            listOf(
                Triple(Section.SERVERS, LucideIcons.Globe, tr("Серверы", "Servers")),
                Triple(Section.SETTINGS, LucideIcons.Settings, tr("Настройки", "Settings")),
                Triple(Section.STATISTICS, LucideIcons.Activity, tr("Статистика", "Statistics")),
                Triple(Section.LOGS, LucideIcons.SquareTerminal, tr("Логи", "Logs")),
            ).forEach { (section, icon, label) ->
                RailItem(
                    icon, label, current == section, expanded,
                    modifier = Modifier.onGloballyPositioned { tops[section] = it.positionInRoot().y },
                ) { onSelect(section) }
            }
            Spacer(Modifier.weight(1f))
            RailItem(
                LucideIcons.Info, tr("О программе", "About"), current == Section.ABOUT, expanded,
                modifier = Modifier.onGloballyPositioned { tops[Section.ABOUT] = it.positionInRoot().y },
            ) { onSelect(Section.ABOUT) }
        }
    }
}

/**
 * The selection: a dark tile that glides to the chosen item on a spring, and the accent bar
 * at its edge whose leading end runs ahead and trailing end catches up, so it stretches in
 * flight and snaps back to its size on arrival.
 */
@Composable
private fun SlidingHighlight(targetTop: Float, itemHeight: Float) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val inset = with(density) { 3.dp.toPx() }
    val barHalf = with(density) { 9.dp.toPx() }
    val tile = remember { Animatable(targetTop) }
    val barTop = remember { Animatable(targetTop + itemHeight / 2 - barHalf) }
    val barBottom = remember { Animatable(targetTop + itemHeight / 2 + barHalf) }
    LaunchedEffect(targetTop) {
        val center = targetTop + itemHeight / 2
        val down = center > (barTop.value + barBottom.value) / 2
        val lead = spring<Float>(dampingRatio = 0.8f, stiffness = 900f)
        val tail = spring<Float>(dampingRatio = 0.9f, stiffness = 260f)
        launch { tile.animateTo(targetTop, spring(dampingRatio = 0.82f, stiffness = 420f)) }
        launch { barTop.animateTo(center - barHalf, if (down) tail else lead) }
        barBottom.animateTo(center + barHalf, if (down) lead else tail)
    }
    Box(
        Modifier
            .offset { IntOffset(with(density) { 8.dp.roundToPx() }, (tile.value + inset).roundToInt()) }
            .padding(end = 16.dp)
            .fillMaxWidth()
            .height(with(density) { (itemHeight - 2 * inset).toDp() })
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surfaceContainerLowest),
    )
    Box(
        Modifier
            .offset { IntOffset(with(density) { 8.dp.roundToPx() }, barTop.value.roundToInt()) }
            .size(width = 3.dp, height = with(density) { (barBottom.value - barTop.value).coerceAtLeast(0f).toDp() })
            .clip(RoundedCornerShape(2.dp))
            .background(colors.primary),
    )
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun RailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    expanded: Boolean,
    modifier: Modifier = Modifier,
    showLabel: Boolean = true,
    iconRotation: Float = 0f,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint by animateColorAsState(if (selected || hovered) colors.onSurface else colors.onSurfaceVariant, tween(180))
    val hoverFill by animateColorAsState(
        if (hovered && !selected) colors.onSurface.copy(alpha = 0.06f) else Color.Transparent,
        tween(160),
    )
    val item = @Composable {
        Box(modifier.fillMaxWidth().padding(vertical = 3.dp).height(RailItemHeight - 6.dp)) {
            Row(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(8.dp))
                    .background(hoverFill)
                    .hoverable(interaction)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, label, Modifier.size(20.dp).rotate(iconRotation), tint = tint)
                // Labels slide out of the icons as the panel unfolds.
                AnimatedVisibility(
                    visible = expanded && showLabel,
                    enter = fadeIn(tween(220, delayMillis = 80)) + slideInHorizontally(tween(320, easing = Motion.Arrive)) { -it / 3 },
                    exit = fadeOut(tween(100)),
                ) {
                    Row {
                        Spacer(Modifier.width(14.dp))
                        Text(label, fontSize = 14.sp, maxLines = 1, softWrap = false, color = tint)
                    }
                }
            }
        }
    }
    if (expanded && showLabel) {
        item()
    } else {
        TooltipArea(
            tooltip = {
                Text(
                    label,
                    fontSize = 12.sp,
                    color = colors.inverseOnSurface,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(colors.inverseSurface).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            },
            tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(16.dp, 0.dp)),
        ) { item() }
    }
}
