package com.limcore.vpn.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.autoProxyCredentials
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.InboundAuth
import com.limcore.vpn.ui.TextInputDialog
import java.net.Inet4Address
import java.net.NetworkInterface

private enum class InboundField { SOCKS_PORT, SOCKS_USER, SOCKS_PASSWORD, HTTP_PORT, HTTP_USER, HTTP_PASSWORD }

/** IPv4 addresses of this device on local networks (Wi-Fi, hotspot, Ethernet). */
private fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
}.getOrDefault(emptyList())

/** Happ's Inbounds page: SOCKS and HTTP sections, each with a port and an authorization mode. */
@Composable
fun InboundsScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val socks by settings.localSocks.state.collectAsStateWithLifecycle()
    val socksPort by settings.localSocksPort.state.collectAsStateWithLifecycle()
    val socksAuth by settings.socksAuth.state.collectAsStateWithLifecycle()
    val socksUser by settings.socksUser.state.collectAsStateWithLifecycle()
    val socksPassword by settings.socksPassword.state.collectAsStateWithLifecycle()
    val http by settings.localHttp.state.collectAsStateWithLifecycle()
    val httpPort by settings.localHttpPort.state.collectAsStateWithLifecycle()
    val httpAuth by settings.httpAuth.state.collectAsStateWithLifecycle()
    val httpUser by settings.httpUser.state.collectAsStateWithLifecycle()
    val httpPassword by settings.httpPassword.state.collectAsStateWithLifecycle()
    val allowLan by settings.allowLan.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<InboundField?>(null) }
    val invalid = stringResource(R.string.invalid_value)
    val copied = stringResource(R.string.copied)
    val auto = remember(socksAuth, httpAuth) {
        if (socksAuth == InboundAuth.AUTO || httpAuth == InboundAuth.AUTO) context.app.autoProxyCredentials() else null
    }
    val copy: (String) -> Unit = { text ->
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LimCore", text))
        onMessage(copied)
    }

    SettingsPage(stringResource(R.string.inbounds), onBack) {
        SectionTitle("Socks")
        SettingsGroup {
            SwitchRow(stringResource(R.string.local_proxy), socks, stringResource(R.string.local_proxy_hint)) {
                settings.localSocks.set(it)
                onChanged()
            }
            if (socks) {
                AuthRows(
                    portTitle = stringResource(R.string.socks_port),
                    port = socksPort,
                    auth = socksAuth,
                    user = socksUser,
                    password = socksPassword,
                    auto = auto,
                    onPort = { editing = InboundField.SOCKS_PORT },
                    onAuth = {
                        settings.socksAuth.set(it)
                        onChanged()
                    },
                    onUser = { editing = InboundField.SOCKS_USER },
                    onPassword = { editing = InboundField.SOCKS_PASSWORD },
                    onCopy = copy,
                )
            }
        }
        if (socks) AuthHint(socksAuth, "SOCKS", socksPort)

        SectionTitle("Http")
        SettingsGroup {
            SwitchRow(stringResource(R.string.enable_http_inbound), http) {
                settings.localHttp.set(it)
                onChanged()
            }
            if (http) {
                AuthRows(
                    portTitle = stringResource(R.string.http_port),
                    port = httpPort,
                    auth = httpAuth,
                    user = httpUser,
                    password = httpPassword,
                    auto = auto,
                    onPort = { editing = InboundField.HTTP_PORT },
                    onAuth = {
                        settings.httpAuth.set(it)
                        onChanged()
                    },
                    onUser = { editing = InboundField.HTTP_USER },
                    onPassword = { editing = InboundField.HTTP_PASSWORD },
                    onCopy = copy,
                )
            }
        }
        if (http) AuthHint(httpAuth, "HTTP", httpPort)

        if (socks || http) {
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
                        subtitle = addresses.joinToString("\n") { address ->
                            listOfNotNull(
                                "$address:$socksPort (SOCKS5)".takeIf { socks },
                                "$address:$httpPort (HTTP)".takeIf { http },
                            ).joinToString(", ")
                        }.ifEmpty { stringResource(R.string.lan_no_network) },
                    )
                }
            }
            val open = (socks && socksAuth == InboundAuth.DISABLED) || (http && httpAuth == InboundAuth.DISABLED)
            if (allowLan && open) HintText(stringResource(R.string.lan_without_auth_warning))
        }
    }

    editing?.let { field ->
        val (title, initial) = when (field) {
            InboundField.SOCKS_PORT -> R.string.socks_port to socksPort.toString()
            InboundField.HTTP_PORT -> R.string.http_port to httpPort.toString()
            InboundField.SOCKS_USER -> R.string.username to socksUser
            InboundField.SOCKS_PASSWORD -> R.string.password to socksPassword
            InboundField.HTTP_USER -> R.string.username to httpUser
            InboundField.HTTP_PASSWORD -> R.string.password to httpPassword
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
                    InboundField.SOCKS_USER -> settings.socksUser.set(value)
                    InboundField.SOCKS_PASSWORD -> settings.socksPassword.set(value)
                    InboundField.HTTP_USER -> settings.httpUser.set(value)
                    InboundField.HTTP_PASSWORD -> settings.httpPassword.set(value)
                }
                onChanged()
            },
        )
    }
}

@Composable
private fun AuthRows(
    portTitle: String,
    port: Int,
    auth: InboundAuth,
    user: String,
    password: String,
    auto: Pair<String, String>?,
    onPort: () -> Unit,
    onAuth: (InboundAuth) -> Unit,
    onUser: () -> Unit,
    onPassword: () -> Unit,
    onCopy: (String) -> Unit,
) {
    ValueRow(portTitle, port.toString(), onClick = onPort)
    ChoiceRow(
        title = stringResource(R.string.inbound_auth_mode),
        options = InboundAuth.entries,
        selected = auth,
        label = { authLabel(it) },
        onSelect = onAuth,
    )
    when (auth) {
        InboundAuth.MANUAL -> {
            ValueRow(stringResource(R.string.username), user, onClick = onUser)
            ValueRow(stringResource(R.string.password), if (password.isEmpty()) "" else "••••••", onClick = onPassword)
        }
        InboundAuth.AUTO -> {
            val (autoUser, autoPassword) = auto ?: ("" to "")
            ValueRow(stringResource(R.string.username), autoUser) { onCopy(autoUser) }
            ValueRow(stringResource(R.string.password), autoPassword) { onCopy(autoPassword) }
        }
        InboundAuth.FROM_JSON, InboundAuth.DISABLED -> {
            ValueRow(stringResource(R.string.username), "", onClick = null)
            ValueRow(stringResource(R.string.password), "", onClick = null)
        }
    }
}

@Composable
private fun authLabel(auth: InboundAuth) = stringResource(
    when (auth) {
        InboundAuth.AUTO -> R.string.auth_auto
        InboundAuth.MANUAL -> R.string.auth_manual
        InboundAuth.FROM_JSON -> R.string.auth_from_json
        InboundAuth.DISABLED -> R.string.auth_disabled
    },
)

@Composable
private fun AuthHint(auth: InboundAuth, protocol: String, port: Int) {
    HintText(
        when (auth) {
            InboundAuth.AUTO -> stringResource(R.string.auth_hint_auto, protocol, port)
            InboundAuth.MANUAL -> stringResource(R.string.auth_hint_manual, protocol, port)
            InboundAuth.FROM_JSON -> stringResource(R.string.auth_hint_from_json, protocol)
            InboundAuth.DISABLED -> stringResource(R.string.auth_hint_disabled)
        },
    )
}

/** Title with its value on the right, as Happ lays out ports and credentials; dimmed when [onClick] is null. */
@Composable
private fun ValueRow(title: String, value: String, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 16.sp,
            color = if (onClick != null) colors.onSurface else colors.onSurface.copy(alpha = 0.45f),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(value, fontSize = 14.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
