package com.limcore.desktop.ui

import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.ConnectionState
import com.limcore.desktop.data.TunnelMode
import com.limcore.desktop.ui.morph.MorphIcon

/**
 * The tray menu: LimCore's own popup instead of the plain Windows one. Status and server
 * at the top, the connect button, the mode, a quick server switch with delays, then open
 * and exit. It grows out of the corner nearest the tray.
 */
@Composable
fun TrayMenu(
    app: DesktopApp,
    onOpen: () -> Unit,
    onQuit: () -> Unit,
    onClose: () -> Unit,
    /** The window is in place by the cursor: the card's entrance plays from here. */
    shown: Boolean = true,
    /** The card's laid-out size in pixels, so the popup window can fit it exactly. */
    onSize: (androidx.compose.ui.unit.IntSize) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val status by app.connection.status.collectAsState()
    val mode by app.desktop.tunnelMode.state.collectAsState()
    val data by app.repository.data.collectAsState()
    val pings by app.pings.collectAsState()
    val selected = data.profiles.firstOrNull { it.id == data.selectedProfileId }
    val connected = status.state == ConnectionState.CONNECTED
    val busy = status.state == ConnectionState.CONNECTING || status.state == ConnectionState.DISCONNECTING
    val good = LocalPingColors.current.good
    // The card is laid out (and measured for the window) at once; it only appears once shown.
    val alpha = remember { androidx.compose.animation.core.Animatable(0f) }
    val scale = remember { androidx.compose.animation.core.Animatable(0.92f) }
    val lift = remember { androidx.compose.animation.core.Animatable(1f) }
    androidx.compose.runtime.LaunchedEffect(shown) {
        if (!shown) return@LaunchedEffect
        launch { alpha.animateTo(1f, tween(140)) }
        launch { scale.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium)) }
        lift.animateTo(0f, tween(260, easing = Motion.Arrive))
    }

    run {
        Column(
            Modifier
                .onSizeChanged(onSize)
                .graphicsLayer {
                    this.alpha = alpha.value
                    scaleX = scale.value
                    scaleY = scale.value
                    transformOrigin = TransformOrigin(1f, 1f)
                    translationY = lift.value * size.height / 20
                }
                .width(300.dp)
                .padding(6.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceContainer)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                .padding(10.dp),
        ) {
            // Status: a dot that turns green when connected, the time connected, the server.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                val dot by animateColorAsState(if (connected) good else colors.outline, tween(300))
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(8.dp))
                val since = rememberTicker(status.since)
                Text(
                    when (status.state) {
                        ConnectionState.CONNECTED -> tr("Подключено", "Connected") + " · " + formatDuration(since)
                        ConnectionState.CONNECTING -> tr("Подключение…", "Connecting…")
                        ConnectionState.DISCONNECTING -> tr("Отключение…", "Disconnecting…")
                        ConnectionState.DISCONNECTED -> tr("Не подключено", "Not connected")
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(tunnelModeLabel(mode), fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
            if (selected != null) {
                val (flag, name) = splitFlag(selected.name)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)) {
                    FlagBadge(flag, 20.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (pings.containsKey(selected.id)) PingLabel(pings[selected.id])
                }
            }

            // The connect button: power ↔ shield, like the big one in the window.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (connected) colors.surfaceContainerHighest else colors.primary)
                    .clickable(enabled = !busy) { app.connection.toggle() }
                    .pointerHoverIcon(PointerIcon.Hand),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                val tint = if (connected) colors.onSurface else colors.onPrimary
                OrbMorph(
                    active = busy,
                    icon = if (connected) LucideIcons.ShieldCheck else LucideIcons.Power,
                    size = 22.dp,
                    dots = 60,
                    dotScale = 2.2f,
                    color = if (connected) good else tint,
                )
                Spacer(Modifier.width(8.dp))
                Text(if (connected || busy) tr("Отключить", "Disconnect") else tr("Подключить", "Connect"), fontSize = 14.sp, color = tint)
            }

            // Mode, as Happ's transport menu: the proxy and the TUN are switched independently.
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerLow).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                listOf(
                    Triple(tr("Прокси", "Proxy"), mode.setsSystemProxy) { TunnelMode.of(mode.usesTun, !mode.setsSystemProxy) },
                    Triple("Xray TUN", mode.usesTun) { TunnelMode.of(!mode.usesTun, mode.setsSystemProxy) },
                ).forEach { (label, on, toggled) ->
                    val fill by animateColorAsState(if (on) colors.surfaceContainerHighest else Color.Transparent, tween(180))
                    Row(
                        Modifier.weight(1f).height(30.dp).clip(RoundedCornerShape(6.dp)).background(fill)
                            .clickable { app.setTunnelMode(toggled()) }.pointerHoverIcon(PointerIcon.Hand),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(label, fontSize = 12.sp, color = if (on) colors.onSurface else colors.onSurfaceVariant)
                    }
                }
            }

            // Servers: a short list to switch quickly; the window has the full one.
            if (data.profiles.isNotEmpty()) {
                Text(
                    tr("Серверы", "Servers"),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 4.dp),
                )
                val listState = rememberLazyListState()
                LaunchedEffect(Unit) {
                    val index = data.profiles.indexOfFirst { it.id == data.selectedProfileId }
                    if (index > 2) listState.scrollToItem(index - 2)
                }
                LazyColumn(Modifier.heightIn(max = 216.dp).smoothWheel(listState), state = listState) {
                    items(data.profiles, key = { it.id }) { profile ->
                        val (flag, name) = splitFlag(profile.name)
                        TrayRow(
                            leading = { FlagBadge(flag, 18.dp) },
                            text = name,
                            chosen = profile.id == data.selectedProfileId,
                            trailing = {
                                if (pings.containsKey(profile.id)) {
                                    Box(contentAlignment = Alignment.Center) {
                                        OrbMorph(active = pings[profile.id] == null, icon = null, size = 18.dp, dots = 48, dotScale = 2.4f, color = colors.onSurface)
                                        PingLabel(pings[profile.id])
                                    }
                                }
                            },
                        ) { app.select(profile) }
                    }
                }
            }

            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(colors.outlineVariant))
            TrayRow(icon = LucideIcons.Gauge, text = tr("Тест пинга", "Ping test")) { app.pingAll() }
            TrayRow(icon = LucideIcons.Monitor, text = tr("Открыть LimCore", "Open LimCore")) {
                onOpen()
                onClose()
            }
            TrayRow(icon = LucideIcons.X, text = tr("Выход", "Exit"), danger = true) { onQuit() }
        }
    }
}

@Composable
private fun TrayRow(
    text: String,
    icon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    chosen: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fill by animateColorAsState(
        when {
            chosen -> colors.surfaceContainerHighest
            hovered -> colors.surfaceContainerHigh
            else -> Color.Transparent
        },
        tween(140),
    )
    Row(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(fill)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            leading != null -> leading()
            icon != null -> Icon(icon, null, Modifier.size(16.dp), tint = if (danger) colors.error else colors.onSurfaceVariant)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            fontSize = 13.sp,
            color = if (danger) colors.error else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (chosen) MorphIcon(LucideIcons.Check, null, size = 14.dp, tint = colors.onSurfaceVariant)
        trailing?.invoke()
    }
}
