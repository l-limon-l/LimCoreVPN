package com.limcore.vpn.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.ui.TextInputDialog
import com.limcore.vpn.vpn.Cidr

private enum class VpnField { MTU, DNS, ROUTES }

@Composable
fun VpnSettingsScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val mtu by settings.vpnMtu.state.collectAsStateWithLifecycle()
    val dns by settings.vpnDns.state.collectAsStateWithLifecycle()
    val bypassLan by settings.bypassLan.state.collectAsStateWithLifecycle()
    val routes by settings.excludedRoutes.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<VpnField?>(null) }
    val auto = stringResource(R.string.auto)
    val invalid = stringResource(R.string.invalid_value)

    SettingsPage(stringResource(R.string.vpn_settings), onBack) {
        SectionTitle(stringResource(R.string.section_interface_vpn))
        SettingsGroup {
            ValueChipRow(stringResource(R.string.mtu), stringResource(R.string.mtu_hint), if (mtu == 0) auto else mtu.toString()) {
                editing = VpnField.MTU
            }
            ValueChipRow(stringResource(R.string.vpn_dns), stringResource(R.string.vpn_dns_hint), dns) { editing = VpnField.DNS }
        }
        SectionTitle(stringResource(R.string.section_routes))
        SettingsGroup {
            SwitchRow(stringResource(R.string.bypass_lan), bypassLan, stringResource(R.string.bypass_lan_hint)) {
                settings.bypassLan.set(it)
                onChanged()
            }
            val count = routes.lines().count { Cidr.parse(it) != null }
            NavigationRow(
                stringResource(R.string.excluded_routes),
                value = count.toString(),
                subtitle = stringResource(R.string.excluded_routes_hint),
            ) { editing = VpnField.ROUTES }
        }
    }

    when (editing) {
        VpnField.MTU -> TextInputDialog(
            title = R.string.mtu,
            label = R.string.mtu_dialog_hint,
            multiline = false,
            initial = if (mtu == 0) "" else mtu.toString(),
            confirmLabel = R.string.save,
            onDismiss = { editing = null },
            onConfirm = { input ->
                editing = null
                val value = input.trim().toIntOrNull()
                when {
                    input.isBlank() -> settings.vpnMtu.set(0)
                    value != null && value in 1280..9000 -> settings.vpnMtu.set(value)
                    else -> onMessage(invalid)
                }
                onChanged()
            },
        )
        VpnField.DNS -> TextInputDialog(
            title = R.string.vpn_dns,
            label = R.string.vpn_dns,
            multiline = false,
            initial = dns,
            confirmLabel = R.string.save,
            onDismiss = { editing = null },
            onConfirm = { input ->
                editing = null
                val value = input.trim()
                if (Cidr.parse(value)?.prefix == 32 && '/' !in value) {
                    settings.vpnDns.set(value)
                    onChanged()
                } else {
                    onMessage(invalid)
                }
            },
        )
        VpnField.ROUTES -> TextInputDialog(
            title = R.string.excluded_routes,
            label = R.string.excluded_routes_dialog_hint,
            multiline = true,
            initial = routes,
            confirmLabel = R.string.save,
            onDismiss = { editing = null },
            onConfirm = { input ->
                editing = null
                val lines = input.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val bad = lines.filter { Cidr.parse(it) == null }
                if (bad.isNotEmpty()) onMessage("$invalid: ${bad.first()}")
                settings.excludedRoutes.set(lines.filter { Cidr.parse(it) != null }.joinToString("\n"))
                onChanged()
            },
        )
        null -> Unit
    }
}
