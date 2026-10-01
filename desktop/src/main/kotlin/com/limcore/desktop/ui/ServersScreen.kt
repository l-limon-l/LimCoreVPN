package com.limcore.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import com.limcore.vpn.xray.XrayConfigBuilder
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.ConnectionManager
import com.limcore.desktop.core.ConnectionState
import com.limcore.desktop.core.Pinger
import com.limcore.desktop.data.TunnelMode
import com.limcore.desktop.ui.morph.MorphIcon
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.sortedFor
import com.limcore.desktop.ui.settings.TUN_PROVIDERS
import kotlinx.coroutines.delay

@Composable
fun ServersScreen(app: DesktopApp, onAdd: () -> Unit) {
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) { ServerList(app, onAdd) }
        Box(Modifier.weight(0.9f).fillMaxHeight()) { ConnectionPanel(app) }
    }
}

// ---- Server list (Happ's layout: one card per subscription, rows with flags) ----

@Composable
private fun ServerList(app: DesktopApp, onAdd: () -> Unit) {
    val data by app.repository.data.collectAsState()
    val pings by app.pings.collectAsState()
    val refreshing by app.refreshing.collectAsState()
    val defaultSort by app.settings.subscriptionSort.state.collectAsState()
    var query by remember { mutableStateOf("") }
    var collapsed by remember { mutableStateOf(emptySet<String>()) }
    val canCollapse by app.settings.subscriptionsCollapse.state.collectAsState()
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val anyPinging = pings.values.any { it == null }

    Page(tr("Серверы", "Servers"), scroll = false) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchField(query, Modifier.weight(1f)) { query = it }
            Spacer(Modifier.width(6.dp))
            SmallAction(tr("Тест пинга всех серверов", "Test all servers"), enabled = !anyPinging, onClick = { app.pingAll() }) {
                OrbMorph(active = anyPinging, icon = LucideIcons.Gauge, size = 22.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                SmallAction(tr("Ещё", "More"), onClick = { menu = true }) {
                    Icon(LucideIcons.MoreHorizontal, null, Modifier.size(Ui.IconSize), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AppMenu(menu, onDismiss = { menu = false }) {
                    MenuEntry(tr("Вставить из буфера", "Paste from clipboard"), LucideIcons.Clipboard) {
                        menu = false
                        clipboard.getText()?.text?.let(app::import)
                    }
                    MenuEntry(tr("Обновить все подписки", "Update all subscriptions"), LucideIcons.Refresh) {
                        menu = false
                        app.refreshAll()
                    }
                    MenuEntry(
                        if (collapsed.isEmpty()) tr("Свернуть все", "Collapse all") else tr("Развернуть все", "Expand all"),
                        LucideIcons.ChevronsDownUp,
                    ) {
                        menu = false
                        collapsed = if (collapsed.isEmpty()) data.subscriptions.map { it.id }.toSet() + DesktopApp.MANUAL_GROUP else emptySet()
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (data.profiles.isEmpty() && data.subscriptions.isEmpty()) {
            EmptyServers(app, onAdd)
            return@Page
        }

        val filter = query.trim().lowercase()
        val subscriptions = data.subscriptions.sortedByDescending { it.pinned }
        val manual = data.profiles.filter { it.subscriptionId == null }
        val listState = rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp).smoothWheel(listState), state = listState) {
                fun group(id: String, subscription: Subscription?, profiles: List<Profile>) {
                    val visible = profiles.filter { filter.isEmpty() || filter in it.name.lowercase() }
                    if (filter.isNotEmpty() && visible.isEmpty()) return
                    // "Сворачивание подписок" off: every group stays open.
                    val open = !canCollapse || id !in collapsed || filter.isNotEmpty()
                    val rows = if (open) visible.sortedFor(subscription?.sort ?: defaultSort, pings) else emptyList()
                    item(key = "group-$id") {
                        GroupHeader(
                            modifier = Modifier.animateItem(fadeInSpec = tween(220), placementSpec = spring(dampingRatio = 0.85f, stiffness = 380f)),
                            app = app,
                            id = id,
                            subscription = subscription,
                            count = profiles.size,
                            collapsed = !open,
                            refreshing = id in refreshing,
                            pinging = profiles.any { it.id in pings && pings[it.id] == null },
                            hasRows = rows.isNotEmpty(),
                            onToggle = { if (canCollapse) collapsed = if (id in collapsed) collapsed - id else collapsed + id },
                        )
                    }
                    itemsIndexed(rows, key = { _, p -> p.id }) { index, profile ->
                        ServerRow(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(240, delayMillis = (index * 18).coerceAtMost(220), easing = Motion.Arrive),
                                placementSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                                fadeOutSpec = tween(120),
                            ),
                            app = app,
                            profile = profile,
                            selected = profile.id == data.selectedProfileId,
                            ping = pings[profile.id],
                            measured = pings.containsKey(profile.id),
                            deletable = subscription == null,
                            last = index == rows.lastIndex,
                        )
                    }
                    item(key = "gap-$id") { Spacer(Modifier.height(12.dp)) }
                }
                subscriptions.forEach { s -> group(s.id, s, data.profiles.filter { it.subscriptionId == s.id }) }
                if (manual.isNotEmpty()) group(DesktopApp.MANUAL_GROUP, null, manual)
            }
            VerticalScrollbar(
                rememberScrollbarAdapter(listState),
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(bottom = 12.dp),
                style = LocalScrollbarStyle.current.copy(
                    unhoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
                    hoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                    thickness = 4.dp,
                ),
            )
        }
    }
}

@Composable
private fun MenuEntry(text: String, icon: ImageVector, danger: Boolean = false, onClick: () -> Unit) =
    MenuItem(text, icon, danger = danger, onClick = onClick)

/** Happ's search box: the magnifier on the right turns into a cross once something is typed. */
@Composable
private fun SearchField(query: String, modifier: Modifier, onChange: (String) -> Unit) {
    Box(modifier, contentAlignment = Alignment.CenterEnd) {
        InlineField(query, Modifier.fillMaxWidth(), placeholder = tr("Введите текст для поиска", "Search")) { onChange(it) }
        Box(
            Modifier.padding(end = 4.dp).size(24.dp).clip(RoundedCornerShape(4.dp)).clickable(enabled = query.isNotEmpty()) { onChange("") },
            contentAlignment = Alignment.Center,
        ) {
            MorphIcon(if (query.isEmpty()) LucideIcons.Search else LucideIcons.X, null, size = 16.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EmptyServers(app: DesktopApp, onAdd: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("HWID: ${app.realDevice.hwid}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CopyAction(app.realDevice.hwid) { clipboard.setText(AnnotatedString(it)) }
        }
        Text(
            tr(
                "Чтобы использовать программу, необходимо добавить прокси-сервер и/или подписку на список серверов.",
                "To use the app, add a proxy server and/or a subscription to a server list.",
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

/** Copy button whose icon turns into a tick for a moment after copying. */
@Composable
fun CopyAction(text: String, copy: (String) -> Unit) {
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(done) {
        if (done) {
            delay(1500)
            done = false
        }
    }
    SmallAction(tr("Копировать", "Copy"), onClick = {
        copy(text)
        done = true
    }) {
        MorphIcon(if (done) LucideIcons.Check else LucideIcons.Copy, null, size = 16.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SmallAction(description: String, enabled: Boolean = true, onClick: () -> Unit, content: @Composable () -> Unit) =
    IconButtonBox(description, enabled, onClick, content)

private val GroupTop = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)
private val GroupBottom = RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp)

@Composable
private fun GroupHeader(
    modifier: Modifier,
    app: DesktopApp,
    id: String,
    subscription: Subscription?,
    count: Int,
    collapsed: Boolean,
    refreshing: Boolean,
    pinging: Boolean,
    hasRows: Boolean,
    onToggle: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val colors = MaterialTheme.colorScheme
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val globalInterval by app.settings.subscriptionIntervalHours.state.collectAsState()
    var justUpdated by remember { mutableStateOf(false) }
    var wasRefreshing by remember { mutableStateOf(false) }
    LaunchedEffect(refreshing) {
        if (wasRefreshing && !refreshing) {
            justUpdated = true
            delay(1500)
            justUpdated = false
        }
        wasRefreshing = refreshing
    }

    Column(
        modifier
            .fillMaxWidth()
            .clip(if (hasRows) GroupTop else CardShape)
            .background(colors.surfaceContainer),
    ) {
        Row(
            Modifier.heightIn(min = 52.dp).padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Only the arrow collapses the group, as in Happ; the header itself doesn't react.
            IconButtonBox(tr("Свернуть", "Collapse"), onClick = onToggle) {
                MorphIcon(if (collapsed) LucideIcons.ChevronRight else LucideIcons.ChevronDown, null, size = 16.dp, tint = colors.onSurfaceVariant)
            }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (subscription?.pinned == true) {
                        Icon(LucideIcons.Pin, null, Modifier.size(12.dp), tint = colors.onSurfaceVariant)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        subscription?.title ?: tr("Мои серверы", "My servers"),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subscription == null) Text("  $count", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
                if (subscription != null && subscription.updatedAt > 0) {
                    val hours = subscription.autoUpdateHours.takeIf { it > 0 } ?: globalInterval.takeIf { it > 0 }
                        ?: subscription.updateIntervalHours.takeIf { it > 0 }
                    val auto = if (subscription.autoUpdate && hours != null) " | " + tr("Автообновление - ${hours}ч.", "Auto update - ${hours}h") else ""
                    Text(formatUpdatedFull(subscription.updatedAt) + auto, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1)
                }
            }
            if (subscription != null) {
                SmallAction(tr("Обновить", "Update"), enabled = !refreshing, onClick = { app.refresh(subscription.id) }) {
                    RefreshMorph(refreshing, justUpdated, colors.onSurfaceVariant)
                }
            }
            SmallAction(tr("Тест пинга", "Ping test"), enabled = !pinging, onClick = { app.pingGroup(id) }) {
                OrbMorph(active = pinging, icon = LucideIcons.Gauge, size = 20.dp, color = colors.onSurfaceVariant)
            }
            Box {
                SmallAction(tr("Ещё", "More"), onClick = { menu = true }) {
                    Icon(LucideIcons.MoreHorizontal, null, Modifier.size(Ui.IconSize), tint = colors.onSurfaceVariant)
                }
                AppMenu(menu, onDismiss = { menu = false }) {
                    if (subscription != null) {
                        MenuEntry(tr("Обновить", "Update"), LucideIcons.Refresh) {
                            menu = false
                            app.refresh(subscription.id)
                        }
                        MenuEntry(
                            if (subscription.pinned) tr("Открепить", "Unpin") else tr("Закрепить", "Pin"),
                            if (subscription.pinned) LucideIcons.PinOff else LucideIcons.Pin,
                        ) {
                            menu = false
                            app.updateSubscription(subscription.id) { it.copy(pinned = !it.pinned) }
                        }
                        if (!subscription.urlHidden) {
                            MenuEntry(tr("Копировать ссылку", "Copy URL"), LucideIcons.Copy) {
                                menu = false
                                clipboard.setText(AnnotatedString(subscription.url))
                            }
                        }
                        MenuDivider()
                        MenuEntry(tr("Удалить", "Delete"), LucideIcons.Trash, danger = true) {
                            menu = false
                            confirmDelete = true
                        }
                    } else {
                        MenuEntry(tr("Тест пинга", "Ping test"), LucideIcons.Gauge) {
                            menu = false
                            app.pingGroup(id)
                        }
                    }
                }
            }
        }
        if (subscription != null) SubscriptionTraffic(subscription) { runCatching { uri.openUri(it) } }
        // The provider's note: its own darker band under the traffic one, as in Happ.
        subscription?.announce?.takeIf { it.isNotBlank() }?.let {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.8f), thickness = 1.dp)
            Text(
                it,
                fontSize = 11.sp,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(vertical = 4.dp),
            )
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

/**
 * Happ's band under a subscription's title: used / total in an outlined bar, the expiry
 * date and the support link, on a darker strip across the whole card.
 */
@Composable
private fun SubscriptionTraffic(s: Subscription, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val used = s.upload + s.download
    if (used <= 0 && s.total <= 0 && s.expire <= 0 && s.supportUrl.isBlank()) return
    Row(
        Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fraction = if (s.total > 0) (used.toFloat() / s.total).coerceIn(0f, 1f) else 0f
        Box(
            Modifier
                .weight(1.15f)
                .height(18.dp)
                .clip(RoundedCornerShape(9.dp))
                .border(1.dp, colors.onSurface.copy(alpha = 0.55f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(fraction).background(colors.onSurface.copy(alpha = 0.2f)))
            // Trimmed line height keeps the digits in the middle of the thin bar.
            Text(
                formatGb(used) + " / " + (if (s.total > 0) formatGb(s.total) else "∞"),
                color = colors.onSurface,
                style = TextStyle(
                    fontSize = 11.sp,
                    lineHeight = 11.sp,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                ),
            )
        }
        Text(
            if (s.expire > 0) tr("Истекает: ", "Expires: ") + formatDate(s.expire) else "",
            fontSize = 11.sp,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (s.supportUrl.isNotBlank()) {
                IconButtonBox(tr("Поддержка", "Support"), onClick = { open(s.supportUrl) }) {
                    Icon(LucideIcons.Send, tr("Поддержка", "Support"), Modifier.size(14.dp), tint = colors.onSurface)
                }
            }
        }
    }
}

/** Traffic in whole gigabytes, as Happ shows it ("4538GB"). */
private fun formatGb(bytes: Long): String = "${bytes / (1024L * 1024 * 1024)}GB"

/**
 * Refresh arrows that morph into an open ring spinning while the subscription downloads,
 * into a tick when it's done, and back (as on Android).
 */
@Composable
private fun RefreshMorph(refreshing: Boolean, updated: Boolean, color: Color) {
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(refreshing) {
        if (refreshing) {
            while (true) rotation.animateTo(rotation.value + 360f, tween(900, easing = LinearEasing))
        } else {
            val rest = kotlin.math.ceil(rotation.value / 360f) * 360f
            rotation.animateTo(rest, tween(350, easing = FastOutSlowInEasing))
            rotation.snapTo(0f)
        }
    }
    MorphIcon(
        when {
            refreshing -> LucideIcons.LoaderCircle
            updated -> LucideIcons.Check
            else -> LucideIcons.Refresh
        },
        null,
        size = 17.dp,
        tint = color,
        modifier = Modifier.graphicsLayer { rotationZ = rotation.value },
    )
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun ServerRow(
    modifier: Modifier,
    app: DesktopApp,
    profile: Profile,
    selected: Boolean,
    ping: Long?,
    measured: Boolean,
    deletable: Boolean,
    last: Boolean,
) {
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    val (flag, name) = splitFlag(profile.name)
    // Right click: the context menu opens where the pointer is (as in Happ).
    var menuAt by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fill by animateColorAsState(
        when {
            selected -> colors.surfaceContainerHighest
            hovered -> colors.surfaceContainerHigh
            else -> colors.surfaceContainer
        },
        tween(if (selected) 260 else 140),
    )
    // The selection bar grows from the middle of the row it lands on.
    val bar by animateFloatAsState(if (selected) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 500f))
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .then(if (last) Modifier.clip(GroupBottom) else Modifier)
                .background(fill)
                .hoverable(interaction)
                .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Press) { event ->
                    if (event.buttons.isSecondaryPressed) menuAt = event.changes.first().position
                }
                .clickable(interactionSource = interaction, indication = null) { app.select(profile) },
        ) {
            if (bar > 0.01f) {
                // Happ marks the chosen server with a bar along its left edge.
                Box(
                    Modifier.align(Alignment.CenterStart).width(3.dp).height(44.dp)
                        .graphicsLayer { scaleY = bar; alpha = bar.coerceIn(0f, 1f) }
                        .background(colors.primary),
                )
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                FlagBadge(flag, 22.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val summary = profile.summary.ifBlank { profile.description }
                    if (summary.isNotEmpty()) {
                        Text(summary, fontSize = 10.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Box(contentAlignment = Alignment.Center) {
                    // The orb grows from a point while measuring, shrinks back, then the result pops in.
                    OrbMorph(active = measured && ping == null, icon = null, size = 22.dp, dots = 60, dotScale = 2.4f, color = colors.onSurface)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = measured && ping != null,
                        enter = fadeIn(tween(220, delayMillis = 380)) + scaleIn(tween(260, delayMillis = 380), initialScale = 0.7f),
                        exit = fadeOut(tween(120)),
                    ) { PingLabel(ping) }
                }
                Spacer(Modifier.width(4.dp))
                // Happ's arrow opens the server's config for editing.
                IconButtonBox(tr("Редактировать", "Edit"), onClick = { app.editingProfile.value = profile.id }) {
                    Icon(LucideIcons.ChevronRight, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                }
            }
            menuAt?.let { at ->
                Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(at.x.toInt(), at.y.toInt()) }.size(1.dp)) {
                    AppMenu(true, onDismiss = { menuAt = null }) {
                        // The server itself on top: picking it connects.
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 4.dp)
                                .height(36.dp)
                                .clip(Ui.ControlShape)
                                .border(1.dp, colors.outlineVariant, Ui.ControlShape)
                                .clickable {
                                    menuAt = null
                                    app.select(profile)
                                    if (!app.connection.isUp) app.connection.connect()
                                }
                                .pointerHoverIcon(PointerIcon.Hand)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FlagBadge(flag, 18.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        MenuEntry(tr("Тест пинга", "Ping test"), LucideIcons.Gauge) {
                            menuAt = null
                            app.pingProfiles(listOf(profile))
                        }
                        val outbound = profile.outbound
                        if (outbound != null) {
                            MenuEntry(tr("Копировать ссылку", "Copy link"), LucideIcons.Link) {
                                menuAt = null
                                clipboard.setText(AnnotatedString(com.limcore.vpn.parser.ShareLinkEncoder.encode(profile.name, outbound)))
                            }
                        } else {
                            MenuEntry(tr("Копировать JSON", "Copy JSON"), LucideIcons.Braces) {
                                menuAt = null
                                clipboard.setText(AnnotatedString(runCatching { XrayConfigBuilder.editableJson(profile) }.getOrElse { profile.xrayJson.orEmpty() }))
                            }
                        }
                        MenuEntry(tr("Редактировать", "Edit"), LucideIcons.Sliders) {
                            menuAt = null
                            app.editingProfile.value = profile.id
                        }
                        MenuDivider()
                        MenuEntry(tr("Удалить", "Delete"), LucideIcons.Trash, danger = true) {
                            menuAt = null
                            app.deleteProfile(profile.id)
                        }
                    }
                }
            }
        }
        if (!last) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f), thickness = 1.dp)
    }
}

@Composable
fun PingLabel(ping: Long?) {
    val colors = LocalPingColors.current
    if (ping == null) return
    val color = when {
        ping == Pinger.FAILED -> colors.bad
        ping < 300 -> colors.good
        ping < 800 -> colors.medium
        else -> colors.bad
    }
    Text(
        if (ping == Pinger.FAILED) "—" else "$ping ms",
        fontFamily = MonoFamily,
        fontSize = 11.sp,
        color = if (ping == Pinger.FAILED) color else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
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
        TransportDropdown(app, mode, Modifier.align(Alignment.TopEnd).padding(top = 22.dp, end = 24.dp).width(260.dp))

        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 24.dp).padding(bottom = 90.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PowerButton(status.state) { app.connection.toggle() }
            Spacer(Modifier.height(20.dp))
            val connectedFor = rememberTicker(status.since)
            androidx.compose.animation.AnimatedContent(
                targetState = status.state,
                transitionSpec = {
                    (slideInVertically(tween(320, easing = Motion.Arrive)) { it } + fadeIn(tween(220))) togetherWith
                        (slideOutVertically(tween(180, easing = Motion.Leave)) { -it } + fadeOut(tween(140)))
                },
            ) { state ->
                Text(
                    when (state) {
                        ConnectionState.DISCONNECTED -> tr("Не подключено", "Not connected")
                        ConnectionState.CONNECTING -> tr("Подключение…", "Connecting…")
                        ConnectionState.CONNECTED -> formatDuration(connectedFor)
                        ConnectionState.DISCONNECTING -> tr("Отключение…", "Disconnecting…")
                    },
                    fontSize = 16.sp,
                    fontFamily = if (state == ConnectionState.CONNECTED) MonoFamily else null,
                    color = colors.onSurfaceVariant,
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = status.state == ConnectionState.CONNECTED,
                enter = expandVertically(tween(260, easing = Motion.Arrive)) + fadeIn(tween(260, delayMillis = 80)),
                exit = shrinkVertically(tween(200, easing = Motion.Leave)) + fadeOut(tween(120)),
            ) {
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    SpeedLabel(LucideIcons.ArrowDown, formatSpeed(traffic.proxySpeed.download + traffic.directSpeed.download))
                    SpeedLabel(LucideIcons.ArrowUp, formatSpeed(traffic.proxySpeed.upload + traffic.directSpeed.upload))
                }
            }
            var lastError by remember { mutableStateOf<String?>(null) }
            status.error?.let { lastError = it }
            androidx.compose.animation.AnimatedVisibility(
                visible = status.error != null,
                enter = expandVertically(tween(300, easing = Motion.Arrive)) + fadeIn(tween(240, delayMillis = 60)),
                exit = shrinkVertically(tween(220, easing = Motion.Leave)) + fadeOut(tween(140)),
            ) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
              lastError?.let { error ->
                Spacer(Modifier.height(16.dp))
                if (error == ConnectionManager.ERROR_NEEDS_SERVICE || error == ConnectionManager.ERROR_SERVICE_OUTDATED) {
                    // As in Happ, a TUN runs in a system service; installing it asks for administrator rights once.
                    val busy by app.serviceBusy.collectAsState()
                    val update = error == ConnectionManager.ERROR_SERVICE_OUTDATED
                    Text(
                        if (update) {
                            tr(
                                "Службу LimCore нужно обновить до версии приложения. Windows попросит права администратора.",
                                "The LimCore service needs updating to this app's version. Windows asks for administrator rights.",
                            )
                        } else {
                            tr(
                                "Для режима TUN нужна служба LimCore. Она устанавливается один раз, Windows попросит права администратора.",
                                "TUN mode needs the LimCore service. It's installed once; Windows asks for administrator rights.",
                            )
                        },
                        fontSize = 13.sp,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(320.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton(
                        when {
                            busy -> tr("Установка…", "Installing…")
                            update -> tr("Обновить службу", "Update the service")
                            else -> tr("Установить службу", "Install the service")
                        },
                        icon = LucideIcons.Shield,
                    ) {
                        if (!busy) {
                            app.connection.clearError()
                            app.installService(connectAfter = true)
                        }
                    }
                } else {
                    Text(error, fontSize = 13.sp, color = colors.error, textAlign = TextAlign.Center, maxLines = 4)
                }
              }
              }
            }
        }

        // Happ: the selected server's flag and name above the ping button.
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (selected != null) {
                val (flag, name) = splitFlag(selected.name)
                FlagBadge(flag, 34.dp)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val measured = pings.containsKey(selected.id)
                    if (measured) {
                        Spacer(Modifier.width(8.dp))
                        Box(contentAlignment = Alignment.Center) {
                            val measuring = pings[selected.id] == null
                            OrbMorph(active = measuring, icon = null, size = 20.dp, dots = 60, dotScale = 2.4f, color = colors.onSurface)
                            if (!measuring) PingLabel(pings[selected.id])
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            PrimaryButton(tr("Тест пинга", "Ping test"), Modifier.width(200.dp), enabled = selected != null) {
                selected?.let { app.pingProfiles(listOf(it)) }
            }
        }
    }
}

@Composable
fun tunnelModeLabel(mode: TunnelMode) = when (mode) {
    TunnelMode.MIXED -> tr("Смешанный", "Mixed")
    TunnelMode.SYSTEM_PROXY -> tr("Прокси", "Proxy")
    TunnelMode.TUN -> "TUN - Xray TUN"
    TunnelMode.PROXY_ONLY -> tr("Только локальный прокси", "Local proxy only")
}

/**
 * Happ's transport mode picker: "Прокси" and a TUN provider are switched on and off
 * independently (both on is "Смешанный"), plus "Использовать локальный DNS". The menu stays
 * open while items are toggled.
 */
@Composable
private fun TransportDropdown(app: DesktopApp, mode: TunnelMode, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val localDns by app.settings.localDns.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(Ui.ControlHeight)
                .clip(Ui.ControlShape)
                .background(colors.surfaceContainerHighest)
                .clickable { open = true }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedContent(
                targetState = mode,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                modifier = Modifier.weight(1f),
            ) { m ->
                Text(
                    when (m) {
                        // Happ: "TUN" stands out, the provider follows it.
                        TunnelMode.TUN -> buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("TUN") }
                            withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(" - Xray TUN") }
                        }
                        else -> AnnotatedString(tunnelModeLabel(m))
                    },
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (m == TunnelMode.PROXY_ONLY) colors.onSurfaceVariant else colors.onSurface,
                )
            }
            MorphIcon(if (open) LucideIcons.ChevronUp else LucideIcons.ChevronDown, null, size = 14.dp, tint = colors.onSurfaceVariant)
        }
        AppMenu(open, onDismiss = { open = false }, modifier = Modifier.width(260.dp)) {
            TransportItem(tr("Прокси", "Proxy"), mode.setsSystemProxy) {
                app.setTunnelMode(TunnelMode.of(mode.usesTun, !mode.setsSystemProxy))
            }
            Text(
                "TUN",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 23.dp, top = 6.dp, bottom = 2.dp),
            )
            TUN_PROVIDERS.forEach { provider ->
                TransportItem(provider, mode.usesTun) { app.setTunnelMode(TunnelMode.of(!mode.usesTun, mode.setsSystemProxy)) }
            }
            TransportItem(tr("Использовать локальный DNS", "Use local DNS"), localDns) {
                app.settings.localDns.set(!localDns)
                app.connection.reconnectIfActive()
            }
        }
    }
}

@Composable
private fun TransportItem(text: String, on: Boolean, onClick: () -> Unit) = MenuItem(text, selected = on, onClick = onClick)

@Composable
private fun SpeedLabel(icon: ImageVector, text: String) {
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

/**
 * Happ's power button: a dark disc in rings, the outer ring breathing while connecting.
 * The power symbol morphs into a shield with a tick once connected, as on Android; while
 * connecting the orb turns in its place.
 */
@Composable
private fun PowerButton(state: ConnectionState, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val connected = state == ConnectionState.CONNECTED
    val busy = state == ConnectionState.CONNECTING || state == ConnectionState.DISCONNECTING
    val glow by rememberInfiniteTransition().animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
    )
    val good = LocalPingColors.current.good
    val ring by animateColorAsState(if (connected) good.copy(alpha = 0.6f) else colors.outlineVariant, tween(400))
    val waves by animateFloatAsState(if (connected) 1f else 0f, tween(600))
    val wave by rememberInfiniteTransition().animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
    )
    // Pressing sinks the button a little.
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val pushed by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.5f, stiffness = 700f))
    Box(Modifier.size(260.dp), contentAlignment = Alignment.Center) {
        if (waves > 0f) {
            // Two waves, half a cycle apart, spreading from the button and fading out.
            androidx.compose.foundation.Canvas(Modifier.size(260.dp)) {
                val inner = 70.dp.toPx()
                val outer = size.minDimension / 2
                for (k in 0..1) {
                    val t = (wave + k * 0.5f) % 1f
                    drawCircle(
                        color = good.copy(alpha = (1 - t) * 0.35f * waves),
                        radius = inner + (outer - inner) * t,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }
        }
        Box(Modifier.size(230.dp).scale(if (busy) glow else 1f).clip(CircleShape).border(1.dp, ring, CircleShape))
        Box(
            Modifier
                .size(186.dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(colors.surfaceContainerHighest, colors.surfaceContainerLow)))
                .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), CircleShape),
        )
        Box(
            Modifier
                .size(140.dp)
                .scale(pushed)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(colors.surfaceContainerHigh, colors.surfaceContainer)))
                .border(1.5.dp, if (connected) ring else colors.outline.copy(alpha = 0.35f), CircleShape)
                .clickable(interactionSource = press, indication = null, enabled = !busy, onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            OrbMorph(
                active = busy,
                icon = if (connected) LucideIcons.ShieldCheck else LucideIcons.Power,
                size = 76.dp,
                iconFraction = 0.74f,
                dots = 144,
                dotScale = 1.4f,
                color = if (connected) good else colors.onSurfaceVariant,
            )
        }
    }
}
