package com.limcore.vpn

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.rememberCoroutineScope
import com.limcore.vpn.ui.AppInfo
import com.limcore.vpn.ui.LogsScreen
import com.limcore.vpn.ui.SettingsScreen
import com.limcore.vpn.vpn.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.HomeActions
import com.limcore.vpn.ui.HomeScreen
import com.limcore.vpn.ui.HomeViewModel
import com.limcore.vpn.ui.ServerGroup
import com.limcore.vpn.ui.TextInputDialog
import com.limcore.vpn.ui.theme.LimCoreTheme
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.VpnState

class MainActivity : ComponentActivity() {

    private val viewModel: HomeViewModel by viewModels()

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) LimVpnService.start(this)
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private enum class Dialog { ADD_SUBSCRIPTION, MANUAL_INPUT }

    private enum class Screen { HOME, SETTINGS, LOGS }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            LimCoreTheme {
                val data by viewModel.data.collectAsStateWithLifecycle()
                val status by viewModel.status.collectAsStateWithLifecycle()
                val traffic by viewModel.traffic.collectAsStateWithLifecycle()
                val pings by viewModel.pings.collectAsStateWithLifecycle()
                val collapsed by viewModel.collapsed.collectAsStateWithLifecycle()
                val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
                val message by viewModel.message.collectAsStateWithLifecycle()
                val snackbar = remember { SnackbarHostState() }
                var dialog by rememberSaveable { mutableStateOf<Dialog?>(null) }
                var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
                var logsText by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                val reloadLogs: () -> Unit = { scope.launch { logsText = withContext(Dispatchers.IO) { readLogs() } } }

                BackHandler(enabled = screen != Screen.HOME) {
                    screen = if (screen == Screen.LOGS) Screen.SETTINGS else Screen.HOME
                }
                when (screen) {
                    Screen.SETTINGS -> {
                        val xrayTun by app.settings.xrayTun.collectAsStateWithLifecycle()
                        SettingsScreen(
                            info = remember { appInfo() },
                            xrayTun = xrayTun,
                            onXrayTunChange = {
                                app.settings.setXrayTun(it)
                                // Apply to a running connection right away.
                                if (status.state != VpnState.DISCONNECTED) LimVpnService.start(this)
                            },
                            onBack = { screen = Screen.HOME },
                            onOpenLogs = {
                                reloadLogs()
                                screen = Screen.LOGS
                            },
                        )
                        return@LimCoreTheme
                    }
                    Screen.LOGS -> {
                        LogsScreen(
                            text = logsText,
                            onBack = { screen = Screen.SETTINGS },
                            onRefresh = reloadLogs,
                            onCopy = {
                                getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("LimCore logs", logsText))
                                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
                            },
                            onShare = {
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, logsText)
                                startActivity(Intent.createChooser(send, getString(R.string.share)))
                            },
                            onClear = {
                                AppLog.clear()
                                reloadLogs()
                            },
                        )
                        return@LimCoreTheme
                    }
                    Screen.HOME -> Unit
                }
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
                    collapsed = collapsed,
                    refreshing = refreshing,
                    snackbar = snackbar,
                    actions = HomeActions(
                        onToggleVpn = {
                            if (status.state == VpnState.DISCONNECTED) connect() else LimVpnService.stop(this)
                        },
                        onSelect = viewModel::select,
                        onToggleGroup = viewModel::toggleCollapsed,
                        onSetAllCollapsed = viewModel::setAllCollapsed,
                        onRefresh = viewModel::refresh,
                        onPing = viewModel::pingGroup,
                        onDeleteGroup = { groupToDelete = it },
                        onAddSubscription = { dialog = Dialog.ADD_SUBSCRIPTION },
                        onPasteClipboard = ::importClipboard,
                        onManualInput = { dialog = Dialog.MANUAL_INPUT },
                        onOpenSettings = { screen = Screen.SETTINGS },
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
