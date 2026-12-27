package com.limcore.vpn.ui.settings

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ConnectionMode
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.LimTextField
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.TextInputDialog
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.ui.theme.appBackground
import com.limcore.vpn.vpn.Cidr
import com.limcore.vpn.vpn.Ipv4Routes

private enum class VpnField { DNS, LOCAL_DNS_PORT, RESOLVE_DOMAIN, RESOLVE_IP }

/** Happ's "VPN settings" page, plus the DNS server the interface announces. */
@Composable
fun VpnSettingsScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val autoSwitch by settings.autoSwitch.state.collectAsStateWithLifecycle()
    val service by com.limcore.vpn.vpn.LimVpnService.running.collectAsStateWithLifecycle()
    var protection by remember(service) { mutableStateOf<Int?>(null) }
    val dns by settings.vpnDns.state.collectAsStateWithLifecycle()
    val routes by settings.excludedRoutes.state.collectAsStateWithLifecycle()
    val localDns by settings.localDns.state.collectAsStateWithLifecycle()
    val localDnsPort by settings.localDnsPort.state.collectAsStateWithLifecycle()
    val dnsThroughVpn by settings.dnsThroughVpn.state.collectAsStateWithLifecycle()
    val dnsFromJson by settings.dnsFromJson.state.collectAsStateWithLifecycle()
    val sniffing by settings.sniffing.state.collectAsStateWithLifecycle()
    val torrentBypass by settings.torrentBypass.state.collectAsStateWithLifecycle()
    val mode by settings.connectionMode.state.collectAsStateWithLifecycle()
    val resolve by settings.resolveServer.state.collectAsStateWithLifecycle()
    val resolveDomain by settings.resolveDnsDomain.state.collectAsStateWithLifecycle()
    val resolveIp by settings.resolveDnsIp.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<VpnField?>(null) }
    var routesOpen by rememberSaveable { mutableStateOf(false) }

    // Re-checked on return from the system battery settings.
    var unrestricted by remember { mutableStateOf(isUnrestricted(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, service) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            unrestricted = isUnrestricted(context)
            protection = if (android.os.Build.VERSION.SDK_INT >= 29) service?.get()?.let {
                runCatching {
                    when {
                        it.isLockdownEnabled -> R.string.vpn_block_on
                        it.isAlwaysOn -> R.string.vpn_always_only
                        else -> R.string.vpn_block_off
                    }
                }.getOrNull()
            } else null
        }
    }

    if (routesOpen) {
        BackHandler { routesOpen = false }
        ExcludedRoutesScreen(settings, onBack = { routesOpen = false }, onChanged = onChanged, onMessage = onMessage)
        return
    }

    SettingsPage(stringResource(R.string.vpn_settings), onBack) {
        SectionTitle(stringResource(R.string.connection_settings))
        SettingsGroup {
            ChoiceRow(
                title = stringResource(R.string.connection_mode),
                options = ConnectionMode.entries,
                selected = mode,
                label = { stringResource(if (it == ConnectionMode.VPN) R.string.mode_vpn else R.string.mode_proxy) },
                onSelect = {
                    settings.connectionMode.set(it)
                    onChanged()
                },
            )
        }
        if (mode == ConnectionMode.PROXY) HintText(stringResource(R.string.mode_proxy_hint))

        SectionTitle("DNS")
        SettingsGroup {
            SwitchRow(stringResource(R.string.dns_through_vpn), dnsThroughVpn, stringResource(R.string.dns_through_vpn_hint)) {
                settings.dnsThroughVpn.set(it)
                onChanged()
            }
            ExpandableRows(mode == ConnectionMode.VPN && !dnsThroughVpn) {
                SwitchRow(stringResource(R.string.dns_from_json), dnsFromJson) {
                    settings.dnsFromJson.set(it)
                    onChanged()
                }
                ValueRow(stringResource(R.string.vpn_dns), dns) { editing = VpnField.DNS }
            }
            SwitchRow(stringResource(R.string.use_local_dns), localDns) {
                settings.localDns.set(it)
                onChanged()
            }
            ExpandableRows(localDns) {
                ValueRow(stringResource(R.string.local_dns_port), localDnsPort.toString()) { editing = VpnField.LOCAL_DNS_PORT }
            }
            SwitchRow(stringResource(R.string.resolve_server), resolve) {
                settings.resolveServer.set(it)
                onChanged()
            }
            ExpandableRows(resolve) {
                ValueRow(stringResource(R.string.resolve_dns_domain), resolveDomain) { editing = VpnField.RESOLVE_DOMAIN }
                ValueRow(stringResource(R.string.resolve_dns_ip), resolveIp) { editing = VpnField.RESOLVE_IP }
            }
        }

        SectionTitle(stringResource(R.string.traffic_routing))
        SettingsGroup {
            SwitchRow(stringResource(R.string.sniffing), sniffing) {
                settings.sniffing.set(it)
                onChanged()
            }
            SwitchRow(stringResource(R.string.torrent_bypass), torrentBypass, stringResource(R.string.torrent_bypass_hint)) {
                settings.torrentBypass.set(it)
                onChanged()
            }
            if (mode == ConnectionMode.VPN) {
                NavigationRow(
                    stringResource(R.string.excluded_routes),
                    value = remember(routes) { routes.lineSequence().mapNotNull(Cidr::parse).distinct().count().takeIf { it > 0 }?.toString() },
                ) { routesOpen = true }
            }
        }
        HintText(stringResource(R.string.vpn_settings_warning))

        SettingsGroup {
            SwitchRow(stringResource(R.string.auto_switch), autoSwitch, stringResource(R.string.auto_switch_hint)) {
                settings.autoSwitch.set(it)
            }
            if (mode == ConnectionMode.VPN) {
                val missing = stringResource(R.string.vpn_settings_missing)
                NavigationRow(stringResource(R.string.vpn_block), subtitle = protection?.let { stringResource(it) }) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                        .onFailure { onMessage(missing) }
                }
            }
        }
        if (mode == ConnectionMode.VPN) HintText(stringResource(R.string.vpn_block_hint))

        SectionTitle(stringResource(R.string.background_settings))
        SettingsGroup {
            NavigationRow(stringResource(R.string.background_activity)) { openBatterySettings(context) }
        }
        HintText(stringResource(if (unrestricted) R.string.background_ok else R.string.background_restricted))
    }

    editing?.let { field ->
        val (title, initial) = when (field) {
            VpnField.DNS -> R.string.vpn_dns to dns
            VpnField.LOCAL_DNS_PORT -> R.string.local_dns_port to localDnsPort.toString()
            VpnField.RESOLVE_DOMAIN -> R.string.resolve_dns_domain to resolveDomain
            VpnField.RESOLVE_IP -> R.string.resolve_dns_ip to resolveIp
        }
        TextInputDialog(
            title = title,
            label = title,
            multiline = false,
            initial = initial,
            confirmLabel = R.string.save,
            onDismiss = { editing = null },
            allowEmpty = field == VpnField.RESOLVE_IP,
            keyboardType = when (field) {
                VpnField.LOCAL_DNS_PORT -> KeyboardType.Number
                VpnField.RESOLVE_DOMAIN -> KeyboardType.Uri
                else -> KeyboardType.Ascii
            },
            validation = { value ->
                when (field) {
                    VpnField.DNS -> SettingInput.ipError(value)
                    VpnField.LOCAL_DNS_PORT -> SettingInput.portError(value, settings.localSocksPort.value, settings.localHttpPort.value)
                    VpnField.RESOLVE_DOMAIN -> SettingInput.resolverError(value)
                    VpnField.RESOLVE_IP -> if (value.isEmpty()) null else SettingInput.ipError(value)
                }
            },
            onConfirm = { input ->
                editing = null
                val value = input.trim()
                if (value != initial) {
                    when (field) {
                        VpnField.DNS -> settings.vpnDns.set(value)
                        VpnField.LOCAL_DNS_PORT -> settings.localDnsPort.set(value.toInt())
                        VpnField.RESOLVE_DOMAIN -> settings.resolveDnsDomain.set(value)
                        VpnField.RESOLVE_IP -> settings.resolveDnsIp.set(value)
                    }
                    onChanged()
                }
            },
        )
    }
}

private fun isUnrestricted(context: Context) =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

/** Asks to lift battery restrictions; falls back to the app's system settings. */
@SuppressLint("BatteryLife")
private fun openBatterySettings(context: Context) {
    val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
    val intent = if (isUnrestricted(context)) details else request
    runCatching { context.startActivity(intent) }.onFailure { runCatching { context.startActivity(details) } }
}

/** Happ's "Excluded routes": networks that bypass the VPN, with add private / clear / export / import. */
@Composable
private fun ExcludedRoutesScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val text by settings.excludedRoutes.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val routes = remember(text) {
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .map { Cidr.parse(it)?.toString() ?: it }.distinct().toList()
    }
    val known = remember(routes) { routes.toHashSet() }
    var input by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var clearing by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var rejected by rememberSaveable { mutableStateOf(false) }
    val copied = stringResource(R.string.copied)
    val duplicate = stringResource(R.string.excluded_duplicate)
    val invalid = stringResource(R.string.excluded_invalid)
    fun save(list: List<String>) {
        val updated = list.distinct()
        if (updated == routes) return
        settings.excludedRoutes.set(updated.joinToString("\n"))
        onChanged()
    }
    fun add(entries: List<String>): Boolean {
        val parsed = entries.mapNotNull { item ->
            val entry = item.trim().ifEmpty { return@mapNotNull null }
            (Cidr.parse(entry) ?: run {
                onMessage(invalid)
                return false
            }).toString()
        }
        if (parsed.isEmpty() || parsed.all { it in known }) {
            onMessage(if (parsed.isEmpty()) context.getString(R.string.clipboard_empty) else duplicate)
            return false
        }
        save(routes + parsed)
        return true
    }

    if (clearing) ConfirmDialog(
        title = stringResource(R.string.excluded_clear_confirm),
        onDismiss = { clearing = false },
        confirmLabel = R.string.clear,
        onConfirm = {
            save(emptyList())
            clearing = false
        },
    )
    editing?.let { old ->
        TextInputDialog(
            title = R.string.excluded_edit, label = R.string.excluded_ip, initial = old,
            multiline = false, keyboardType = KeyboardType.Uri, confirmLabel = R.string.save,
            validation = { value ->
                val route = Cidr.parse(value)?.toString()
                when {
                    route == null -> R.string.excluded_invalid
                    route != old && route in known -> R.string.excluded_duplicate
                    else -> null
                }
            },
            onDismiss = { editing = null },
            onConfirm = { value ->
                val route = Cidr.parse(value)
                if (route != null) save(routes.map { if (it == old) route.toString() else it })
                editing = null
            },
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .appBackground(),
    ) {
        ScreenTopBar(stringResource(R.string.excluded_routes), onBack) {
            Box {
                ActionIcon(LucideIcons.MoreVertical, R.string.more) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.excluded_add_private)) },
                        leadingIcon = { Icon(LucideIcons.Plus, null) },
                        onClick = {
                            menu = false
                            add(Ipv4Routes.LAN.map { it.toString() })
                        },
                    )
                    DropdownMenuItem(
                        enabled = routes.isNotEmpty(),
                        text = { Text(stringResource(R.string.excluded_clear_all)) },
                        leadingIcon = { Icon(LucideIcons.Trash, null) },
                        onClick = {
                            menu = false
                            clearing = true
                        },
                    )
                    DropdownMenuItem(
                        enabled = routes.isNotEmpty(),
                        text = { Text(stringResource(R.string.excluded_export)) },
                        leadingIcon = { Icon(LucideIcons.Copy, null) },
                        onClick = {
                            menu = false
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("routes", routes.joinToString("\n")))
                            onMessage(copied)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.excluded_import)) },
                        leadingIcon = { Icon(LucideIcons.Download, null) },
                        onClick = {
                            menu = false
                            val clip = context.getSystemService(ClipboardManager::class.java)
                                .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            add(clip.split('\n', ',', ' ', ';'))
                        },
                    )
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxSize().imePadding().navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    LimTextField(
                        value = input,
                        onValueChange = { input = it; rejected = false },
                        placeholder = stringResource(R.string.excluded_ip),
                        keyboardType = KeyboardType.Uri,
                        isError = rejected,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(enabled = input.isNotBlank(), onClick = {
                        if (add(listOf(input))) {
                            input = ""
                            rejected = false
                            focus.clearFocus()
                        } else rejected = true
                    }) { Icon(LucideIcons.Plus, stringResource(R.string.add)) }
                }
                HintText(stringResource(R.string.excluded_ip_hint))
                if (routes.isNotEmpty()) SectionTitle(stringResource(R.string.excluded_count, routes.size))
            }
            if (routes.isEmpty()) item { HintText(stringResource(R.string.excluded_empty)) }
            itemsIndexed(routes, key = { _, route -> route }) { index, route ->
                val top = if (index == 0) 24.dp else 0.dp
                val bottom = if (index == routes.lastIndex) 24.dp else 0.dp
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(top, top, bottom, bottom))
                        .clickable(onClickLabel = stringResource(R.string.excluded_edit)) { editing = route }
                        .padding(start = 20.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(route, fontFamily = MonoFamily, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    ActionIcon(LucideIcons.X, R.string.delete) { save(routes - route) }
                }
            }
        }
    }
}
