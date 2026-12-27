package com.limcore.vpn.ui

import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.app
import com.limcore.vpn.data.MEMES_ENABLED
import com.limcore.vpn.data.SubscriptionUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.Image
import android.graphics.BitmapFactory
import kotlin.math.abs
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.data.SwipeAction
import com.limcore.vpn.data.ConfigGroup
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.PromoCard
import com.limcore.vpn.data.forLanguage
import com.limcore.vpn.ui.morph.MorphIcon
import com.limcore.vpn.data.PingColor
import com.limcore.vpn.data.PingColorChoice
import com.limcore.vpn.data.PingResult
import com.limcore.vpn.data.PingResultChoice
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.ui.theme.LocalGradients
import com.limcore.vpn.ui.theme.LocalPingColors
import com.limcore.vpn.ui.theme.appBackground
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.vpn.Pinger
import com.limcore.vpn.vpn.AppTraffic
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.vpn.VpnStatus

/** A block of servers on the home screen: one subscription, a config group or the other hand-added servers. */
data class ServerGroup(
    val id: String,
    val subscription: Subscription?,
    val profiles: List<Profile>,
    val configGroup: ConfigGroup? = null,
)

/** The title of a group: the subscription's, the config group's name or "My servers". */
@Composable
fun ServerGroup.displayName(): String = subscription?.title ?: configGroup?.name ?: stringResource(R.string.my_servers)

class HomeActions(
    val onToggleVpn: () -> Unit,
    val onSelect: (Profile) -> Unit,
    val onToggleGroup: (String) -> Unit,
    val onSetAllCollapsed: (Boolean) -> Unit,
    val onRefresh: (String) -> Unit,
    val onPing: (String) -> Unit,
    val onCancelPing: (String) -> Unit,
    val pingCancellationCount: (String) -> Int,
    /** Opens the ⋮ sheet of a group. */
    val onGroupMenu: (ServerGroup) -> Unit,
    /** Opens the config editor of a server. */
    val onEditProfile: (Profile) -> Unit,
    val onAddSubscription: () -> Unit,
    val onPasteClipboard: () -> Unit,
    val onManualInput: () -> Unit,
    val onCreateGroup: () -> Unit,
    /** "Send from phone": a QR code with a local web page for pasting links (for TVs). */
    val onReceiveFromPhone: () -> Unit,
    val onPasteConfig: () -> Unit,
    val onScanQr: () -> Unit,
    val onImportFile: () -> Unit,
    /** Swipe right on a server. */
    val onPingProfile: (Profile) -> Unit,
    /** Swipe left on a server. */
    val onDeleteProfile: (Profile) -> Unit,
    /** Long press on a server: share, edit, delete. */
    val onServerMenu: (Profile) -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenStatistics: () -> Unit,
    /** The chart button by the power button: which apps use the VPN (vpn/AppTraffic). */
    val onOpenAppTraffic: () -> Unit,
    val onOpenAbout: () -> Unit,
)

/** The group's delays as a colored mark only (Settings → Ping → result, or its provider's ping-result). */
private val LocalPingAsIcon = staticCompositionLocalOf { false }

/** The group's delay colors say only whether a server answered (Settings → Ping → color, or ping-color). */
private val LocalPingByAvailability = staticCompositionLocalOf { false }

/** Settings → Interface → what swiping a server right and left does. */
private val LocalSwipes = staticCompositionLocalOf { SwipeAction.PING to SwipeAction.DELETE }

/**
 * Home screen laid out like Happ: settings and add buttons on top, the power button
 * pinned under them, and only the subscription list scrolls below.
 */
@Composable
fun HomeScreen(
    status: VpnStatus,
    /** Links promoted above the servers (promo.json); empty while switched off remotely. */
    promo: List<PromoCard>,
    profiles: List<Profile>,
    groups: List<ServerGroup>,
    selected: Profile?,
    pings: androidx.compose.runtime.State<Map<String, Long?>>,
    /** Settings → Ping → result: the user's choice or each subscription's provider. */
    pingResult: PingResultChoice,
    /** Settings → Ping → color: the user's choice or each subscription's provider. */
    pingColor: PingColorChoice = PingColorChoice.PROVIDER,
    /** Settings → Interface → speed under the power button. */
    speedOnHome: Boolean = true,
    /** Settings → Interface → gestures: right and left swipes on a server. */
    swipeRight: SwipeAction = SwipeAction.PING,
    swipeLeft: SwipeAction = SwipeAction.DELETE,
    /** Settings → Subscriptions → Collapsing subscriptions. */
    collapsible: Boolean,
    collapsed: Set<String>,
    refreshing: Set<String>,
    /** Subscriptions updated a moment ago (their refresh icon shows a tick). */
    justUpdated: Set<String>,
    snackbar: SnackbarHostState,
    actions: HomeActions,
) {
    // Hoist scrolling above the layout branch so rotation keeps the same server in view.
    val listState = rememberLazyListState()
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    val matchingIds = rememberServerMatches(profiles, term)
    LaunchedEffect(groups.isEmpty()) { if (groups.isEmpty()) query = "" }
    val serverList: @Composable (Boolean) -> Unit = { framed ->
        HomeServerList(groups, selected?.id, pings, pingResult, pingColor, swipeRight, swipeLeft,
            collapsible, collapsed, refreshing, justUpdated, listState, actions, framed,
            query, { query = it }, matchingIds)
    }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = {
            // Messages in the app's own colours (Settings → Colors), like its cards, not Material's dark bar.
            SnackbarHost(snackbar) { data ->
                val colors = MaterialTheme.colorScheme
                Snackbar(
                    data,
                    shape = RoundedCornerShape(16.dp),
                    containerColor = colors.surfaceContainerHighest,
                    contentColor = colors.onSurface,
                    actionColor = colors.primary,
                    dismissActionContentColor = colors.onSurfaceVariant,
                )
            }
        },
        containerColor = Color.Transparent,
        modifier = Modifier.appBackground(),
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            // Use the available window, including split-screen, rather than the device model.
            val wide = LocalWideAppLayout.current
            val panelWidth = (maxWidth * 0.38f).coerceIn(224.dp, 380.dp)
            if (wide) {
                // The shared app frame supplies the safe area and persistent navigation.
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(Modifier.fillMaxSize().focusGroup()) {
                            Row(
                                Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.my_servers), style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(8.dp))
                                if (term.isEmpty()) CollapseAllButton(groups, collapsible, collapsed, actions)
                            }
                            HomePromos(promo)
                            Box(Modifier.weight(1f)) { serverList(true) }
                        }
                    }
                    HomeConnectionPanel(status, selected, pings, speedOnHome, actions, Modifier.width(panelWidth).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                    if (!typing || this@BoxWithConstraints.maxHeight >= 220.dp) TopBar(actions, status, selected)
                    if (!typing) {
                        if (profiles.isNotEmpty() || status.state != VpnState.DISCONNECTED) {
                            val scale = LocalDensity.current.fontScale
                            val diameter = phonePowerSize(this@BoxWithConstraints.maxHeight.value, scale).dp
                            // Keep the side buttons away from the ring, even in narrow multi-window mode.
                            val ringSize = diameter.coerceAtMost((this@BoxWithConstraints.maxWidth - 112.dp).coerceAtLeast(64.dp))
                            Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                                PowerButton(status.state, actions.onToggleVpn, ringSize)
                                Box(Modifier.align(Alignment.TopEnd).padding(end = 4.dp)) {
                                    if (term.isEmpty()) CollapseAllButton(groups, collapsible, collapsed, actions)
                                }
                                Box(Modifier.align(Alignment.TopStart).padding(start = 4.dp)) {
                                    AppTrafficButton(actions)
                                }
                            }
                            if (speedOnHome && status.state == VpnState.CONNECTED) {
                                LiveSpeed(true, Modifier.padding(horizontal = 12.dp), stableColumns = true)
                            }
                        }
                        HomePromos(promo)
                    }
                    Box(Modifier.weight(1f)) { serverList(false) }
                }
            }
        }
    }
}

/** Stable center axis; text and traffic changes never reposition the connection controls. */
@Composable
private fun HomeConnectionPanel(
    status: VpnStatus,
    selected: Profile?,
    pings: androidx.compose.runtime.State<Map<String, Long?>>,
    speedOnHome: Boolean,
    actions: HomeActions,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Surface(modifier, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.home_connection), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                AppTrafficButton(actions)
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).focusGroup()) {
                val compact = maxHeight < 480.dp
                // Reserve the text, speed and action rows before choosing the ring's actual size.
                val powerSize = if (compact) (maxHeight - 138.dp * fontScale).coerceIn(80.dp, 128.dp) else 184.dp
                Column(
                    Modifier.align(Alignment.Center).fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 16.dp),
                ) {
                    PowerButton(status.state, actions.onToggleVpn, powerSize)
                    ConnectionDetails(status, selected, Modifier.fillMaxWidth().heightIn(min = 46.dp * fontScale))
                    // Keep the same slot when connecting, disconnected, or speeds are hidden.
                    Box(Modifier.fillMaxWidth().heightIn(min = 32.dp * fontScale), contentAlignment = Alignment.Center) {
                        LiveSpeed(speedOnHome && status.state == VpnState.CONNECTED, stableColumns = true)
                    }
                    if (selected != null) {
                        val measurement by pingFor(pings, selected.id)
                        TextButton(onClick = { actions.onPingProfile(selected) }, enabled = !measurement.second || measurement.first != null) {
                            Icon(LucideIcons.Activity, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.test_ping), textAlign = TextAlign.Center)
                        }
                        if (measurement.second) {
                            CompositionLocalProvider(LocalReducedEffects provides reducedHomeMotion()) {
                                ServerPing(measurement.first)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionDetails(status: VpnStatus, selected: Profile?, modifier: Modifier = Modifier) {
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(when (status.state) {
                VpnState.DISCONNECTED -> R.string.status_disconnected
                VpnState.CONNECTING -> R.string.status_connecting
                VpnState.CONNECTED -> R.string.status_connected
            }),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
        // The full panel width belongs to the name, including any trailing provider suffix.
        val name = if (status.state == VpnState.DISCONNECTED) selected?.name else status.profileName
        Text(
            name.orEmpty(), modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomePromos(promo: List<PromoCard>) {
    AnimatedVisibility(promo.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        PromoRow(promo, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
    }
}

/** Opens App traffic (Android 10+, where apps can be told apart), connected or not. */
@Composable
private fun AppTrafficButton(actions: HomeActions) {
    if (!AppTraffic.supported) return
    IconButton(onClick = actions.onOpenAppTraffic) {
        Icon(LucideIcons.ChartBarDecreasing, contentDescription = stringResource(R.string.app_traffic))
    }
}

@Composable
private fun CollapseAllButton(groups: List<ServerGroup>, collapsible: Boolean, collapsed: Set<String>, actions: HomeActions) {
    if (groups.isEmpty() || !collapsible) return
    val allCollapsed = groups.all { it.id in collapsed }
    IconButton(onClick = { actions.onSetAllCollapsed(!allCollapsed) }) {
        MorphIcon(
            if (allCollapsed) LucideIcons.ChevronsUpDown else LucideIcons.ChevronsDownUp,
            contentDescription = stringResource(if (allCollapsed) R.string.show_all else R.string.hide_all),
        )
    }
}

@Composable
private fun HomeServerList(
    groups: List<ServerGroup>, selectedId: String?, pings: androidx.compose.runtime.State<Map<String, Long?>>,
    pingResult: PingResultChoice, pingColor: PingColorChoice,
    swipeRight: SwipeAction, swipeLeft: SwipeAction, collapsible: Boolean,
    collapsed: Set<String>, refreshing: Set<String>, justUpdated: Set<String>,
    listState: androidx.compose.foundation.lazy.LazyListState, actions: HomeActions, framed: Boolean,
    query: String, onQuery: (String) -> Unit, matchingIds: Set<String>?,
) {
    val reduced = reducedHomeMotion()
    val filtering = query.isNotBlank()
    var previousQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (previousQuery != query) {
            previousQuery = query
            listState.scrollToItem(0)
        }
    }
    val visible = remember(groups, filtering, matchingIds) {
        if (filtering && matchingIds == null) emptyList() else groups.mapNotNull { group ->
            val rows = if (matchingIds == null) group.profiles else group.profiles.filter { it.id in matchingIds }
            if (filtering && rows.isEmpty()) null else group to rows
        }
    }
    CompositionLocalProvider(LocalReducedEffects provides reduced, LocalSwipes provides (swipeRight to swipeLeft)) {
        Column(Modifier.fillMaxSize().imePadding()) {
            if (groups.isNotEmpty()) {
                ServerSearch(query, framed, onQuery)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = if (framed) PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    else PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            ) {
                if (groups.isEmpty()) item { EmptyState(actions) }
                if (matchingIds != null && visible.isEmpty()) item {
                    Text(
                        stringResource(R.string.server_no_matches),
                        Modifier.fillMaxWidth().padding(24.dp),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                visible.forEachIndexed { index, (group, rows) ->
                    val folded = !filtering && collapsible && group.id in collapsed
                    val hasRows = !folded && rows.isNotEmpty()
                    item(key = "header:${group.id}", contentType = "header") {
                        if (index > 0) Spacer(Modifier.height(12.dp))
                        if (filtering) {
                            SearchGroupHeader(group, rows.size, actions)
                        } else {
                            GroupHeader(group, collapsible, folded, group.id in refreshing,
                                group.id in justUpdated, pings, actions)
                        }
                    }
                    if (hasRows) {
                        val owner = group.subscription ?: Subscription(id = "", url = "", name = "")
                        val asIcon = owner.pingResultFor(pingResult) == PingResult.ICON
                        val byAvailability = owner.pingColorFor(pingColor) == PingColor.AVAILABILITY
                        items(
                            count = rows.size,
                            key = { "server:${rows[it].id}" },
                            contentType = { "server" },
                        ) { row ->
                            val profile = rows[row]
                            CompositionLocalProvider(LocalPingAsIcon provides asIcon, LocalPingByAvailability provides byAvailability) {
                                val measurement by pingFor(pings, profile.id)
                                GroupServer(profile, row == 0, row == rows.lastIndex,
                                    group.subscription?.settingsHidden == true, profile.id == selectedId,
                                    measurement.first, measurement.second, actions)
                            }
                        }
                    }
                }
                item { Spacer(Modifier.navigationBarsPadding()) }
            }
        }
    }
}

@Composable
internal fun rememberServerMatches(profiles: List<Profile>, term: String): Set<String>? {
    var matchingIds by remember(profiles, term) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(profiles, term) {
        if (term.isNotEmpty()) {
            matchingIds = withContext(Dispatchers.Default) { profiles.matchingServerIds(term) }
        }
    }
    return matchingIds
}

@Composable
internal fun ServerSearch(
    query: String,
    framed: Boolean,
    onQuery: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    LimTextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().padding(horizontal = if (framed) 8.dp else 12.dp).padding(bottom = 12.dp),
        placeholder = stringResource(
            if (LocalDensity.current.fontScale > 1.25f || framed) R.string.server_search_short else R.string.server_filter,
        ),
        minHeight = 48.dp,
        leading = {
            Icon(LucideIcons.Search, stringResource(R.string.search),
                Modifier.padding(start = 6.dp, end = 10.dp).size(20.dp), colors.onSurfaceVariant)
        },
        trailing = if (query.isEmpty()) null else ({
            IconButton(onClick = { onQuery("") }) {
                Icon(LucideIcons.X, stringResource(R.string.clear), Modifier.size(18.dp))
            }
        }),
    )
}

@Composable
private fun TopBar(actions: HomeActions, status: VpnStatus, selected: Profile?) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = actions.onOpenSettings) {
            Icon(LucideIcons.Settings, contentDescription = stringResource(R.string.settings))
        }
        val name = if (status.state == VpnState.DISCONNECTED) selected?.name else status.profileName
        Column(
            Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(when {
                    status.state == VpnState.CONNECTING -> R.string.status_connecting
                    status.state == VpnState.CONNECTED -> R.string.status_connected
                    name == null -> R.string.app_name_short
                    else -> R.string.status_disconnected
                }),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (!name.isNullOrBlank()) {
                Text(name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AddMenu(actions)
    }
}

@Composable
private fun AddMenu(actions: HomeActions) {
    AppAddMenu { action ->
        when (action) {
            AppAddAction.SUBSCRIPTION -> actions.onAddSubscription()
            AppAddAction.CLIPBOARD -> actions.onPasteClipboard()
            AppAddAction.QR -> actions.onScanQr()
            AppAddAction.MANUAL -> actions.onManualInput()
            AppAddAction.CONFIG -> actions.onPasteConfig()
            AppAddAction.FILE -> actions.onImportFile()
            AppAddAction.RECEIVE -> actions.onReceiveFromPhone()
            AppAddAction.GROUP -> actions.onCreateGroup()
        }
    }
}

@Composable
fun AppAddMenu(onAction: (AppAddAction) -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menuOpen = true }) {
            MorphIcon(if (menuOpen) LucideIcons.X else LucideIcons.Plus, contentDescription = stringResource(R.string.add))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            MenuItem(LucideIcons.Layers, R.string.add_subscription) {
                menuOpen = false
                onAction(AppAddAction.SUBSCRIPTION)
            }
            HorizontalDivider()
            MenuItem(LucideIcons.Clipboard, R.string.paste_clipboard) {
                menuOpen = false
                onAction(AppAddAction.CLIPBOARD)
            }
            MenuItem(LucideIcons.QrCode, R.string.qr_code) {
                menuOpen = false
                onAction(AppAddAction.QR)
            }
            MenuItem(LucideIcons.Pencil, R.string.manual_input) {
                menuOpen = false
                onAction(AppAddAction.MANUAL)
            }
            MenuItem(LucideIcons.Braces, R.string.paste_config) {
                menuOpen = false
                onAction(AppAddAction.CONFIG)
            }
            MenuItem(LucideIcons.FileText, R.string.choose_file) {
                menuOpen = false
                onAction(AppAddAction.FILE)
            }
            HorizontalDivider()
            MenuItem(LucideIcons.Monitor, R.string.receive_from_phone) {
                menuOpen = false
                onAction(AppAddAction.RECEIVE)
            }
            HorizontalDivider()
            MenuItem(LucideIcons.FolderPlus, R.string.create_group) {
                menuOpen = false
                onAction(AppAddAction.GROUP)
            }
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

/**
 * The promoted links above the servers: one card across the list, several in a row that
 * scrolls sideways (edge to edge, the next card peeking out).
 */
@Composable
private fun PromoRow(cards: List<PromoCard>, modifier: Modifier) {
    if (cards.size == 1) {
        PromoCardView(cards.single(), modifier.fillMaxWidth())
        return
    }
    LazyRow(
        modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                // Out over the list's side padding, so cards scroll in from the screen's edges.
                val extra = 24.dp.roundToPx()
                val placeable = measurable.measure(
                    constraints.copy(minWidth = constraints.maxWidth + extra, maxWidth = constraints.maxWidth + extra),
                )
                layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
            },
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(cards.size) { i -> PromoCardView(cards[i], Modifier.fillParentMaxWidth(0.82f)) }
    }
}

/** One promoted link with its picture or the badge of its service, opened on tap. */
@Composable
private fun PromoCardView(card: PromoCard, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val language = LocalConfiguration.current.locales[0].language
    val kind = remember(card.url, card.icon) { card.icon?.let(PromoKind::named) ?: PromoKind.of(card.url) }
    // Keyed on the file's time too: a refresh can replace the picture under the same name.
    val picture = remember(card.iconFile, card.iconFile?.lastModified()) {
        card.iconFile?.let { runCatching { BitmapFactory.decodeFile(it.path)?.asImageBitmap() }.getOrNull() }
    }
    Row(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceContainer)
            .clickable { runCatching { uriHandler.openUri(card.url) } }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (picture != null) {
            Image(picture, null, Modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop)
        } else {
            val fill = when (card.colors.size) {
                0 -> null
                1 -> SolidColor(Color(card.colors[0]))
                else -> Brush.verticalGradient(card.colors.map { Color(it) })
            }
            PromoBadge(kind, fill = fill)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                card.title.forLanguage(language) ?: stringResource(kind.title),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                card.subtitle.forLanguage(language) ?: card.url.removePrefix("https://").removeSuffix("/"),
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(LucideIcons.ChevronRight, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
    }
}

/** The big power button; its fill, ring and glow alone tell the connection state. */
/** "↓ 1,2 МБ/с   ↑ 85 КБ/с" under the power button while connected. */
@Composable
private fun LiveSpeed(visible: Boolean, modifier: Modifier = Modifier, stableColumns: Boolean = false) {
    val traffic by VpnController.trafficFlow.collectAsStateWithLifecycle()
    AnimatedVisibility(visible, modifier.fillMaxWidth(), enter = fadeIn(), exit = fadeOut()) {
        // Tabular digits keep the line from jumping as the numbers change.
        val style = MaterialTheme.typography.bodyMedium.copy(
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFeatureSettings = "tnum",
        )
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(if (stableColumns) 20.dp else 24.dp, Alignment.CenterHorizontally),
        ) {
            if (stableColumns) {
                Text("↓ ${displaySpeed(traffic.download)}", style = style, modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                Text("↑ ${displaySpeed(traffic.upload)}", style = style, modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            } else {
                Text("↓ ${displaySpeed(traffic.download)}", style = style)
                Text("↑ ${displaySpeed(traffic.upload)}", style = style)
            }
        }
    }
}

@Composable
private fun PowerButton(state: VpnState, onClick: () -> Unit, diameter: Dp = 220.dp) {
    val colors = MaterialTheme.colorScheme
    val reduced = reducedHomeMotion()
    val memeConnectedFace by LocalContext.current.app.settings.memeConnectedFace.state.collectAsStateWithLifecycle()
    val connected = state == VpnState.CONNECTED
    val connecting = state == VpnState.CONNECTING
    val colorDuration = if (reduced) 0 else 240
    val fill by animateColorAsState(if (connected) colors.primary else colors.surfaceContainerHigh, tween(colorDuration), label = "fill")
    val content by animateColorAsState(if (connected) colors.onPrimary else colors.onSurface, tween(colorDuration), label = "content")
    val ring by animateColorAsState(
        if (connected) colors.primary.copy(alpha = 0.45f) else colors.outlineVariant,
        tween(colorDuration),
        label = "ring",
    )
    val glow by animateFloatAsState(if (connected) 1f else 0f, tween(if (reduced) 0 else 320), label = "glow")
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (pressed && !reduced) 0.96f else 1f,
        spring(dampingRatio = 1f, stiffness = 640f), label = "press")
    // The palette's accent gradient fills the button once connected, over the plain fill.
    val gradient = LocalGradients.current.accent

    val sizeRatio = diameter / 220.dp
    Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
        // Soft glow behind the button while connected.
        if (!reduced && glow > 0f) {
            val glowColor = colors.primary.copy(alpha = 0.18f * glow)
            val glowEnd = (if (gradient != null) colors.tertiary else colors.primary).copy(alpha = 0.18f * glow)
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    Brush.radialGradient(listOf(glowColor, glowEnd.copy(alpha = glowEnd.alpha * 0.5f), Color.Transparent), center, size.minDimension / 2),
                )
            }
        }
        if (connecting && !reduced) {
            val transition = rememberInfiniteTransition(label = "connecting")
            val angle by transition.animateFloat(
                0f,
                360f,
                infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
                label = "angle",
            )
            val arcColor = colors.onSurface
            Canvas(Modifier.size(206.dp * sizeRatio)) {
                drawArc(
                    color = arcColor,
                    startAngle = angle,
                    sweepAngle = 70f,
                    useCenter = false,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        } else {
            Box(Modifier.size(206.dp * sizeRatio).border(1.dp, ring, CircleShape))
        }
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = fill,
            contentColor = content,
            border = if (focused) BorderStroke(3.dp, if (connected) colors.onPrimary else colors.primary) else if (connected) null else BorderStroke(1.dp, colors.outlineVariant),
            interactionSource = interaction,
            modifier = Modifier
                .size(172.dp * sizeRatio)
                .graphicsLayer { scaleX = scale; scaleY = scale },
        ) {
            Box(
                if (gradient != null) Modifier.fillMaxSize().background(gradient, alpha = glow) else Modifier,
                contentAlignment = Alignment.Center,
            ) {
                if (connected && memeConnectedFace && MEMES_ENABLED && !reduced) {
                    ConnectedMeme(
                        Modifier.size(100.dp * sizeRatio),
                        contentDescription = stringResource(R.string.disconnect),
                    )
                } else {
                    MorphIcon(
                        if (connected) LucideIcons.ShieldCheck else LucideIcons.Power,
                        contentDescription = stringResource(when {
                            connecting -> R.string.cancel
                            connected -> R.string.disconnect
                            else -> R.string.connect
                        }),
                        size = 60.dp * sizeRatio,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyState(actions: HomeActions) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(88.dp).background(colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            Icon(LucideIcons.Globe, null, Modifier.size(44.dp), tint = colors.onSurfaceVariant)
        }
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(stringResource(R.string.empty_hint), style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        Button(
            onClick = actions.onAddSubscription, shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 52.dp),
        ) {
            Icon(LucideIcons.Layers, null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.add_subscription), fontSize = 16.sp, textAlign = TextAlign.Center)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 320.dp || LocalDensity.current.fontScale > 1.2f) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImportButton(LucideIcons.Clipboard, R.string.from_clipboard, actions.onPasteClipboard, Modifier.fillMaxWidth())
                    ImportButton(LucideIcons.QrCode, R.string.qr_code, actions.onScanQr, Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImportButton(LucideIcons.Clipboard, R.string.from_clipboard, actions.onPasteClipboard, Modifier.weight(1f))
                    ImportButton(LucideIcons.QrCode, R.string.qr_code, actions.onScanQr, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ImportButton(icon: ImageVector, text: Int, onClick: () -> Unit, modifier: Modifier) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.heightIn(min = 52.dp),
    ) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(text), fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        }
    }
}

/** While typing, show the matches before the keyboard and keep the group menu available. */
@Composable
private fun SearchGroupHeader(group: ServerGroup, matches: Int, actions: HomeActions) {
    val colors = MaterialTheme.colorScheme
    val summary = stringResource(R.string.server_matches, matches, group.profiles.size)
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .background(colors.surfaceContainerLow)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            group.displayName(), Modifier.weight(1f).padding(end = 8.dp), fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "$matches / ${group.profiles.size}", Modifier.clearAndSetSemantics { contentDescription = summary },
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        )
        IconButton(onClick = { actions.onGroupMenu(group) }) {
            Icon(LucideIcons.MoreVertical, stringResource(R.string.more), Modifier.size(21.dp))
        }
    }
}

@Composable
private fun GroupHeader(
    group: ServerGroup,
    canCollapse: Boolean,
    collapsed: Boolean,
    refreshing: Boolean,
    updated: Boolean,
    pings: androidx.compose.runtime.State<Map<String, Long?>>,
    actions: HomeActions,
) {
    val colors = MaterialTheme.colorScheme
    val subscription = group.subscription
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(if (collapsed || group.profiles.isEmpty()) RoundedCornerShape(20.dp)
                else RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .background(colors.surfaceContainerLow),
    ) {
        val groupPinging by remember(group, pings) {
            androidx.compose.runtime.derivedStateOf {
                val results = pings.value
                group.profiles.any { results.containsKey(it.id) && results[it.id] == null }
            }
        }
        val count = pluralStringResource(R.plurals.server_total, group.profiles.size, group.profiles.size)
        val tools: @Composable () -> Unit = {
            if (subscription != null) {
                IconButton(onClick = { actions.onRefresh(group.id) }, enabled = !refreshing) {
                    RefreshMorph(refreshing, updated, colors.onSurface)
                }
            }
            PingButton(group.id, groupPinging, actions)
            IconButton(onClick = { actions.onGroupMenu(group) }) {
                Icon(LucideIcons.MoreVertical, stringResource(R.string.more), Modifier.size(21.dp))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp, end = 4.dp)) {
            val stacked = maxWidth < 336.dp || LocalDensity.current.fontScale > 1.25f
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .then(if (canCollapse) Modifier.clickable(role = Role.Button) { actions.onToggleGroup(group.id) } else Modifier)
                            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (canCollapse) {
                            MorphIcon(
                                if (collapsed) LucideIcons.ChevronRight else LucideIcons.ChevronDown,
                                contentDescription = stringResource(if (collapsed) R.string.expand else R.string.collapse),
                                size = 18.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            group.displayName(), fontSize = 17.sp, lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                        if (subscription?.pinned == true) {
                            Icon(LucideIcons.Pin, stringResource(R.string.pin), tint = colors.onSurfaceVariant,
                                modifier = Modifier.padding(start = 6.dp).size(14.dp))
                        }
                    }
                    if (!stacked) tools()
                }
                if (stacked) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(count, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                        tools()
                    }
                }
                val meta = mutableListOf<String>()
                if (!stacked) meta.add(count)
                if ((!stacked || !collapsed) && subscription != null && subscription.updatedAt > 0) {
                    val settings = LocalContext.current.app.settings
                    val autoUpdate by settings.subscriptionAutoUpdate.state.collectAsStateWithLifecycle()
                    val customHours by settings.subscriptionIntervalHours.state.collectAsStateWithLifecycle()
                    meta.add(remember(subscription.updatedAt) { formatUpdatedFull(subscription.updatedAt) })
                    if (autoUpdate && subscription.autoUpdate) {
                        meta.add(stringResource(R.string.auto_update_every, SubscriptionUpdater.intervalHours(customHours, subscription)))
                    }
                }
                if (meta.isNotEmpty()) {
                    Text(
                        meta.joinToString("  ·  "), Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                        fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (subscription != null) {
            if (!collapsed || LocalDensity.current.fontScale <= 1.25f) SubscriptionInfo(subscription)
            // Critical information, including expiry and renewal, stays visible even when folded.
            ProviderNotices(subscription)
        }

        Spacer(Modifier.height(if (collapsed || group.profiles.isEmpty()) 8.dp else 6.dp))
    }
}

@Composable
private fun GroupServer(
    profile: Profile, first: Boolean, last: Boolean, hidden: Boolean, selected: Boolean,
    ping: Long?, pingRequested: Boolean, actions: HomeActions,
) {
    val colors = MaterialTheme.colorScheme
    val shape = if (last) RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
        else androidx.compose.ui.graphics.RectangleShape
    Column(Modifier.clip(shape).background(colors.surfaceContainerLow)) {
        HorizontalDivider(
            modifier = Modifier.padding(start = if (first) 16.dp else 56.dp, end = 16.dp),
            color = colors.outlineVariant.copy(alpha = 0.45f),
            thickness = 0.5.dp,
        )
        val onEdit = if (hidden) null else ({ actions.onEditProfile(profile) })
        val onMenu = if (hidden) null else ({ actions.onServerMenu(profile) })
        val (swipeRight, swipeLeft) = LocalSwipes.current
        fun swipe(action: SwipeAction): (() -> Unit)? = when (action) {
            SwipeAction.PING -> ({ actions.onPingProfile(profile) })
            SwipeAction.DELETE -> ({ actions.onDeleteProfile(profile) })
            SwipeAction.EDIT -> onEdit
            SwipeAction.MENU -> onMenu
            SwipeAction.NONE -> null
        }
        SwipeActions(
            right = swipe(swipeRight)?.let { swipeRight to it },
            left = swipe(swipeLeft)?.let { swipeLeft to it },
        ) {
            ServerRow(
                profile = profile,
                onPing = { actions.onPingProfile(profile) },
                selected = selected,
                ping = ping,
                pingRequested = pingRequested,
                onEdit = onEdit,
                onLongClick = onMenu,
                onClick = { actions.onSelect(profile) },
            )
        }
    }
}

@Composable
private fun SubscriptionInfo(subscription: Subscription) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val used = subscription.upload + subscription.download
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = if (subscription.webPageUrl.isEmpty() && subscription.supportUrl.isEmpty()) 12.dp else 6.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            val total = if (subscription.total > 0) displayBytes(subscription.total) else "∞"
            val usage = "${displayBytes(used)} / $total"
            val expiry = if (subscription.expire > 0) {
                stringResource(R.string.expires_on, formatDate(subscription.expire))
            } else null
            Text(
                if (expiry == null) usage else "$usage  ·  $expiry",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurface,
            )
            if (subscription.total > 0) {
                TrafficBar(used, subscription.total, Modifier.fillMaxWidth().padding(top = 5.dp))
            }
        }
        if (subscription.webPageUrl.isNotEmpty()) {
            IconButton(onClick = { runCatching { uriHandler.openUri(subscription.webPageUrl) } }) {
                Icon(LucideIcons.Info, stringResource(R.string.description), Modifier.size(19.dp), colors.onSurfaceVariant)
            }
        }
        if (subscription.supportUrl.isNotEmpty()) {
            IconButton(onClick = { runCatching { uriHandler.openUri(subscription.supportUrl) } }) {
                Icon(LucideIcons.Send, stringResource(R.string.support), Modifier.size(19.dp), colors.onSurfaceVariant)
            }
        }
    }
    if (subscription.announce.isNotEmpty()) {
        Text(
            subscription.announce,
            fontSize = 11.sp,
            color = colors.onSurfaceVariant,
            lineHeight = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
        )
    }
}

/** The provider's info block (sub-info-*) and the expiry warning (sub-expire / notification-subs-expire). */
@Composable
private fun ProviderNotices(subscription: Subscription) {
    val ping = LocalPingColors.current
    subscription.expiryWarningDays()?.let { days ->
        val expired = subscription.expire * 1000 <= System.currentTimeMillis()
        val text = when {
            expired -> stringResource(R.string.sub_expired)
            days == 0L -> stringResource(R.string.sub_expires_today)
            else -> stringResource(R.string.sub_expires_in_days, days.toInt())
        }
        val link = subscription.renewUrl.ifEmpty { subscription.webPageUrl }.ifEmpty { subscription.supportUrl }
        Notice(text, ping.bad, stringResource(R.string.renew).takeIf { link.isNotEmpty() }, link)
    }
    subscription.info?.let { info ->
        val color = when (info.color) {
            "red" -> ping.bad
            "green" -> ping.good
            else -> MaterialTheme.colorScheme.primary
        }
        Notice(info.text, color, info.buttonText.takeIf { it.isNotEmpty() && info.buttonUrl.isNotEmpty() }, info.buttonUrl)
    }
}

@Composable
private fun Notice(text: String, accent: androidx.compose.ui.graphics.Color, button: String?, link: String) {
    val uriHandler = LocalUriHandler.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = 0.12f))
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
        if (button != null) {
            TextButton(onClick = { runCatching { uriHandler.openUri(link) } }) {
                Text(button, color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun TrafficBar(used: Long, total: Long, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val fraction = if (total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else 0f
    Box(modifier.height(4.dp).clip(CircleShape).background(colors.surfaceContainerHighest)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(colors.primary))
    }
}

/**
 * Happ's swipes on a server: drag it right or left past the threshold and let go to run the
 * action set for that side in Settings → Interface (by default right measures its delay, left
 * deletes it). A side without an action doesn't move. The row springs back either way; a tick
 * marks the moment the action is armed.
 */
@Composable
private fun SwipeActions(
    right: Pair<SwipeAction, () -> Unit>?,
    left: Pair<SwipeAction, () -> Unit>?,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val threshold = with(density) { 88.dp.toPx() }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedEffects.current
    var returning by remember { mutableStateOf<Job?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableStateOf(false) }
    val ping = LocalPingColors.current
    val colors = MaterialTheme.colorScheme
    val currentRight by rememberUpdatedState(right)
    val currentLeft by rememberUpdatedState(left)
    val dragState = rememberDraggableState { delta ->
        // Follows the finger 1:1 up to the threshold, then with resistance.
        val stretching = (offset > threshold && delta > 0) || (offset < -threshold && delta < 0)
        val next = offset + if (stretching) delta * 0.35f else delta
        val max = if (currentRight != null) threshold * 1.6f else 0f
        val min = if (currentLeft != null) -threshold * 1.6f else 0f
        offset = next.coerceIn(min, max)
        val nowArmed = offset != 0f && abs(offset) >= threshold
        if (nowArmed && !armed) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        armed = nowArmed
    }
    Box(Modifier.fillMaxWidth()) {
        val side = if (offset > 0) right else if (offset < 0) left else null
        if (side != null) {
            val action = side.first
            val color = when (action) {
                SwipeAction.PING -> ping.good
                SwipeAction.DELETE -> ping.bad
                else -> colors.primary
            }
            val tint = if (action == SwipeAction.PING || action == SwipeAction.DELETE) Color.White else colors.onPrimary
            Box(
                Modifier
                    .matchParentSize()
                    .background(color.copy(alpha = if (armed) 1f else 0.55f)),
                contentAlignment = if (offset > 0) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(
                    swipeIcon(action),
                    stringResource(swipeActionLabel(action)),
                    tint = tint,
                    modifier = Modifier
                        .padding(horizontal = 28.dp)
                        .size(24.dp)
                        .scale(if (armed) 1.15f else 1f),
                )
            }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.roundToInt(), 0) }
                .draggable(
                    orientation = Orientation.Horizontal,
                    enabled = right != null || left != null,
                    state = dragState,
                    onDragStarted = { returning?.cancel() },
                    onDragStopped = {
                        val action = when {
                            offset >= threshold -> currentRight?.second
                            offset <= -threshold -> currentLeft?.second
                            else -> null
                        }
                        armed = false
                        // Commit on release. A new drag can take over at the current position.
                        action?.invoke()
                        if (reduced) offset = 0f else returning = scope.launch {
                            animate(offset, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = 480f)) { value, _ ->
                                offset = value
                            }
                        }
                    },
                ),
        ) { content() }
    }
}

private fun swipeIcon(action: SwipeAction) = when (action) {
    SwipeAction.PING -> LucideIcons.Gauge
    SwipeAction.DELETE -> LucideIcons.Trash
    SwipeAction.EDIT -> LucideIcons.Pencil
    SwipeAction.MENU -> LucideIcons.MoreVertical
    SwipeAction.NONE -> LucideIcons.X
}

/** The name of a swipe action, in the gesture settings too. */
fun swipeActionLabel(action: SwipeAction) = when (action) {
    SwipeAction.PING -> R.string.test_ping
    SwipeAction.DELETE -> R.string.delete
    SwipeAction.EDIT -> R.string.swipe_edit
    SwipeAction.MENU -> R.string.swipe_menu
    SwipeAction.NONE -> R.string.swipe_none
}

@Composable
private fun ServerRow(
    profile: Profile,
    selected: Boolean,
    ping: Long?,
    pingRequested: Boolean,
    onPing: () -> Unit,
    onEdit: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val (flag, name) = remember(profile.name) { splitFlag(profile.name) }
    val duration = if (LocalReducedEffects.current) 0 else 180
    val pingAction = stringResource(R.string.test_ping)
    val compact = LocalDensity.current.fontScale > 1.25f
    val rowColor by animateColorAsState(
        if (selected) colors.surfaceContainerHigh else colors.surfaceContainerLow,
        tween(duration),
        label = "row",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .background(rowColor)
            .semantics {
                this.selected = selected
                customActions = listOf(CustomAccessibilityAction(pingAction) { onPing(); true })
            }
            .onFocusChanged { focused = it.isFocused }
            .then(if (focused) Modifier.border(2.dp, colors.primary, RoundedCornerShape(8.dp)) else Modifier)
            .combinedClickable(onLongClick = onLongClick, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val badge = if (compact) 24.dp else 28.dp
        Spacer(Modifier.width(if (compact) 10.dp else 16.dp))
        Box(Modifier.size(badge)) {
            FlagBadge(flag, size = badge, fallback = if (profile.isBalancer) LucideIcons.Zap else LucideIcons.Globe)
            if (selected) {
                Icon(
                    LucideIcons.Check, null,
                    Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp).size(16.dp)
                        .background(colors.primary, CircleShape).border(1.dp, rowColor, CircleShape).padding(3.dp),
                    tint = colors.onPrimary,
                )
            }
        }
        Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
        Column(Modifier.weight(1f).padding(vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                name,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 20.sp,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            )
            Text(
                remember(profile) { profile.summary },
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colors.onSurfaceVariant,
            )
        }
        if (pingRequested) ServerPing(ping)
        if (onEdit != null) {
            // The chevron opens the server's config, as in Happ; the row itself selects it.
            IconButton(onClick = onEdit, modifier = Modifier.padding(end = 2.dp).size(40.dp)) {
                Icon(
                    LucideIcons.ChevronRight,
                    stringResource(R.string.server_profile),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            Spacer(Modifier.width(14.dp))
        }
    }
}

private val LocalReducedEffects = staticCompositionLocalOf { false }

@Composable
private fun reducedHomeMotion(): Boolean {
    val reduced by LocalContext.current.app.settings.reduceHomeEffects.state.collectAsStateWithLifecycle()
    val durationScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    return reduced || durationScale?.scaleFactor == 0f || !android.animation.ValueAnimator.areAnimatorsEnabled()
}

@Composable
private fun PingButton(groupId: String, running: Boolean, actions: HomeActions) {
    var started by remember(groupId) { mutableStateOf<Int?>(null) }
    var finished by remember(groupId) { mutableStateOf(false) }
    LaunchedEffect(groupId, running) {
        val cancellations = actions.pingCancellationCount(groupId)
        if (running) {
            started = cancellations
            finished = false
        } else {
            finished = started == cancellations
            started = null
            if (finished) {
                kotlinx.coroutines.delay(1600)
                finished = false
            }
        }
    }
    IconButton(
        onClick = { if (running) actions.onCancelPing(groupId) else actions.onPing(groupId) },
    ) {
        RefreshMorph(
            refreshing = running,
            updated = finished,
            color = MaterialTheme.colorScheme.onSurface,
            idleIcon = LucideIcons.Gauge,
            label = stringResource(if (running) R.string.cancel_ping else R.string.test_ping),
        )
    }
}

@Composable
private fun RefreshMorph(
    refreshing: Boolean,
    updated: Boolean,
    color: Color,
    idleIcon: ImageVector = LucideIcons.Refresh,
    label: String = stringResource(R.string.refresh_subscription),
) {
    val rotation = remember { Animatable(0f) }
    val reduced = LocalReducedEffects.current
    LaunchedEffect(refreshing, reduced) {
        if (reduced) rotation.snapTo(0f)
        else if (refreshing) {
            // A disabled system animator must never turn this into a tight loop.
            while (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                rotation.animateTo(360f, tween(((360f - rotation.value) * 2.5f).roundToInt().coerceAtLeast(1), easing = LinearEasing))
                rotation.snapTo(0f)
            }
        } else {
            // Finish the turn smoothly instead of snapping back.
            if (rotation.value != 0f) rotation.animateTo(360f, tween(200, easing = FastOutSlowInEasing))
            rotation.snapTo(0f)
        }
    }
    val tint by animateColorAsState(
        if (updated && !refreshing) LocalPingColors.current.good else color, label = "refreshTint",
    )
    val icon = when {
        refreshing -> LucideIcons.LoaderCircle
        updated -> LucideIcons.Check
        else -> idleIcon
    }
    if (reduced) Icon(icon, label, Modifier.size(21.dp), tint = tint)
    else MorphIcon(icon, label, size = 21.dp, tint = tint,
        modifier = Modifier.graphicsLayer { rotationZ = rotation.value })
}

/** Use one dependency per visible server. Other results in a batch leave this row unchanged. */
@Composable
private fun pingFor(pings: androidx.compose.runtime.State<Map<String, Long?>>, id: String) = remember(pings, id) {
    androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
        val values = pings.value
        values[id] to values.containsKey(id)
    }
}

@Composable
private fun ServerPing(ping: Long?) {
    val reduced = LocalReducedEffects.current
    val iconOnly = LocalPingAsIcon.current
    val label = when (ping) {
        null -> stringResource(R.string.ping_pending)
        Pinger.FAILED -> stringResource(R.string.ping_unavailable)
        else -> stringResource(R.string.ping_ms, ping)
    }
    // Reserve the monospace slot without laying out two transparent Text nodes per row.
    val slot = if (iconOnly) 26.dp else with(LocalDensity.current) {
        val characters = maxOf(stringResource(R.string.ping_ms, 99999).length, stringResource(R.string.ping_unavailable).length)
        (12.sp.toDp() * (0.61f * characters) + 12.dp).coerceAtLeast(26.dp)
    }
    Box(
        Modifier.padding(start = 4.dp).widthIn(min = slot).heightIn(min = 26.dp)
            .clearAndSetSemantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (ping == null) {
            if (reduced) Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else OrbMorph(active = true, icon = null, size = 26.dp, dots = 48, dotScale = 2.4f)
        } else {
            PingLabel(ping, label)
        }
    }
}

@Composable
private fun PingLabel(ping: Long, label: String) {
    val colors = MaterialTheme.colorScheme
    val pingColors = LocalPingColors.current
    val dot = when {
        ping == Pinger.FAILED -> pingColors.bad
        LocalPingByAvailability.current -> pingColors.good
        ping < 300 -> pingColors.good
        ping < 800 -> pingColors.medium
        else -> pingColors.bad
    }
    if (LocalPingAsIcon.current) {
        if (ping == Pinger.FAILED) Icon(LucideIcons.X, null, Modifier.size(16.dp), tint = dot)
        else Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        return
    }
    PingText(
        label,
        color = if (ping == Pinger.FAILED) dot else colors.onSurface,
        background = dot.copy(alpha = 0.15f),
    )
}

@Composable
private fun PingText(text: String, color: Color, background: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        // "876 ms" stays in this order in right-to-left languages too.
        style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
        fontFamily = MonoFamily,
        maxLines = 1,
        lineHeight = 18.sp,
        fontSize = 12.sp,
        color = color,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
