package com.limcore.vpn

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.PingResult
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.HomeActions
import com.limcore.vpn.ui.HomeScreen
import com.limcore.vpn.ui.HomeViewModel
import com.limcore.vpn.ui.ServerGroup
import com.limcore.vpn.ui.TextInputDialog
import com.limcore.vpn.ui.settings.AboutScreen
import com.limcore.vpn.ui.settings.AppInfo
import com.limcore.vpn.ui.settings.FaqScreen
import com.limcore.vpn.ui.settings.StatisticsScreen
import com.limcore.vpn.ui.settings.InboundsScreen
import com.limcore.vpn.ui.settings.InterfaceSettingsScreen
import com.limcore.vpn.ui.settings.LanguageScreen
import com.limcore.vpn.ui.settings.LogsScreen
import com.limcore.vpn.ui.settings.PerAppScreen
import com.limcore.vpn.ui.settings.PingSettingsScreen
import com.limcore.vpn.ui.settings.RoutingScreen
import com.limcore.vpn.ui.settings.SettingsRoute
import com.limcore.vpn.ui.settings.SettingsScreen
import com.limcore.vpn.ui.settings.SubscriptionSettingsScreen
import com.limcore.vpn.ui.settings.UrlSchemesScreen
import com.limcore.vpn.ui.settings.VpnSettingsScreen
import com.limcore.vpn.ui.theme.LimCoreTheme
import com.limcore.vpn.ui.theme.isDarkTheme
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: HomeViewModel by viewModels()

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) LimVpnService.start(this)
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private enum class Dialog { ADD_SUBSCRIPTION, MANUAL_INPUT }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withAppLanguage())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLanguage = app.settings.language.value
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (savedInstanceState == null) handleDeepLink(intent)

        setContent {
            val settings = app.settings
            val themeMode by settings.theme.state.collectAsStateWithLifecycle()
            val fontSize by settings.fontSize.state.collectAsStateWithLifecycle()
            val dark = isDarkTheme(themeMode)
            SideEffect {
                val style = if (dark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(style, style)
            }
            LimCoreTheme(themeMode, fontSize.scale) { AppContent() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    @Composable
    private fun AppContent() {
        var route by rememberSaveable { mutableStateOf<SettingsRoute?>(null) }
        val status by viewModel.status.collectAsStateWithLifecycle()
        // Settings that change the tunnel apply to a running connection right away.
        val reconnectIfRunning = {
            if (status.state != VpnState.DISCONNECTED) LimVpnService.start(this)
        }

        BackHandler(enabled = route != null) {
            route = if (route == SettingsRoute.MAIN) null else SettingsRoute.MAIN
        }
        when (val current = route) {
            null -> HomeContent(onOpenSettings = { route = SettingsRoute.MAIN })
            SettingsRoute.MAIN -> SettingsScreen(
                settings = app.settings,
                appVersion = BuildConfig.VERSION_NAME,
                onOpen = { route = it },
                onBack = { route = null },
                onSettingsChanged = {
                    reconnectIfRunning()
                    recreateIfLanguageChanged()
                },
            )
            else -> SettingsSubScreen(current, onBack = { route = SettingsRoute.MAIN }, reconnectIfRunning)
        }
    }

    @Composable
    private fun SettingsSubScreen(route: SettingsRoute, onBack: () -> Unit, reconnectIfRunning: () -> Unit) {
        val settings = app.settings
        when (route) {
            SettingsRoute.LANGUAGE -> LanguageScreen(settings, onBack) { recreate() }
            SettingsRoute.INTERFACE -> InterfaceSettingsScreen(settings, onBack)
            SettingsRoute.PER_APP -> PerAppScreen(settings, onBack, reconnectIfRunning) { toast(it) }
            SettingsRoute.PING -> PingSettingsScreen(settings, onBack)
            SettingsRoute.VPN -> VpnSettingsScreen(settings, onBack, reconnectIfRunning) { toast(it) }
            SettingsRoute.INBOUNDS -> InboundsScreen(settings, onBack, reconnectIfRunning) { toast(it) }
            SettingsRoute.ROUTING -> RoutingScreen(settings, onBack, reconnectIfRunning) { toast(it) }
            SettingsRoute.SUBSCRIPTIONS -> SubscriptionSettingsScreen(settings, onBack)
            SettingsRoute.STATISTICS -> StatisticsScreen(app.stats, onBack)
            SettingsRoute.FAQ -> FaqScreen(onBack)
            SettingsRoute.URL_SCHEMES -> UrlSchemesScreen(onBack)
            SettingsRoute.ABOUT -> AboutScreen(remember { appInfo() }, onBack)
            SettingsRoute.LOGS -> {
                var text by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                val reload: () -> Unit = { scope.launch { text = withContext(Dispatchers.IO) { readLogs() } } }
                LaunchedEffect(Unit) { reload() }
                LogsScreen(
                    text = text,
                    onBack = onBack,
                    onRefresh = reload,
                    onCopy = {
                        getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("LimCore logs", text))
                        toast(getString(R.string.copied))
                    },
                    onShare = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                        startActivity(Intent.createChooser(send, getString(R.string.share)))
                    },
                    onClear = {
                        AppLog.clear()
                        reload()
                    },
                )
            }
            SettingsRoute.MAIN -> Unit
        }
    }

    @Composable
    private fun HomeContent(onOpenSettings: () -> Unit) {
        val data by viewModel.data.collectAsStateWithLifecycle()
        val status by viewModel.status.collectAsStateWithLifecycle()
        val traffic by viewModel.traffic.collectAsStateWithLifecycle()
        val pings by viewModel.pings.collectAsStateWithLifecycle()
        val collapsed by viewModel.collapsed.collectAsStateWithLifecycle()
        val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
        val message by viewModel.message.collectAsStateWithLifecycle()
        val pingResult by app.settings.pingResult.state.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }
        var dialog by rememberSaveable { mutableStateOf<Dialog?>(null) }
        var groupToDelete by remember { mutableStateOf<ServerGroup?>(null) }

        val shownMessage = message ?: status.error
        LaunchedEffect(shownMessage) {
            if (shownMessage != null) {
                snackbar.showSnackbar(shownMessage)
                viewModel.consumeMessage()
            }
        }

        val groups = buildList {
            data.subscriptions.forEach { sub ->
                add(ServerGroup(sub.id, sub, data.profiles.filter { it.subscriptionId == sub.id }))
            }
            val manual = data.profiles.filter { it.subscriptionId == null }
            if (manual.isNotEmpty()) add(ServerGroup(HomeViewModel.MANUAL_GROUP, null, manual))
        }

        HomeScreen(
            status = status,
            traffic = traffic,
            groups = groups,
            selected = data.profiles.firstOrNull { it.id == data.selectedProfileId },
            pings = pings,
            pingAsIcon = pingResult == PingResult.ICON,
            collapsed = collapsed,
            refreshing = refreshing,
            snackbar = snackbar,
            actions = HomeActions(
                onToggleVpn = { if (status.state == VpnState.DISCONNECTED) connect() else LimVpnService.stop(this) },
                onSelect = viewModel::select,
                onToggleGroup = viewModel::toggleCollapsed,
                onSetAllCollapsed = viewModel::setAllCollapsed,
                onRefresh = viewModel::refresh,
                onPing = viewModel::pingGroup,
                onDeleteGroup = { groupToDelete = it },
                onAddSubscription = { dialog = Dialog.ADD_SUBSCRIPTION },
                onPasteClipboard = ::importClipboard,
                onManualInput = { dialog = Dialog.MANUAL_INPUT },
                onOpenSettings = onOpenSettings,
            ),
        )

        when (dialog) {
            Dialog.ADD_SUBSCRIPTION -> TextInputDialog(
                title = R.string.add_subscription,
                label = R.string.subscription_url,
                multiline = false,
                onConfirm = {
                    dialog = null
                    viewModel.addSubscription(it)
                },
                onDismiss = { dialog = null },
            )
            Dialog.MANUAL_INPUT -> TextInputDialog(
                title = R.string.manual_input,
                label = R.string.manual_input_hint,
                multiline = true,
                onConfirm = {
                    dialog = null
                    viewModel.import(it)
                },
                onDismiss = { dialog = null },
            )
            null -> Unit
        }

        groupToDelete?.let { group ->
            ConfirmDialog(
                title = stringResource(
                    R.string.delete_group_confirm,
                    group.subscription?.name ?: stringResource(R.string.my_servers),
                ),
                onConfirm = {
                    groupToDelete = null
                    if (group.subscription != null) {
                        viewModel.deleteSubscription(group.id)
                    } else {
                        group.profiles.forEach { viewModel.deleteProfile(it.id) }
                    }
                },
                onDismiss = { groupToDelete = null },
            )
        }
    }

    /** limcore://add/<url or link>, limcore://connect, limcore://disconnect, limcore://toggle */
    private fun handleDeepLink(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.scheme != "limcore") return
        when (uri.host) {
            "add" -> {
                // Everything after "limcore://add/" is the payload, possibly URL-encoded.
                val payload = Uri.decode(uri.toString().substringAfter("://add/", ""))
                if (payload.isNotBlank()) viewModel.import(payload)
            }
            "connect" -> if (VpnController.statusFlow.value.state == VpnState.DISCONNECTED) connect()
            "disconnect" -> LimVpnService.stop(this)
            "toggle" -> if (VpnController.statusFlow.value.state == VpnState.DISCONNECTED) connect() else LimVpnService.stop(this)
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

    private fun readLogs(): String = buildString {
        append("== app\n").append(AppLog.tail(AppLog.appLog))
        append("\n== xray errors\n").append(AppLog.tail(AppLog.xrayErrorLog))
        append("\n== hev-socks5-tunnel\n").append(AppLog.tail(AppLog.hevLog))
        append("\n== xray connections\n").append(AppLog.tail(AppLog.xrayAccessLog))
    }

    private fun appInfo() = AppInfo(
        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        xrayVersion = runCatching { libcore.Libcore.xrayVersion() }.getOrDefault("?"),
        android = Build.VERSION.RELEASE,
        model = Build.MODEL,
        hwid = app.repository.hwid,
    )

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun connect() {
        val consent = VpnService.prepare(this)
        if (consent != null) vpnPermission.launch(consent) else LimVpnService.start(this)
    }

    private fun importClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            viewModel.showMessage(getString(R.string.clipboard_empty))
        } else {
            viewModel.import(text)
        }
    }
}
