package com.limcore.desktop.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.ConnectionManager
import com.limcore.desktop.core.ConnectionState
import com.limcore.desktop.core.Pinger
import com.limcore.desktop.data.TunnelMode
import com.limcore.desktop.system.WindowsSystem
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.sortedFor
import kotlinx.coroutines.delay

@Composable
fun ServersScreen(app: DesktopApp, onAdd: () -> Unit) {
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) { ServerList(app, onAdd) }
        Box(Modifier.weight(0.9f).fillMaxHeight()) { ConnectionPanel(app) }
    }
}

// ---- Server list ----

@Composable
private fun ServerList(app: DesktopApp, onAdd: () -> Unit) {
    val data by app.repository.data.collectAsState()
    val pings by app.pings.collectAsState()
    val refreshing by app.refreshing.collectAsState()
    val defaultSort by app.settings.subscriptionSort.state.collectAsState()
    var query by remember { mutableStateOf("") }
    var collapsed by remember { mutableStateOf(emptySet<String>()) }
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Page(tr("Серверы", "Servers"), scroll = false) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            InlineField(query, Modifier.weight(1f), placeholder = tr("Введите текст для поиска", "Search")) { query = it }
            Spacer(Modifier.width(6.dp))
            IconAction(LucideIcons.Gauge, tr("Тест пинга всех серверов", "Test all servers")) { app.pingAll() }
            Box {
                IconAction(LucideIcons.MoreVertical, tr("Ещё", "More")) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(tr("Вставить из буфера", "Paste from clipboard")) },
                        leadingIcon = { Icon(LucideIcons.Clipboard, null, Modifier.size(16.dp)) },
                        onClick = {
                            menu = false
                            clipboard.getText()?.text?.let(app::import)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(tr("Обновить все подписки", "Update all subscriptions")) },
                        leadingIcon = { Icon(LucideIcons.Refresh, null, Modifier.size(16.dp)) },
                        onClick = {
                            menu = false
                            app.refreshAll()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(if (collapsed.isEmpty()) tr("Свернуть все", "Collapse all") else tr("Развернуть все", "Expand all")) },
                        leadingIcon = { Icon(LucideIcons.ChevronsDownUp, null, Modifier.size(16.dp)) },
                        onClick = {
                            menu = false
                            collapsed = if (collapsed.isEmpty()) data.subscriptions.map { it.id }.toSet() + DesktopApp.MANUAL_GROUP else emptySet()
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (data.profiles.isEmpty() && data.subscriptions.isEmpty()) {
            EmptyServers(app, onAdd)
            return@Page
        }

        val filter = query.trim().lowercase()
        val subscriptions = data.subscriptions.sortedByDescending { it.pinned }
        val manual = data.profiles.filter { it.subscriptionId == null }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            fun group(id: String, subscription: Subscription?, profiles: List<Profile>) {
                val visible = profiles.filter { filter.isEmpty() || filter in it.name.lowercase() }
                if (filter.isNotEmpty() && visible.isEmpty()) return
                item(key = "group-$id") {
                    GroupHeader(
                        app = app,
                        id = id,
                        subscription = subscription,
                        count = profiles.size,
                        collapsed = id in collapsed && filter.isEmpty(),
                        refreshing = id in refreshing,
                        onToggle = { collapsed = if (id in collapsed) collapsed - id else collapsed + id },
                    )
                }
                if (id !in collapsed || filter.isNotEmpty()) {
                    val sort = subscription?.sort ?: defaultSort
                    items(visible.sortedFor(sort, pings), key = { it.id }) { profile ->
                        ServerRow(
                            app = app,
                            profile = profile,
                            selected = profile.id == data.selectedProfileId,
                            ping = pings[profile.id],
                            measured = pings.containsKey(profile.id),
                            deletable = subscription == null,
                        )
                    }
                }
                item(key = "gap-$id") { Spacer(Modifier.height(10.dp)) }
            }
            subscriptions.forEach { s -> group(s.id, s, data.profiles.filter { it.subscriptionId == s.id }) }
            if (manual.isNotEmpty()) group(DesktopApp.MANUAL_GROUP, null, manual)
        }
    }
}

@Composable
private fun EmptyServers(app: DesktopApp, onAdd: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("HWID: ${app.realDevice.hwid}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconAction(LucideIcons.Copy, tr("Копировать", "Copy")) { clipboard.setText(AnnotatedString(app.realDevice.hwid)) }
        }
        Text(
            tr(
                "Чтобы начать, добавьте подписку или сервер: ссылку подписки, VLESS, VMess, Trojan, Shadowsocks или JSON-конфиг Xray.",
                "To start, add a subscription or a server: a subscription URL, VLESS, VMess, Trojan, Shadowsocks or an Xray JSON config.",
            ),
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 24.dp)) {
            SecondaryButton(tr("Из буфера", "From clipboard"), Modifier.width(180.dp), LucideIcons.Clipboard) {
                clipboard.getText()?.text?.takeIf { it.isNotBlank() }?.let(app::import)
                    ?: app.showMessage("Буфер обмена пуст")
            }
            SecondaryButton(tr("Добавить", "Add"), Modifier.width(180.dp), LucideIcons.Plus, onAdd)
        }
    }
}

@Composable
private fun GroupHeader(
    app: DesktopApp,
    id: String,
    subscription: Subscription?,
    count: Int,
    collapsed: Boolean,
    refreshing: Boolean,
    onToggle: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var confirmDelete by remember { mutableStateOf(false) }
    val items = {
        buildList {
            add(ContextMenuItem(if (collapsed) "Развернуть" else "Свернуть", onToggle))
            add(ContextMenuItem("Тест пинга") { app.pingGroup(id) })
            if (subscription != null) {
                add(ContextMenuItem("Обновить") { app.refresh(subscription.id) })
                add(ContextMenuItem(if (subscription.pinned) "Открепить" else "Закрепить") {
                    app.updateSubscription(subscription.id) { it.copy(pinned = !it.pinned) }
                })
                if (!subscription.urlHidden) add(ContextMenuItem("Копировать ссылку") { clipboard.setText(AnnotatedString(subscription.url)) })
                add(ContextMenuItem("Удалить") { confirmDelete = true })
            }
        }
    }
    ContextMenuArea(items = items) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onToggle)
                .padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (collapsed) LucideIcons.ChevronRight else LucideIcons.ChevronDown,
                null,
                Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (subscription?.pinned == true) {
                        Icon(LucideIcons.Pin, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        subscription?.title ?: tr("Мои серверы", "My servers"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("  $count", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                subscription?.let { SubscriptionInfoLine(it) }
            }
            if (subscription != null) {
                if (refreshing) {
                    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                } else {
                    IconAction(LucideIcons.Refresh, tr("Обновить", "Update")) { app.refresh(subscription.id) }
                }
            }
            IconAction(LucideIcons.Gauge, tr("Тест пинга", "Ping test")) { app.pingGroup(id) }
        }
    }
    if (confirmDelete && subscription != null) {
        ConfirmDialog(
            title = tr("Удалить подписку?", "Delete subscription?"),
            text = subscription.title,
            confirm = tr("Удалить", "Delete"),
            onDismiss = { confirmDelete = false },
        ) {
            confirmDelete = false
            app.deleteSubscription(subscription.id)
        }
    }
}

@Composable
private fun SubscriptionInfoLine(s: Subscription) {
    val parts = buildList {
        if (s.upload + s.download > 0 || s.total > 0) {
            add(formatBytes(s.upload + s.download) + if (s.total > 0) " / " + formatBytes(s.total) else " / ∞")
        }
        if (s.expire > 0) add(tr("до ", "until ") + formatDate(s.expire))
        if (s.updatedAt > 0) add(tr("обновлено ", "updated ") + formatUpdatedFull(s.updatedAt))
    }
    if (parts.isNotEmpty()) {
        Text(parts.joinToString("  ·  "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun ServerRow(app: DesktopApp, profile: Profile, selected: Boolean, ping: Long?, measured: Boolean, deletable: Boolean) {
    val clipboard = LocalClipboardManager.current
    val (flag, name) = splitFlag(profile.name)
    val code = flagCode(flag)
    val items = {
        buildList {
            add(ContextMenuItem("Подключиться") {
                app.select(profile)
                if (!app.connection.isUp) app.connection.connect()
            })
            add(ContextMenuItem("Тест пинга") { app.pingProfiles(listOf(profile)) })
            if (profile.outbound != null) {
                add(ContextMenuItem("Копировать ссылку") {
                    clipboard.setText(AnnotatedString(com.limcore.vpn.parser.ShareLinkEncoder.encode(profile.name, profile.outbound!!)))
                })
            }
            if (deletable) add(ContextMenuItem("Удалить") { app.deleteProfile(profile.id) })
        }
    }
    ContextMenuArea(items = items) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer)
                .then(if (selected) Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(8.dp)) else Modifier)
                .clickable { app.select(profile) }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(width = 30.dp, height = 22.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Text(code ?: flag ?: "•", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val summary = listOf(profile.summary, profile.description).filter { it.isNotBlank() }.joinToString("  ·  ")
                if (summary.isNotEmpty()) {
                    Text(summary, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            PingLabel(ping, measured)
        }
    }
}

@Composable
fun PingLabel(ping: Long?, measured: Boolean) {
    val colors = LocalPingColors.current
    when {
        !measured -> Unit
        ping == null -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        ping == Pinger.FAILED -> Text("—", fontSize = 13.sp, color = colors.bad, fontFamily = MonoFamily)
        else -> Text(
            "$ping ms",
            fontSize = 12.sp,
            fontFamily = MonoFamily,
            color = when {
                ping < 300 -> colors.good
                ping < 800 -> colors.medium
                else -> colors.bad
            },
        )
    }
}

// ---- Connection panel ----

@Composable
private fun ConnectionPanel(app: DesktopApp) {
    val status by app.connection.status.collectAsState()
    val traffic by app.connection.traffic.collectAsState()
    val mode by app.desktop.tunnelMode.state.collectAsState()
    val data by app.repository.data.collectAsState()
    val pings by app.pings.collectAsState()
    val selected = data.profiles.firstOrNull { it.id == data.selectedProfileId }
    val colors = MaterialTheme.colorScheme

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(colors.surfaceContainerLow, colors.surfaceContainerLowest))),
    ) {
        Dropdown(
            options = TunnelMode.entries,
            selected = mode,
            label = { tunnelModeLabel(it) },
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 22.dp, end = 24.dp).width(230.dp),
            onSelect = app::setTunnelMode,
        )

        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PowerButton(status.state) { app.connection.toggle() }
            Spacer(Modifier.height(28.dp))
            val connectedFor = rememberTicker(status.since)
            Text(
                when (status.state) {
                    ConnectionState.DISCONNECTED -> tr("Не подключено", "Not connected")
                    ConnectionState.CONNECTING -> tr("Подключение…", "Connecting…")
                    ConnectionState.CONNECTED -> tr("Подключено", "Connected") + "  " + formatDuration(connectedFor)
                    ConnectionState.DISCONNECTING -> tr("Отключение…", "Disconnecting…")
                },
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                selected?.name ?: tr("Сервер не выбран", "No server selected"),
                fontSize = 13.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (status.state == ConnectionState.CONNECTED) {
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    SpeedLabel(LucideIcons.ArrowDown, formatSpeed(traffic.proxySpeed.download + traffic.directSpeed.download))
                    SpeedLabel(LucideIcons.ArrowUp, formatSpeed(traffic.proxySpeed.upload + traffic.directSpeed.upload))
                }
            }
            status.error?.let { error ->
                Spacer(Modifier.height(16.dp))
                if (error == ConnectionManager.ERROR_NEEDS_ADMIN) {
                    Text(
                        tr("Для режима TUN нужны права администратора.", "TUN mode needs administrator rights."),
                        fontSize = 13.sp,
                        color = colors.error,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton(tr("Перезапустить от администратора", "Restart as administrator"), icon = LucideIcons.Shield) {
                        if (WindowsSystem.relaunchAsAdmin(listOf("--connect"))) app.requestExit()
                    }
                } else {
                    Text(error, fontSize = 13.sp, color = colors.error, textAlign = TextAlign.Center, maxLines = 4)
                }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (selected != null) {
                Box(Modifier.height(22.dp)) { PingLabel(pings[selected.id], pings.containsKey(selected.id)) }
                Spacer(Modifier.height(8.dp))
            }
            PrimaryButton(tr("Тест пинга", "Ping test"), Modifier.width(200.dp), enabled = selected != null) {
                selected?.let { app.pingProfiles(listOf(it)) }
            }
        }
    }
}

@Composable
fun tunnelModeLabel(mode: TunnelMode) = when (mode) {
    TunnelMode.SYSTEM_PROXY -> tr("Системный прокси", "System proxy")
    TunnelMode.TUN -> "TUN (Xray)"
    TunnelMode.PROXY_ONLY -> tr("Только локальный прокси", "Local proxy only")
}

@Composable
private fun SpeedLabel(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        Text(text, fontSize = 13.sp, fontFamily = MonoFamily, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Milliseconds since [since], updated every second (0 when [since] is 0). */
@Composable
fun rememberTicker(since: Long): Long {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (since > 0) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    return if (since > 0) now - since else 0
}

@Composable
private fun PowerButton(state: ConnectionState, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val connected = state == ConnectionState.CONNECTED
    val busy = state == ConnectionState.CONNECTING || state == ConnectionState.DISCONNECTING
    val pulse = rememberInfiniteTransition()
    val glow by pulse.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
    )
    Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
        // Outer ring: breathes while connecting, solid when connected.
        Box(
            Modifier
                .size(220.dp)
                .scale(if (busy) glow else 1f)
                .clip(CircleShape)
                .border(
                    1.dp,
                    if (connected) colors.primary.copy(alpha = 0.55f) else colors.outlineVariant,
                    CircleShape,
                ),
        )
        Box(
            Modifier
                .size(176.dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(colors.surfaceContainerHighest, colors.surfaceContainer)))
                .border(6.dp, colors.surfaceContainerLowest.copy(alpha = 0.6f), CircleShape),
        )
        Box(
            Modifier
                .size(136.dp)
                .clip(CircleShape)
                .background(if (connected) colors.primary else colors.surfaceContainerHigh)
                .border(1.dp, if (connected) Color.Transparent else colors.outline.copy(alpha = 0.4f), CircleShape)
                .clickable(enabled = !busy, onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(48.dp), color = colors.onSurfaceVariant, strokeWidth = 3.dp)
            } else {
                Icon(
                    LucideIcons.Power,
                    null,
                    Modifier.size(52.dp),
                    tint = if (connected) colors.onPrimary else colors.onSurfaceVariant,
                )
            }
        }
    }
}
