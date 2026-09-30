package com.limcore.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.ConnectionState
import com.limcore.desktop.ui.settings.SettingsRoute
import com.limcore.desktop.ui.settings.SettingsScreen
import kotlinx.coroutines.delay

/** Top-level sections of the navigation rail, top to bottom as in Happ. */
enum class Section { ADD, SERVERS, SETTINGS, STATISTICS, LOGS, ABOUT }

@Composable
fun MainWindowContent(app: DesktopApp) {
    val data by app.repository.data.collectAsState()
    val onboarded by app.desktop.onboarded.state.collectAsState()
    val firstRun = !onboarded && data.profiles.isEmpty() && data.subscriptions.isEmpty()
    var section by remember { mutableStateOf(if (firstRun) Section.ADD else Section.SERVERS) }
    var settingsRoute by remember { mutableStateOf<SettingsRoute>(SettingsRoute.Main) }
    val message by app.message.collectAsState()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (section == Section.ADD && firstRun) {
            // The very first screen, as in Happ: just the paste card.
            AddScreen(
                onSubmit = {
                    app.import(it)
                    app.desktop.onboarded.set(true)
                    section = Section.SERVERS
                },
                onSkip = {
                    app.desktop.onboarded.set(true)
                    section = Section.SERVERS
                },
            )
        } else {
            androidx.compose.foundation.layout.Row(Modifier.fillMaxSize()) {
                NavigationRail(app, section) {
                    if (it == Section.SETTINGS && section == Section.SETTINGS) settingsRoute = SettingsRoute.Main
                    section = it
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    Crossfade(section) { current ->
                        when (current) {
                            Section.ADD -> AddScreen(
                                onSubmit = {
                                    app.import(it)
                                    section = Section.SERVERS
                                },
                                onSkip = null,
                            )
                            Section.SERVERS -> ServersScreen(app, onAdd = { section = Section.ADD })
                            Section.SETTINGS -> SettingsScreen(app, settingsRoute) { settingsRoute = it }
                            Section.STATISTICS -> StatisticsScreen(app)
                            Section.LOGS -> LogsScreen(app)
                            Section.ABOUT -> AboutScreen(app)
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = message != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
        ) {
            message?.let { Toast(it) }
        }
        LaunchedEffect(message) {
            if (message != null) {
                delay(3500)
                app.consumeMessage()
            }
        }
    }
}

@Composable
private fun NavigationRail(app: DesktopApp, current: Section, onSelect: (Section) -> Unit) {
    val status by app.connection.status.collectAsState()
    Column(
        Modifier
            .width(64.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RailItem(LucideIcons.ArrowRight, tr("Подключение", "Connect"), selected = false, highlight = status.state == ConnectionState.CONNECTED) {
            app.connection.toggle()
        }
        RailItem(LucideIcons.SquarePlus, tr("Добавить", "Add"), current == Section.ADD) { onSelect(Section.ADD) }
        RailItem(LucideIcons.Globe, tr("Серверы", "Servers"), current == Section.SERVERS) { onSelect(Section.SERVERS) }
        RailItem(LucideIcons.Settings, tr("Настройки", "Settings"), current == Section.SETTINGS) { onSelect(Section.SETTINGS) }
        RailItem(LucideIcons.Activity, tr("Статистика", "Statistics"), current == Section.STATISTICS) { onSelect(Section.STATISTICS) }
        RailItem(LucideIcons.SquareTerminal, tr("Логи", "Logs"), current == Section.LOGS) { onSelect(Section.LOGS) }
        Spacer(Modifier.weight(1f))
        RailItem(LucideIcons.Info, tr("О программе", "About"), current == Section.ABOUT) { onSelect(Section.ABOUT) }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun RailItem(icon: ImageVector, label: String, selected: Boolean, highlight: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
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
    ) {
        Box(Modifier.padding(vertical = 3.dp).size(width = 64.dp, height = 44.dp), contentAlignment = Alignment.Center) {
            // Happ's selection: a short bar at the left edge and a dark tile.
            if (selected) {
                Box(
                    Modifier.align(Alignment.CenterStart).padding(start = 2.dp).size(width = 3.dp, height = 18.dp)
                        .clip(RoundedCornerShape(2.dp)).background(colors.primary),
                )
            }
            Box(
                Modifier
                    .size(width = 48.dp, height = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) colors.surfaceContainerLowest else Color.Transparent)
                    .clickable(onClick = onClick)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    label,
                    Modifier.size(20.dp),
                    tint = when {
                        highlight -> LocalPingColors.current.good
                        selected -> colors.onSurface
                        else -> colors.onSurfaceVariant
                    },
                )
            }
        }
    }
}
