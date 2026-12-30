package com.limcore.vpn

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.service.quicksettings.TileService
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.ErrorReports
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.RoutingStore
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionLinks
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.data.UpdateState
import com.limcore.vpn.parser.ShareLinkEncoder
import com.limcore.vpn.ui.AppAddAction
import com.limcore.vpn.ui.AppFrame
import com.limcore.vpn.ui.ClockDialog
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.CrashReportDialog
import com.limcore.vpn.ui.GroupAction
import com.limcore.vpn.ui.GroupActionsSheet
import com.limcore.vpn.ui.GroupPickerSheet
import com.limcore.vpn.ui.HomeActions
import com.limcore.vpn.ui.HomeScreen
import com.limcore.vpn.ui.HomeViewModel
import com.limcore.vpn.ui.LocalWideAppLayout
import com.limcore.vpn.ui.ManualServerScreen
import com.limcore.vpn.ui.NavigationMotion
import com.limcore.vpn.ui.QrCodec
import com.limcore.vpn.ui.QrDialog
import com.limcore.vpn.ui.ReceiveFromPhoneDialog
import com.limcore.vpn.ui.ScannerScreen
import com.limcore.vpn.ui.SendLogsDialog
import com.limcore.vpn.ui.ServerAction
import com.limcore.vpn.ui.ServerActionsSheet
import com.limcore.vpn.ui.ServerEditorScreen
import com.limcore.vpn.ui.ServerGroup
import com.limcore.vpn.ui.SubscriptionEditSheet
import com.limcore.vpn.ui.TextInputDialog
import com.limcore.vpn.ui.UpdateDialog
import com.limcore.vpn.ui.displayName
import com.limcore.vpn.ui.mainSection
import com.limcore.vpn.ui.navigationMotion
import com.limcore.vpn.ui.serverGroups
import com.limcore.vpn.ui.settings.AboutScreen
import com.limcore.vpn.ui.settings.AppInfo
import com.limcore.vpn.ui.settings.AppTrafficScreen
import com.limcore.vpn.ui.settings.ColorsScreen
import com.limcore.vpn.ui.settings.FaqScreen
import com.limcore.vpn.ui.settings.GeoErrorDialog
import com.limcore.vpn.ui.settings.InboundsScreen
import com.limcore.vpn.ui.settings.InterfaceSettingsScreen
import com.limcore.vpn.ui.settings.LanguageScreen
import com.limcore.vpn.ui.settings.MemeSettingsScreen
import com.limcore.vpn.ui.settings.PerAppScreen
import com.limcore.vpn.ui.settings.PingSettingsScreen
import com.limcore.vpn.ui.settings.ResetScreen
import com.limcore.vpn.ui.settings.RoutingDialogs
import com.limcore.vpn.ui.settings.RoutingScreen
import com.limcore.vpn.ui.settings.RoutingUi
import com.limcore.vpn.ui.settings.SettingsRoute
import com.limcore.vpn.ui.settings.SettingsScreen
import com.limcore.vpn.ui.settings.StatisticsScreen
import com.limcore.vpn.ui.settings.SubscriptionDeviceScreen
import com.limcore.vpn.ui.settings.SubscriptionPropertiesScreen
import com.limcore.vpn.ui.settings.SubscriptionSettingsScreen
import com.limcore.vpn.ui.settings.UrlSchemesScreen
import com.limcore.vpn.ui.settings.VpnSettingsScreen
import com.limcore.vpn.ui.settingsRoute
import com.limcore.vpn.ui.sortedByLatency
import com.limcore.vpn.ui.theme.LimCoreTheme
import com.limcore.vpn.ui.theme.colorScheme
import com.limcore.vpn.ui.theme.isDarkTheme
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.LogSnapshot
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.vpn.VpnTileService
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: HomeViewModel by viewModels()

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) LimVpnService.start(this)
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Foreground VPNs can run without notification permission. A refusal is not a veto.
            if (VpnController.statusFlow.value.state == VpnState.DISCONNECTED) requestVpnConsent()
        }

    private enum class Dialog { ADD_SUBSCRIPTION, PASTE_CONFIG, RECEIVE }

    /** Routing imports, their owner/replace questions and the profile to open afterwards. */
    private val routingUi by lazy { RoutingUi(this) { toast(it) } }

    /** Pages opened from the home screen: "server:<id>", "sub-settings:<id>", "sub-routing:<id>". */
    private data class Page(val kind: String, val id: String) {
        override fun toString() = "$kind:$id"

        companion object {
            const val SERVER = "server"
            const val SUB_SETTINGS = "sub-settings"
            const val SUB_ROUTING = "sub-routing"
            const val SUB_DEVICE = "sub-device"
            const val SCANNER = "scanner"
            const val MANUAL = "manual"

            fun parse(value: String?) = value?.let { Page(it.substringBefore(':'), it.substringAfter(':')) }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withAppLanguage())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLanguage = app.settings.language.value
        if (savedInstanceState == null) handleDeepLink(intent)

        setContent {
            val settings = app.settings
            val themeMode by settings.theme.state.collectAsStateWithLifecycle()
            val fontSize by settings.fontSize.state.collectAsStateWithLifecycle()
            val themeColors by settings.themeColors.state.collectAsStateWithLifecycle()
            // System bar icons follow the actual background, which the user may have recolored.
            val dark = colorScheme(themeColors.palette(isDarkTheme(themeMode)), isDarkTheme(themeMode)).background.luminance() < 0.5f
            SideEffect {
                val style = if (dark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(style, style)
            }
            LimCoreTheme(themeMode, fontSize.scale, themeColors) {
                val ready by app.profilesReady.collectAsStateWithLifecycle()
                if (ready) AppContent()
                else androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center,
                ) { androidx.compose.material3.CircularProgressIndicator() }
            }
        }
    }

    private val frames = FrameReport()

    override fun onStop() {
        frames.stop(window)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        frames.start(window)
        // Also when the app comes back from the background, e.g. with the VPN on.
        app.updater.checkOnOpen()
    }

    override fun onResume() {
        super.onResume()
        // An update's install confirmation that couldn't open while the app was minimized.
        app.updater.onResume(this)
    }

    override fun onPause() {
        app.updater.onPause()
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyUp(keyCode, event)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    @Composable
    private fun AppContent() {
        var route by rememberSaveable { mutableStateOf<SettingsRoute?>(null) }
        var pageValue by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingAdd by rememberSaveable { mutableStateOf<AppAddAction?>(null) }
        val page = Page.parse(pageValue)
        val scanRequested by openScanner.collectAsStateWithLifecycle()
        val homeRequested by openHome.collectAsStateWithLifecycle()
        LaunchedEffect(homeRequested) {
            if (homeRequested) {
                openHome.value = false
                route = null
                pageValue = null
            }
        }
        // App updates (checked in onStart and hourly while on screen); the dialog shows over any screen.
        val updateState by app.updater.state.collectAsStateWithLifecycle()
        val updateHidden by app.updater.hidden.collectAsStateWithLifecycle()
        if (!(updateHidden && updateState is UpdateState.Downloading)) {
            UpdateDialog(
                state = updateState,
                onRetry = app.updater::install,
                onClose = app.updater::dismiss,
                onHide = app.updater::hide,
                onReopen = { app.updater.reopenInstaller(this@MainActivity) },
                onCancel = app.updater::cancelInstall,
            )
        }
        // Routing dialogs (owner picker, name, replace, copy) over any screen; an import from a link
        // opens the new profile in Settings → Routing rules.
        RoutingDialogs(routingUi)
        val wireGuardOffer by viewModel.wireGuardOffer.collectAsStateWithLifecycle()
        wireGuardOffer?.let { server ->
            val host = if (':' in server.address) "[${server.address}]" else server.address
            ConfirmDialog(
                title = stringResource(R.string.confirm_wireguard),
                text = "${server.transport}\n$host:${server.port}",
                confirmLabel = R.string.add,
                onConfirm = {
                    viewModel.offerWireGuard(null)
                    viewModel.import(server.json)
                    openHome.value = true
                },
                onDismiss = { viewModel.offerWireGuard(null) },
            )
        }
        LaunchedEffect(routingUi.openRequest) {
            if (routingUi.openRequest != null && routingUi.pagesShown == 0) {
                pageValue = null
                route = SettingsRoute.ROUTING
            }
        }
        GeoErrorHost()
        // A wrong system clock (subscription servers' Date header): once per run, as Happ warns.
        val clockSkew by app.clockSkewMinutes.collectAsStateWithLifecycle()
        val clockWarning by app.settings.clockWarning.state.collectAsStateWithLifecycle()
        var clockShown by rememberSaveable { mutableStateOf(false) }
        if (clockSkew > 0 && clockWarning && !clockShown) {
            ClockDialog(
                minutes = clockSkew,
                onSettings = {
                    clockShown = true
                    runCatching { startActivity(Intent(android.provider.Settings.ACTION_DATE_SETTINGS)) }
                },
                onNever = {
                    clockShown = true
                    app.settings.clockWarning.set(false)
                },
                onDismiss = { clockShown = true },
            )
        }
        // The last run crashed and error reports are set to "Ask".
        val pendingCrash by app.pendingCrash.collectAsStateWithLifecycle()
        val crashScope = rememberCoroutineScope()
        pendingCrash?.let { report ->
            CrashReportDialog(
                onSend = { crashScope.launch(Dispatchers.IO) { app.sendCrash(report) } },
                onAlways = {
                    app.settings.telemetryErrors.set(ErrorReports.ALWAYS)
                    crashScope.launch(Dispatchers.IO) { app.sendCrash(report) }
                },
                onDecline = app::declineCrash,
            )
        }
        val report by viewModel.report.collectAsStateWithLifecycle()
        report?.let { state ->
            SendLogsDialog(
                state = state,
                onCopy = { code ->
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LimCore", code))
                    toast(getString(R.string.copied))
                },
                onDismiss = viewModel::closeReport,
            )
        }

        // A subscription whose TLS failed: offered again without the certificate check, as Happ does.
        val insecureOffer by viewModel.insecureOffer.collectAsStateWithLifecycle()
        if (insecureOffer != null) {
            ConfirmDialog(
                title = stringResource(R.string.insecure_retry_title),
                text = stringResource(R.string.insecure_retry_text),
                confirmLabel = R.string.insecure_retry,
                onConfirm = viewModel::retryInsecure,
                onDismiss = viewModel::dismissInsecure,
            )
        }
        // B4: a subscription link that asks for a full reset; nothing is wiped without this answer.
        val resetOffer by viewModel.resetOffer.collectAsStateWithLifecycle()
        if (resetOffer != null) {
            ConfirmDialog(
                title = stringResource(R.string.subscription_reset_title),
                text = stringResource(R.string.subscription_reset_text),
                confirmLabel = R.string.subscription_reset_confirm,
                onConfirm = viewModel::resetAndAdd,
                onDismiss = viewModel::dismissReset,
            )
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            // Only while started: the system's install confirmation can't open from the background.
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(UPDATE_CHECK_INTERVAL_MS)
                    app.updater.checkOnOpen()
                }
            }
        }
        // Once per start: the current list of Russian apps, then the per-app default for them.
        LaunchedEffect(Unit) {
            app.russianApps.refresh()
            app.russianApps.applyDefaults()
        }
        // The promo cards (promo.json in the LimCore-Promo repository): on every return to the app
        // and every 15 minutes while it's open, so a changed card shows without restarting LimCore.
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    app.promo.refreshIfStale(PROMO_REFRESH_INTERVAL_MS)
                    delay(PROMO_REFRESH_INTERVAL_MS)
                }
            }
        }
        val updateFailed = stringResource(R.string.update_check_failed)
        val updateLatest = stringResource(R.string.update_latest)
        LaunchedEffect(updateState) {
            val state = updateState
            if (state is UpdateState.Failed && state.manifest == null) {
                toast(updateFailed.format(state.message))
                app.updater.dismiss()
            }
            if (state == UpdateState.UpToDate) {
                toast(updateLatest)
                app.updater.dismiss()
            }
        }
        LaunchedEffect(scanRequested) {
            if (scanRequested) {
                openScanner.value = false
                route = null
                pageValue = Page(Page.SCANNER, "").toString()
            }
        }
        // Changes outside the settings (server JSON, subscription routing, geo files) restart a
        // running connection; options from AppSettings.connectionOptions do it on their own.
        val reconnectIfRunning = { VpnController.reconnect() }

        BackHandler(enabled = route != null || page != null) {
            when {
                page != null -> pageValue = null
                else -> route = if (route == SettingsRoute.MAIN || route == SettingsRoute.APP_TRAFFIC) null else SettingsRoute.MAIN
            }
        }
        // Screens on the way to the current one (home, settings, a section) keep their
        // state, e.g. the scroll position, while a deeper screen is open; one left by going
        // back is forgotten, so it opens from the top next time.
        val screens = rememberSaveableStateHolder()
        val screenKey = "$route|$pageValue"
        val visited = remember { mutableMapOf<String, Int>() }
        LaunchedEffect(screenKey) {
            val depth = depth(route to pageValue)
            visited.entries.removeAll { (key, d) ->
                (key != screenKey && d >= depth).also { if (it) screens.removeState(key) }
            }
            visited[screenKey] = depth
        }
        AppFrame(
            section = mainSection(route),
            onSelect = { section -> route = section.settingsRoute(); pageValue = null },
            onAdd = { action -> route = null; pageValue = null; pendingAdd = action },
        ) {
            val wide = LocalWideAppLayout.current
            val useRailTransitions = wide && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            AnimatedContent(
                targetState = route to pageValue,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    val motion = navigationMotion(mainSection(initialState.first), mainSection(targetState.first),
                        depth(initialState), depth(targetState), useRailTransitions)
                    val enter = when (motion) {
                        NavigationMotion.UP -> slideInVertically(tween(280)) { it }
                        NavigationMotion.DOWN -> slideInVertically(tween(280)) { -it }
                        NavigationMotion.FORWARD -> slideInHorizontally(tween(280)) { it / 4 }
                        NavigationMotion.BACKWARD -> slideInHorizontally(tween(280)) { -it / 4 }
                    } + fadeIn(tween(280))
                    val exit = when (motion) {
                        NavigationMotion.UP -> slideOutVertically(tween(280)) { -it }
                        NavigationMotion.DOWN -> slideOutVertically(tween(280)) { it }
                        NavigationMotion.FORWARD -> slideOutHorizontally(tween(280)) { -it / 8 }
                        NavigationMotion.BACKWARD -> slideOutHorizontally(tween(280)) { it / 8 }
                    } + fadeOut(tween(200))
                    enter togetherWith exit
                },
                label = "screen",
            ) { (shownRoute, shownPage) ->
                screens.SaveableStateProvider("$shownRoute|$shownPage") {
                    val screen: @Composable () -> Unit = {
                        Screen(shownRoute, Page.parse(shownPage), { route = it }, { pageValue = it },
                            reconnectIfRunning, pendingAdd, { pendingAdd = null })
                    }
                    if (wide && (shownRoute != null || shownPage != null)) {
                        Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow) { screen() }
                    } else {
                        screen()
                    }
                }
            }
        }
    }

    private fun depth(screen: Pair<SettingsRoute?, String?>) = when {
        screen.first == null -> if (screen.second == null) 0 else 1
        screen.first == SettingsRoute.MAIN -> 1
        else -> 2
    }

    @Composable
    private fun Screen(
        route: SettingsRoute?,
        page: Page?,
        setRoute: (SettingsRoute?) -> Unit,
        setPage: (String?) -> Unit,
        reconnectIfRunning: () -> Unit,
        pendingAdd: AppAddAction?,
        onAddHandled: () -> Unit,
    ) {
        if (page != null && route == null) {
            HomePage(page, onBack = { setPage(null) }, reconnectIfRunning)
            return
        }
        when (val current = route) {
            null -> HomeContent(onOpenRoute = { setRoute(it) }, onOpenPage = { setPage(it.toString()) }, pendingAdd = pendingAdd, onAddHandled = onAddHandled)
            SettingsRoute.MAIN -> SettingsScreen(
                settings = app.settings,
                appVersion = BuildConfig.VERSION_NAME,
                onSendReport = { viewModel.sendReport(::logsForDeveloper) }.takeIf { app.telemetry.enabled },
                onOpen = { setRoute(it) },
                onBack = { setRoute(null) },
                onSettingsChanged = {
                    reconnectIfRunning()
                    recreateIfLanguageChanged()
                },
            )
            SettingsRoute.APP_TRAFFIC -> AppTrafficScreen(app.settings, onBack = { setRoute(null) })
            else -> SettingsSubScreen(current, onBack = { setRoute(SettingsRoute.MAIN) }, reconnectIfRunning)
        }
    }

    @Composable
    private fun SettingsSubScreen(route: SettingsRoute, onBack: () -> Unit, reconnectIfRunning: () -> Unit) {
        val settings = app.settings
        when (route) {
            SettingsRoute.LANGUAGE -> LanguageScreen(settings, onBack) { recreate() }
            SettingsRoute.INTERFACE -> InterfaceSettingsScreen(settings, onBack)
            SettingsRoute.MEME -> MemeSettingsScreen(settings, onBack) { VpnTileService.refresh(this) }
            SettingsRoute.COLORS -> ColorsScreen(settings, onBack) { toast(it) }
            SettingsRoute.PER_APP -> PerAppScreen(settings, app.russianApps, onBack, reconnectIfRunning) { toast(it) }
            SettingsRoute.PING -> PingSettingsScreen(settings, onBack)
            SettingsRoute.PRESETS -> com.limcore.vpn.ui.settings.PresetsScreen(onBack) { toast(it) }
            SettingsRoute.VPN -> VpnSettingsScreen(settings, onBack, reconnectIfRunning) { toast(it) }
            SettingsRoute.INBOUNDS -> InboundsScreen(settings, onBack, reconnectIfRunning) { toast(it) }
            SettingsRoute.ROUTING -> RoutingScreen(routingUi, null, onBack)
            SettingsRoute.SUBSCRIPTIONS -> SubscriptionSettingsScreen(settings, onBack) { toast(it) }
            SettingsRoute.STATISTICS -> StatisticsScreen(app.stats, onBack)
            SettingsRoute.FAQ -> FaqScreen(onBack)
            SettingsRoute.RESET -> ResetScreen(
                onBack = onBack,
                onResetSettings = {
                    settings.reset()
                    reconnectIfRunning()
                    recreateIfLanguageChanged()
                },
                onFullReset = {
                    // Deletes every file and preference of the app, then Android closes it.
                    LimVpnService.stop(this)
                    getSystemService(android.app.ActivityManager::class.java).clearApplicationUserData()
                },
            )
            SettingsRoute.URL_SCHEMES -> UrlSchemesScreen(onBack)
            SettingsRoute.ABOUT -> AboutScreen(
                remember { appInfo() }, app.settings, app.updater.state.collectAsStateWithLifecycle().value,
                app.updater::checkNow, app.updater::changeChannel, onBack,
            )
            SettingsRoute.MAIN, SettingsRoute.APP_TRAFFIC -> Unit
        }
    }

    @Composable
    private fun HomePage(page: Page, onBack: () -> Unit, reconnectIfRunning: () -> Unit) {
        val data by viewModel.data.collectAsStateWithLifecycle()
        when (page.kind) {
            Page.SCANNER -> ScannerScreen(
                onBack = onBack,
                onResult = { text ->
                    onBack()
                    handleText(text)
                },
                onMessage = { toast(it) },
            )
            Page.MANUAL -> ManualServerScreen(
                onBack = onBack,
                onSave = viewModel::addManualServer,
                onMessage = { toast(it) },
            )
            Page.SERVER -> {
                val profile = data.profiles.firstOrNull { it.id == page.id } ?: return LaunchedEffect(Unit) { onBack() }
                ServerEditorScreen(
                    profile = profile,
                    onBack = onBack,
                    onSave = { name, json ->
                        viewModel.saveProfile(profile.id, name, json).also { error ->
                            if (error == null && profile.id == data.selectedProfileId) reconnectIfRunning()
                        }
                    },
                    onMessage = { toast(it) },
                )
            }
            Page.SUB_SETTINGS -> {
                val subscription = data.subscriptions.firstOrNull { it.id == page.id } ?: return LaunchedEffect(Unit) { onBack() }
                SubscriptionPropertiesScreen(subscription, app.settings.subscriptionSendHwid.value, onBack) { change ->
                    viewModel.updateSubscription(subscription.id, change)
                    SubscriptionUpdater.schedule(this)
                }
            }
            Page.SUB_DEVICE -> {
                val subscription = data.subscriptions.firstOrNull { it.id == page.id } ?: return LaunchedEffect(Unit) { onBack() }
                val base = app.repository.realDevice.overriddenBy(app.options.subscriptionDefaults().device)
                SubscriptionDeviceScreen(subscription, base, onBack) { change -> viewModel.updateSubscription(subscription.id, change) }
            }
            // A subscription's «Маршрутизация», or the server list's for hand-added servers.
            Page.SUB_ROUTING -> {
                if (page.id != RoutingStore.SERVER_LIST && data.subscriptions.none { it.id == page.id }) return LaunchedEffect(Unit) { onBack() }
                RoutingScreen(routingUi, page.id, onBack)
            }
            else -> LaunchedEffect(Unit) { onBack() }
        }
    }

    @Composable
    private fun HomeContent(onOpenRoute: (SettingsRoute) -> Unit, onOpenPage: (Page) -> Unit,
        pendingAdd: AppAddAction?, onAddHandled: () -> Unit) {
        val data by viewModel.data.collectAsStateWithLifecycle()
        val status by viewModel.status.collectAsStateWithLifecycle()
        val pings = viewModel.pings.collectAsStateWithLifecycle()
        val collapsed by viewModel.collapsed.collectAsStateWithLifecycle()
        val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
        val justUpdated by viewModel.justUpdated.collectAsStateWithLifecycle()
        val message by viewModel.message.collectAsStateWithLifecycle()
        val pingResult by app.settings.pingResultChoice.state.collectAsStateWithLifecycle()
        val pingColor by app.settings.pingColorChoice.state.collectAsStateWithLifecycle()
        val speedOnHome by app.settings.speedOnHome.state.collectAsStateWithLifecycle()
        val advanced by app.settings.advancedSettings.state.collectAsStateWithLifecycle()
        val swipeRight by app.settings.swipeRight.state.collectAsStateWithLifecycle()
        val swipeLeft by app.settings.swipeLeft.state.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }
        var dialog by rememberSaveable { mutableStateOf<Dialog?>(null) }
        var groupToDelete by remember { mutableStateOf<ServerGroup?>(null) }
        var menuGroupId by rememberSaveable { mutableStateOf<String?>(null) }
        var editSubscriptionId by rememberSaveable { mutableStateOf<String?>(null) }
        var serverMenuId by rememberSaveable { mutableStateOf<String?>(null) }
        var qrProfileId by rememberSaveable { mutableStateOf<String?>(null) }
        var profileToDelete by remember { mutableStateOf<Profile?>(null) }
        // Config group name dialog: "" for a new group, otherwise the id of the group being renamed.
        var groupNameFor by rememberSaveable { mutableStateOf<String?>(null) }
        var moveProfileId by rememberSaveable { mutableStateOf<String?>(null) }
        // A server waiting for the group being created from the picker.
        var pendingMoveId by rememberSaveable { mutableStateOf<String?>(null) }

        LaunchedEffect(pendingAdd) {
            when (pendingAdd) {
                AppAddAction.SUBSCRIPTION -> dialog = Dialog.ADD_SUBSCRIPTION
                AppAddAction.CLIPBOARD -> importClipboard()
                AppAddAction.QR -> onOpenPage(Page(Page.SCANNER, ""))
                AppAddAction.MANUAL -> onOpenPage(Page(Page.MANUAL, ""))
                AppAddAction.CONFIG -> dialog = Dialog.PASTE_CONFIG
                AppAddAction.FILE -> openFile.launch(arrayOf("*/*"))
                AppAddAction.RECEIVE -> dialog = Dialog.RECEIVE
                AppAddAction.GROUP -> groupNameFor = ""
                null -> Unit
            }
            if (pendingAdd != null) onAddHandled()
        }

        val connectRequest by viewModel.connectRequest.collectAsStateWithLifecycle()
        LaunchedEffect(connectRequest) {
            if (connectRequest) {
                viewModel.consumeConnectRequest()
                if (VpnController.statusFlow.value.state == VpnState.DISCONNECTED) connect()
            }
        }

        val shownMessage = message ?: status.error
        LaunchedEffect(shownMessage) {
            if (shownMessage != null) {
                snackbar.showSnackbar(shownMessage)
                viewModel.consumeMessage()
            }
        }

        val subscriptionSort by app.settings.subscriptionSort.state.collectAsStateWithLifecycle()
        val subscriptionsCollapse by app.settings.subscriptionsCollapse.state.collectAsStateWithLifecycle()
        // Group once per data change. Ping updates only affect subscriptions sorted by latency.
        val baseGroups = remember(data.subscriptions, data.groups, data.profiles, subscriptionSort) {
            data.serverGroups(subscriptionSort)
        }
        // A refresh replaces the group objects even when only the traffic counters
        // changed. Keep the measured order on the very first frame of that snapshot.
        var groups by remember(baseGroups, subscriptionSort) {
            mutableStateOf(baseGroups.sortedByLatency(subscriptionSort, viewModel.pings.value))
        }
        LaunchedEffect(baseGroups, subscriptionSort) {
            val sortByPing = baseGroups.any { group ->
                group.subscription?.let { (it.sort ?: subscriptionSort) == ServerSort.PING } == true
            }
            if (!sortByPing) return@LaunchedEffect
            snapshotFlow { pings.value }.collectLatest { measurements ->
                groups = withContext(Dispatchers.Default) {
                    baseGroups.sortedByLatency(subscriptionSort, measurements)
                }
            }
        }
        val selected = remember(data.profiles, data.selectedProfileId) {
            data.profiles.firstOrNull { it.id == data.selectedProfileId }
        }

        val promo by app.promo.cards.collectAsStateWithLifecycle()
        HomeScreen(
            status = status,
            promo = promo,
            profiles = data.profiles,
            groups = groups,
            selected = selected,
            pings = pings,
            pingResult = pingResult,
            pingColor = pingColor,
            speedOnHome = speedOnHome,
            swipeRight = swipeRight,
            swipeLeft = swipeLeft,
            collapsible = subscriptionsCollapse,
            collapsed = collapsed,
            refreshing = refreshing,
            justUpdated = justUpdated,
            snackbar = snackbar,
            actions = remember(onOpenPage, onOpenRoute) {
                HomeActions(
                    onToggleVpn = {
                        viewModel.userTookControl()
                        when {
                            VpnController.statusFlow.value.state != VpnState.DISCONNECTED -> LimVpnService.stop(this)
                            viewModel.data.value.profiles.isEmpty() -> dialog = Dialog.ADD_SUBSCRIPTION
                            else -> connect()
                        }
                    },
                    onSelect = viewModel::select,
                    onToggleGroup = viewModel::toggleCollapsed,
                    onSetAllCollapsed = viewModel::setAllCollapsed,
                    onRefresh = viewModel::refresh,
                    onPing = viewModel::pingGroup,
                    onCancelPing = viewModel::cancelPing,
                    pingCancellationCount = viewModel::pingCancellationCount,
                    onGroupMenu = { menuGroupId = it.id },
                    onEditProfile = { onOpenPage(Page(Page.SERVER, it.id)) },
                    onAddSubscription = { dialog = Dialog.ADD_SUBSCRIPTION },
                    onPasteClipboard = ::importClipboard,
                    onManualInput = { onOpenPage(Page(Page.MANUAL, "")) },
                    onCreateGroup = { groupNameFor = "" },
                    onReceiveFromPhone = { dialog = Dialog.RECEIVE },
                    onPasteConfig = { dialog = Dialog.PASTE_CONFIG },
                    onScanQr = { onOpenPage(Page(Page.SCANNER, "")) },
                    onImportFile = { openFile.launch(arrayOf("*/*")) },
                    onServerMenu = { serverMenuId = it.id },
                    onPingProfile = viewModel::pingProfile,
                    onDeleteProfile = { profileToDelete = it },
                    onOpenSettings = { onOpenRoute(SettingsRoute.MAIN) },
                    onOpenStatistics = { onOpenRoute(SettingsRoute.STATISTICS) },
                    onOpenAppTraffic = { onOpenRoute(SettingsRoute.APP_TRAFFIC) },
                    onOpenAbout = { onOpenRoute(SettingsRoute.ABOUT) },
                )
            },
        )

        when (dialog) {
            Dialog.ADD_SUBSCRIPTION -> SubscriptionEditSheet(
                initial = null,
                initialUrl = remember {
                    clipboardText()?.trim()?.let(SubscriptionLinks::decoded)?.takeIf(SubscriptionLinks::validAddress).orEmpty()
                },
                onSave = { url, options ->
                    dialog = null
                    viewModel.addSubscription(url, options)
                },
                onDismiss = { dialog = null },
            )
            Dialog.PASTE_CONFIG -> TextInputDialog(
                title = R.string.paste_config,
                label = R.string.manual_input_hint,
                multiline = true,
                onConfirm = {
                    dialog = null
                    viewModel.import(it)
                },
                onDismiss = { dialog = null },
            )
            Dialog.RECEIVE -> ReceiveFromPhoneDialog(
                onText = {
                    dialog = null
                    handleText(it)
                },
                onDismiss = { dialog = null },
            )
            null -> Unit
        }

        groups.firstOrNull { it.id == menuGroupId }?.let { group ->
            GroupActionsSheet(
                group = group,
                pinging = group.profiles.any { it.id in pings.value && pings.value[it.id] == null },
                advanced = advanced,
                onAction = { action ->
                    menuGroupId = null
                    when (action) {
                        GroupAction.ROUTING -> onOpenPage(Page(Page.SUB_ROUTING, group.subscription?.id ?: RoutingStore.SERVER_LIST))
                        GroupAction.UPDATE -> viewModel.refresh(group.id)
                        GroupAction.PING -> viewModel.pingGroup(group.id)
                        GroupAction.CANCEL_PING -> viewModel.cancelPing(group.id)
                        GroupAction.SETTINGS -> onOpenPage(Page(Page.SUB_SETTINGS, group.id))
                        GroupAction.DEVICE -> onOpenPage(Page(Page.SUB_DEVICE, group.id))
                        GroupAction.EDIT -> if (group.configGroup != null) groupNameFor = group.id else editSubscriptionId = group.id
                        GroupAction.PIN -> viewModel.togglePin(group.id)
                        GroupAction.DELETE -> groupToDelete = group
                    }
                },
                onDismiss = { menuGroupId = null },
            )
        }

        data.subscriptions.firstOrNull { it.id == editSubscriptionId }?.let { subscription ->
            SubscriptionEditSheet(
                initial = subscription,
                onSave = { url, options ->
                    editSubscriptionId = null
                    val urlChanged = url != subscription.url
                    viewModel.updateSubscription(subscription.id) { options.copy(url = url) }
                    if (urlChanged) viewModel.refresh(subscription.id)
                },
                onDismiss = { editSubscriptionId = null },
            )
        }

        serverMenuId?.let { id -> data.profiles.firstOrNull { it.id == id } }?.let { profile ->
            ServerActionsSheet(
                profile = profile,
                canDelete = profile.subscriptionId == null,
                onAction = { action ->
                    serverMenuId = null
                    when (action) {
                        ServerAction.COPY_URL -> profile.outbound?.let { copyToClipboard(ShareLinkEncoder.encode(profile.name, it)) }
                        ServerAction.COPY_JSON -> copyToClipboard(XrayConfigBuilder.editableJson(profile))
                        ServerAction.QR -> qrProfileId = profile.id
                        ServerAction.EDIT -> onOpenPage(Page(Page.SERVER, profile.id))
                        ServerAction.MOVE -> moveProfileId = profile.id
                        ServerAction.DELETE -> profileToDelete = profile
                    }
                },
                onDismiss = { serverMenuId = null },
            )
        }

        qrProfileId?.let { id -> data.profiles.firstOrNull { it.id == id } }?.let { profile ->
            // A link fits a QR code; a JSON config only when it's small (balancers usually aren't).
            val payload = remember(profile) {
                profile.outbound?.let { ShareLinkEncoder.encode(profile.name, it) }
                    ?: profile.xrayJson?.takeIf { it.length <= QrCodec.MAX_LENGTH }?.let {
                        runCatching { XrayConfigBuilder.shareJson(profile) }.getOrNull()
                    }
                    ?: ""
            }
            QrDialog(profile.name, payload, onDismiss = { qrProfileId = null })
        }

        profileToDelete?.let { profile ->
            ConfirmDialog(
                title = stringResource(R.string.delete_server_confirm, profile.name),
                onConfirm = {
                    profileToDelete = null
                    viewModel.deleteProfile(profile.id)
                },
                onDismiss = { profileToDelete = null },
            )
        }

        groupToDelete?.let { group ->
            ConfirmDialog(
                title = stringResource(
                    R.string.delete_group_confirm,
                    group.displayName(),
                ),
                onConfirm = {
                    groupToDelete = null
                    if (group.subscription != null) {
                        viewModel.deleteSubscription(group.id)
                    } else if (group.configGroup != null) {
                        viewModel.deleteGroup(group.id)
                    } else {
                        viewModel.deleteProfiles(group.profiles)
                    }
                },
                onDismiss = { groupToDelete = null },
            )
        }

        moveProfileId?.let { id -> data.profiles.firstOrNull { it.id == id } }?.let { profile ->
            GroupPickerSheet(
                groups = data.groups,
                current = profile.groupId?.takeIf { id -> data.groups.any { it.id == id } },
                onPick = { groupId ->
                    moveProfileId = null
                    viewModel.moveToGroup(profile.id, groupId)
                },
                onCreate = {
                    pendingMoveId = profile.id
                    moveProfileId = null
                    groupNameFor = ""
                },
                onDismiss = { moveProfileId = null },
            )
        }

        groupNameFor?.let { target ->
            val renaming = data.groups.firstOrNull { it.id == target }
            TextInputDialog(
                title = if (renaming != null) R.string.rename else R.string.create_group,
                label = R.string.group_name,
                multiline = false,
                initial = renaming?.name.orEmpty(),
                confirmLabel = R.string.save,
                onConfirm = { name ->
                    groupNameFor = null
                    val moving = pendingMoveId
                    pendingMoveId = null
                    if (name.isBlank()) return@TextInputDialog
                    if (renaming != null) {
                        viewModel.renameGroup(renaming.id, name)
                    } else {
                        val group = viewModel.createGroup(name)
                        moving?.let { viewModel.moveToGroup(it, group.id) }
                    }
                },
                onDismiss = {
                    groupNameFor = null
                    pendingMoveId = null
                },
            )
        }
    }

    /**
     * The geo error dialog of a connection Xray refused over its routing profile's files (spec 3.6);
     * «Запустить» connects without the profile and says how that went.
     */
    @Composable
    private fun GeoErrorHost() {
        val failure by VpnController.geoFailure.collectAsStateWithLifecycle()
        val status by VpnController.statusFlow.collectAsStateWithLifecycle()
        var withoutRouting by rememberSaveable { mutableStateOf(false) }
        val connectedWithout = stringResource(R.string.rt_connected_without)
        val failedWithout = stringResource(R.string.rt_failed_without)
        LaunchedEffect(status.state, status.error) {
            if (!withoutRouting) return@LaunchedEffect
            if (status.state == VpnState.CONNECTED) {
                withoutRouting = false
                toast(connectedWithout)
            } else if (status.state == VpnState.DISCONNECTED && status.error != null) {
                withoutRouting = false
                toast(failedWithout)
            }
        }
        failure?.let { geo ->
            GeoErrorDialog(
                failure = geo,
                onUpdate = { app.routing.download(geo.ownerId, geo.profileName) },
                onStartWithout = {
                    VpnController.geoFailure.value = null
                    app.options.withoutRouting = true
                    withoutRouting = true
                    VpnController.clearError()
                    connect()
                },
                onDismiss = { VpnController.geoFailure.value = null },
            )
        }
    }

    /** Links forwarded by [DeepLinkActivity] (and launcher intents carrying one). */
    private fun handleDeepLink(intent: Intent?) {
        if (intent == null) return
        if (intent.action == TileService.ACTION_QS_TILE_PREFERENCES) {
            openHome.value = true
            return
        }
        val profile = intent.getStringExtra(EXTRA_WIREGUARD)
        if (profile != null) intent.removeExtra(EXTRA_WIREGUARD)
        val link = profile ?: intent.dataString ?: return
        val file = intent.data?.takeIf { it.scheme == "content" }
        if (file != null) {
            if (intent.action != Intent.ACTION_VIEW || file.lastPathSegment?.endsWith(".conf", true) != true) return
            if (file.authority?.substringAfterLast('@') == "$packageName.reports") return
        }
        lifecycleScope.launch {
            app.profilesReady.first { it }
            if (file != null || profile != null || isWireGuardLink(link)) {
                val text = if (file != null) readImportText(file, ::toast) ?: return@launch else link
                val server = withContext(Dispatchers.Default) { externalWireGuard(text, fromFile = file != null) }
                if (server != null) viewModel.offerWireGuard(server)
                else toast(getString(R.string.import_wireguard_error))
            } else {
                handleText(link)
            }
        }
    }

    /** A deep link, a subscription URL, share links or JSON — from a link, QR code, file or paste. */
    private fun handleText(text: String) {
        when (val link = DeepLink.parse(text)) {
            null -> viewModel.import(text)
            is DeepLink.Add -> viewModel.import(link.payload)
            // The owner picker asks where to put it; routing/off turns off the connection's owner.
            is DeepLink.AddRouting -> routingUi.importText(link.link, null)
            is DeepLink.Vpn -> {
                viewModel.userTookControl()
                val disconnected = VpnController.statusFlow.value.state == VpnState.DISCONNECTED
                when (link.action) {
                    DeepLink.VpnAction.CONNECT -> if (disconnected) connect()
                    DeepLink.VpnAction.DISCONNECT -> LimVpnService.stop(this)
                    DeepLink.VpnAction.TOGGLE -> if (disconnected) connect() else LimVpnService.stop(this)
                }
            }
            DeepLink.Open -> Unit
            DeepLink.RoutingOff -> routingUi.importText("happ://routing/off", null)
            DeepLink.Scan -> openScanner.value = true
            is DeepLink.Close -> finish()
            DeepLink.Encrypted -> toast(getString(R.string.encrypted_link))
        }
    }

    /** Set by the scanner shortcut; the UI opens the scanner page. */
    private val openScanner = MutableStateFlow(false)

    /** Back to the server list (long press on the Quick Settings tile). */
    private val openHome = MutableStateFlow(false)

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            readImportText(uri, ::toast)?.let(::handleText)
        }
    }

    private lateinit var appliedLanguage: AppLanguage

    /** A settings reset can change the language; activity resources need recreating then. */
    private fun recreateIfLanguageChanged() {
        val language = app.settings.language.value
        if (language != appliedLanguage) {
            appliedLanguage = language
            recreate()
        }
    }

    private fun logsForDeveloper(): Map<String, String> = buildMap {
        put("summary", buildString {
            append("LimCore ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Xray ")
            append(runCatching { libcore.Libcore.xrayVersion() }.getOrDefault("?"))
            append("\nAndroid ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n")
            append("mode ${if (app.proxyMode) "proxy" else if (app.settings.xrayTun.value) "xray-tun" else "vpn"}, log level ${app.settings.coreLogLevel.value}\n")
            val data = app.repository.data.value
            appendLine(frames.summary(data.profiles.size, data.subscriptions.size))
            appendLine("state=" + viewModel.status.value.state + " pingPending=" + viewModel.pings.value.values.count { it == null })
        })
        putAll(LogSnapshot.report(mapOf(
            "app.log" to AppLog.appLog, "xray-error.log" to AppLog.xrayErrorLog,
            "hev.log" to AppLog.hevLog, "xray-access.log" to AppLog.xrayAccessLog,
            "crash.log" to CrashReporter.file(this@MainActivity),
        )))
    }

    private fun appInfo() = AppInfo(
        xrayVersion = runCatching { libcore.Libcore.xrayVersion() }.getOrDefault("?"),
        device = app.repository.realDevice,
    )

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun connect() {
        if (app.repository.data.value.profiles.isEmpty()) {
            viewModel.showMessage(getString(R.string.empty_hint))
            return
        }
        // Ask in context, once, and never again just for rotating or switching languages.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("notification_prompted", false)) {
            getPreferences(MODE_PRIVATE).edit { putBoolean("notification_prompted", true) }
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else requestVpnConsent()
    }

    private fun requestVpnConsent() {
        val consent = if (needsVpnConsent()) VpnService.prepare(this) else null
        if (consent != null) vpnPermission.launch(consent) else LimVpnService.start(this)
    }

    private fun clipboardText(): String? {
        val clipboard = getSystemService(ClipboardManager::class.java)
        return clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
    }

    private fun copyToClipboard(text: String) {
        val clip = ClipData.newPlainText("LimCore", text)
        // Server JSON and links may carry keys. Hide them from Android's clipboard preview.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast(getString(R.string.copied))
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun importClipboard() {
        val text = clipboardText()
        if (text.isNullOrBlank()) {
            viewModel.showMessage(getString(R.string.clipboard_empty))
        } else {
            viewModel.import(text)
        }
    }
}

/** How often an open app looks for a new version, as the Windows app does. */
private const val UPDATE_CHECK_INTERVAL_MS = 60 * 60 * 1000L
private const val PROMO_REFRESH_INTERVAL_MS = 15 * 60 * 1000L

/**
 * The call and camera keys nothing handles go to the system's fallback handler, which on Android 12
 * broadcasts CLOSE_SYSTEM_DIALOGS from the app and crashes it with a SecurityException (seen with a
 * keyboard/emulator CALL key). A VPN app has no use for them: handled here, they never get there.
 */
fun isCallKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_CALL || keyCode == KeyEvent.KEYCODE_CAMERA
