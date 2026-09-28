package com.limcore.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.ui.theme.LocalPingColors
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.vpn.Pinger
import com.limcore.vpn.vpn.Traffic
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.vpn.VpnStatus
import kotlinx.coroutines.delay

/** Settings → Ping → result shown as a colored mark only. */
private val LocalPingAsIcon = staticCompositionLocalOf { false }

/** A block of servers on the home screen: one subscription or the hand-added servers. */
data class ServerGroup(val id: String, val subscription: Subscription?, val profiles: List<Profile>)

class HomeActions(
    val onToggleVpn: () -> Unit,
    val onSelect: (Profile) -> Unit,
    val onToggleGroup: (String) -> Unit,
    val onSetAllCollapsed: (Boolean) -> Unit,
    val onRefresh: (String) -> Unit,
    val onPing: (String) -> Unit,
    val onDeleteGroup: (ServerGroup) -> Unit,
    val onAddSubscription: () -> Unit,
    val onPasteClipboard: () -> Unit,
    val onManualInput: () -> Unit,
    val onOpenSettings: () -> Unit,
)

@Composable
fun HomeScreen(
    status: VpnStatus,
    traffic: Traffic,
    groups: List<ServerGroup>,
    selected: Profile?,
    pings: Map<String, Long?>,
    pingAsIcon: Boolean,
    collapsed: Set<String>,
    refreshing: Set<String>,
    snackbar: SnackbarHostState,
    actions: HomeActions,
) {
    Scaffold(
        topBar = { TopBar(actions) },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
        ) {
            item { ConnectionSection(status, selected, pings[selected?.id], actions.onToggleVpn) }
            if (status.state == VpnState.CONNECTED) {
                item { SpeedCards(traffic) }
            }
            if (groups.isEmpty()) {
                item { EmptyState(actions) }
            } else {
                item {
                    GroupsHeader(allCollapsed = groups.all { it.id in collapsed }, onSetAllCollapsed = actions.onSetAllCollapsed)
                }
                items(groups, key = { it.id }) { group ->
                    CompositionLocalProvider(LocalPingAsIcon provides pingAsIcon) {
                        GroupCard(group, group.id in collapsed, group.id in refreshing, selected?.id, pings, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(actions: HomeActions) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .height(64.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(14.dp)
                    .border(3.dp, MaterialTheme.colorScheme.onPrimary, CircleShape),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            stringResource(R.string.app_name_short),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(LucideIcons.Plus, contentDescription = stringResource(R.string.add))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                MenuItem(LucideIcons.Layers, R.string.add_subscription) {
                    menuOpen = false
                    actions.onAddSubscription()
                }
                HorizontalDivider()
                MenuItem(LucideIcons.Clipboard, R.string.paste_clipboard) {
                    menuOpen = false
                    actions.onPasteClipboard()
                }
                MenuItem(LucideIcons.Pencil, R.string.manual_input) {
                    menuOpen = false
                    actions.onManualInput()
                }
            }
        }
        IconButton(onClick = actions.onOpenSettings) {
            Icon(LucideIcons.Settings, contentDescription = stringResource(R.string.settings))
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, text: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(text)) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = onClick,
    )
}

@Composable
private fun ConnectionSection(status: VpnStatus, selected: Profile?, ping: Long?, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val connected = status.state == VpnState.CONNECTED
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Box(
            modifier = Modifier
                .size(236.dp)
                .border(1.dp, if (connected) colors.primary.copy(alpha = 0.4f) else colors.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                onClick = onToggle,
                enabled = status.state != VpnState.CONNECTING,
                shape = CircleShape,
                color = if (connected) colors.primary else colors.surfaceContainerHigh,
                contentColor = if (connected) colors.onPrimary else colors.onSurface,
                border = if (connected) null else BorderStroke(1.dp, colors.outlineVariant),
                modifier = Modifier.size(184.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (status.state == VpnState.CONNECTING) {
                        CircularProgressIndicator(modifier = Modifier.size(64.dp))
                    } else {
                        Icon(LucideIcons.Power, contentDescription = stringResource(R.string.connect), Modifier.size(64.dp))
                    }
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(
                    when (status.state) {
                        VpnState.DISCONNECTED -> R.string.status_disconnected
                        VpnState.CONNECTING -> R.string.status_connecting
                        VpnState.CONNECTED -> R.string.status_connected
                    },
                ),
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (connected) {
                ConnectionTimer(status.connectedSince)
            } else if (status.state == VpnState.DISCONNECTED) {
                Text(stringResource(R.string.tap_to_connect), fontSize = 14.sp, color = colors.onSurfaceVariant)
            }
        }
        if (selected != null) {
            val (flag, name) = splitFlag(selected.name)
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .then(
                        if (connected) Modifier.background(colors.secondaryContainer)
                        else Modifier.border(1.dp, colors.outline, RoundedCornerShape(10.dp)),
                    )
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (flag != null) Text(flag, fontSize = 16.sp)
                Text(
                    name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (ping != null && ping != Pinger.FAILED) {
                    Text(
                        stringResource(R.string.ping_ms, ping),
                        fontFamily = MonoFamily,
                        fontSize = 13.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionTimer(since: Long) {
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (true) {
            now = android.os.SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    Text(formatDuration(now - since), fontFamily = MonoFamily, fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SpeedCards(traffic: Traffic) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SpeedCard(LucideIcons.ArrowDown, R.string.download, traffic.download, Modifier.weight(1f))
        SpeedCard(LucideIcons.ArrowUp, R.string.upload, traffic.upload, Modifier.weight(1f))
    }
}

@Composable
private fun SpeedCard(icon: ImageVector, label: Int, bytesPerSecond: Long, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceContainerLow)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
            Text(stringResource(label), fontSize = 13.sp, color = colors.onSurfaceVariant)
        }
        val (value, unit) = formatSpeed(bytesPerSecond).split(' ', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(value, fontFamily = MonoFamily, fontSize = 24.sp)
            Text(unit, fontFamily = MonoFamily, fontSize = 13.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

@Composable
private fun EmptyState(actions: HomeActions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.empty_title), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.empty_hint), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(LucideIcons.Clipboard, R.string.from_clipboard, actions.onPasteClipboard, Modifier.weight(1f))
            PillButton(LucideIcons.Layers, R.string.subscription, actions.onAddSubscription, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PillButton(icon: ImageVector, text: Int, onClick: () -> Unit, modifier: Modifier) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier.height(56.dp),
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(text), fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun GroupsHeader(allCollapsed: Boolean, onSetAllCollapsed: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.subscriptions),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onSetAllCollapsed(!allCollapsed) }) {
            Text(stringResource(if (allCollapsed) R.string.expand_all else R.string.collapse_all))
        }
    }
}

@Composable
private fun GroupCard(
    group: ServerGroup,
    collapsed: Boolean,
    refreshing: Boolean,
    selectedId: String?,
    pings: Map<String, Long?>,
    actions: HomeActions,
) {
    val colors = MaterialTheme.colorScheme
    val subscription = group.subscription
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(colors.surfaceContainerLow)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { actions.onToggleGroup(group.id) }) {
                Icon(
                    if (collapsed) LucideIcons.ChevronRight else LucideIcons.ChevronUp,
                    contentDescription = stringResource(if (collapsed) R.string.expand else R.string.collapse),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    subscription?.name ?: stringResource(R.string.my_servers),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subscription != null && subscription.updatedAt > 0) {
                    Text(
                        stringResource(R.string.updated_at, formatUpdated(subscription.updatedAt)) +
                            if (subscription.updateIntervalHours > 0) {
                                " · " + stringResource(R.string.auto_update_every, subscription.updateIntervalHours)
                            } else {
                                ""
                            },
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (subscription != null) {
                if (refreshing) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                } else {
                    IconButton(onClick = { actions.onRefresh(group.id) }) {
                        Icon(LucideIcons.Refresh, stringResource(R.string.refresh_subscription), Modifier.size(22.dp))
                    }
                }
            }
            IconButton(onClick = { actions.onPing(group.id) }) {
                Icon(LucideIcons.Gauge, stringResource(R.string.test_ping), Modifier.size(22.dp))
            }
            GroupMenu(group, actions)
        }

        if (subscription != null) SubscriptionInfo(subscription)

        if (!collapsed && group.profiles.isNotEmpty()) {
            Column(
                modifier = Modifier.clip(RoundedCornerShape(20.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                group.profiles.forEach { profile ->
                    ServerRow(profile, profile.id == selectedId, pings[profile.id], pings.containsKey(profile.id)) {
                        actions.onSelect(profile)
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupMenu(group: ServerGroup, actions: HomeActions) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(LucideIcons.MoreVertical, stringResource(R.string.more), Modifier.size(22.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MenuItem(LucideIcons.Trash, R.string.delete) {
                open = false
                actions.onDeleteGroup(group)
            }
        }
    }
}

@Composable
private fun SubscriptionInfo(subscription: Subscription) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val hasUsage = subscription.upload + subscription.download > 0 || subscription.total > 0
    if (!hasUsage && subscription.expire == 0L && subscription.supportUrl.isEmpty() && subscription.announce.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceContainer)
            .padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InfoCell(
                R.string.traffic,
                formatBytes(subscription.upload + subscription.download) + " / " +
                    if (subscription.total > 0) formatBytes(subscription.total) else "∞",
                Modifier.weight(1f),
            )
            InfoCell(
                R.string.expires,
                if (subscription.expire > 0) formatDate(subscription.expire) else "∞",
                Modifier.weight(1f),
            )
        }
        if (subscription.announce.isNotEmpty() || subscription.supportUrl.isNotEmpty() || subscription.webPageUrl.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    subscription.announce,
                    fontFamily = MonoFamily,
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (subscription.webPageUrl.isNotEmpty()) {
                    LinkButton(LucideIcons.Info, R.string.description) { uriHandler.openUri(subscription.webPageUrl) }
                }
                if (subscription.supportUrl.isNotEmpty()) {
                    LinkButton(LucideIcons.Send, R.string.support) { uriHandler.openUri(subscription.supportUrl) }
                }
            }
        } else {
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun InfoCell(label: Int, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(label), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontFamily = MonoFamily, fontSize = 15.sp)
    }
}

@Composable
private fun LinkButton(icon: ImageVector, text: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(text))
    }
}

@Composable
private fun ServerRow(profile: Profile, selected: Boolean, ping: Long?, pingRequested: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (flag, name) = splitFlag(profile.name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .background(if (selected) colors.secondaryContainer else colors.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 26.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (profile.isBalancer) colors.primaryContainer else colors.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            when {
                profile.isBalancer && flag == null ->
                    Icon(LucideIcons.Zap, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(16.dp))
                flag != null -> Text(flag, fontSize = 18.sp)
                else -> Text(name.take(1).uppercase(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                name,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(profile.summary, fontFamily = MonoFamily, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1)
        }
        if (pingRequested) PingLabel(ping)
        Icon(LucideIcons.ChevronRight, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun PingLabel(ping: Long?) {
    val colors = MaterialTheme.colorScheme
    if (ping == null) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        return
    }
    val pingColors = LocalPingColors.current
    val dot = when {
        ping == Pinger.FAILED -> pingColors.bad
        ping < 300 -> pingColors.good
        ping < 800 -> pingColors.medium
        else -> pingColors.bad
    }
    if (LocalPingAsIcon.current) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Text(
            if (ping == Pinger.FAILED) "—" else stringResource(R.string.ping_ms, ping),
            fontFamily = MonoFamily,
            fontSize = 13.sp,
            color = colors.onSurfaceVariant,
        )
    }
}

