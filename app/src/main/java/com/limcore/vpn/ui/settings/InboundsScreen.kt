package com.limcore.vpn.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.ui.TextInputDialog
import java.net.Inet4Address
import java.net.NetworkInterface

private enum class InboundField { SOCKS_PORT, HTTP_PORT, USER, PASSWORD }

/** IPv4 addresses of this device on local networks (Wi-Fi, hotspot, Ethernet). */
private fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
}.getOrDefault(emptyList())

@Composable
fun InboundsScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val enabled by settings.localProxy.state.collectAsStateWithLifecycle()
    val socksPort by settings.localSocksPort.state.collectAsStateWithLifecycle()
    val httpPort by settings.localHttpPort.state.collectAsStateWithLifecycle()
    val user by settings.localProxyUser.state.collectAsStateWithLifecycle()
    val password by settings.localProxyPassword.state.collectAsStateWithLifecycle()
    val allowLan by settings.allowLan.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<InboundField?>(null) }
    val invalid = stringResource(R.string.invalid_value)
    val none = stringResource(R.string.none)

    SettingsPage(stringResource(R.string.inbounds), onBack) {
        InfoCard(stringResource(R.string.inbounds_hint))
        Spacer(Modifier.height(8.dp))
        SettingsGroup {
            SwitchRow(stringResource(R.string.local_proxy), enabled, stringResource(R.string.local_proxy_hint)) {
                settings.localProxy.set(it)
                onChanged()
            }
            if (enabled) {
                ValueChipRow("SOCKS5", null, socksPort.toString()) { editing = InboundField.SOCKS_PORT }
                ValueChipRow("HTTP", null, httpPort.toString()) { editing = InboundField.HTTP_PORT }
            }
        }
        if (enabled) {
            SectionTitle(stringResource(R.string.inbound_auth))
            SettingsGroup {
                ValueChipRow(stringResource(R.string.username), null, user.ifEmpty { none }) { editing = InboundField.USER }
                ValueChipRow(stringResource(R.string.password), null, if (password.isEmpty()) none else "••••••") {
                    editing = InboundField.PASSWORD
                }
            }
            SectionTitle(stringResource(R.string.lan))
            SettingsGroup {
                SwitchRow(stringResource(R.string.allow_lan), allowLan, stringResource(R.string.allow_lan_hint)) {
                    settings.allowLan.set(it)
                    onChanged()
                }
                if (allowLan) {
                    val addresses = remember { lanAddresses() }
                    NavigationRow(
                        stringResource(R.string.lan_addresses),
                        subtitle = addresses.joinToString("\n") { "$it:$socksPort (SOCKS5), $it:$httpPort (HTTP)" }
                            .ifEmpty { stringResource(R.string.lan_no_network) },
                    )
                }
            }
            if (allowLan && user.isEmpty()) HintText(stringResource(R.string.lan_without_auth_warning))
        }
    }

    editing?.let { field ->
        val (title, initial) = when (field) {
            InboundField.SOCKS_PORT -> R.string.socks_port to socksPort.toString()
            InboundField.HTTP_PORT -> R.string.http_port to httpPort.toString()
            InboundField.USER -> R.string.username to user
            InboundField.PASSWORD -> R.string.password to password
        }
        TextInputDialog(
            title = title,
            label = title,
            multiline = false,
            initial = initial,
            confirmLabel = R.string.save,
            onDismiss = { editing = null },
            onConfirm = { input ->
                editing = null
                val value = input.trim()
                when (field) {
                    InboundField.SOCKS_PORT, InboundField.HTTP_PORT -> {
                        val port = value.toIntOrNull()
                        val other = if (field == InboundField.SOCKS_PORT) httpPort else socksPort
                        if (port == null || port !in 1024..65535 || port == other) {
                            onMessage(invalid)
                        } else if (field == InboundField.SOCKS_PORT) {
                            settings.localSocksPort.set(port)
                        } else {
                            settings.localHttpPort.set(port)
                        }
                    }
                    InboundField.USER -> settings.localProxyUser.set(value)
                    InboundField.PASSWORD -> settings.localProxyPassword.set(value)
                }
                onChanged()
            },
        )
    }
}
