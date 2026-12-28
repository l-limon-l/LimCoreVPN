package com.limcore.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.ui.settings.ActionIcon
import com.limcore.vpn.ui.settings.ChoiceRow
import com.limcore.vpn.ui.settings.ExpandableBlock
import com.limcore.vpn.ui.settings.HintText
import com.limcore.vpn.ui.settings.ScreenTopBar
import com.limcore.vpn.ui.settings.SectionTitle
import com.limcore.vpn.ui.settings.SettingsGroup
import com.limcore.vpn.ui.settings.SwitchRow
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.ui.theme.appBackground
import com.limcore.vpn.xray.ManualServer
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * Happ's manual entry ("Ручной ввод"): protocol, its settings, transport and TLS/REALITY,
 * field by field. [onSave] checks the config in Xray and adds the server; it returns an
 * error message or null.
 */
@Composable
fun ManualServerScreen(onBack: () -> Unit, onSave: suspend (String) -> String?, onMessage: (String) -> Unit) {
    var server by rememberSaveable(stateSaver = ManualServerSaver) { mutableStateOf(ManualServer()) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val problems = ManualServer.Problem.entries.associateWith { problemText(it, server.protocol) }
    val added = stringResource(R.string.manual_added)
    fun update(change: (ManualServer) -> ManualServer) {
        server = change(server)
    }

    Column(
        Modifier
            .fillMaxSize()
            .appBackground(),
    ) {
        ScreenTopBar(stringResource(R.string.server_profile), onBack) {
            if (saving) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            } else {
                ActionIcon(LucideIcons.Check, R.string.save) {
                    val config = try {
                        server.toConfig()
                    } catch (e: ManualServer.InvalidException) {
                        onMessage(problems.getValue(e.problem))
                        return@ActionIcon
                    }
                    saving = true
                    scope.launch {
                        val error = onSave(config)
                        saving = false
                        if (error == null) {
                            onMessage(added)
                            onBack()
                        } else {
                            onMessage(error)
                        }
                    }
                }
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            Spacer(Modifier.padding(top = 12.dp))
            SettingsGroup {
                ChoiceRow(
                    title = stringResource(R.string.manual_protocol),
                    options = ManualServer.PROTOCOLS,
                    selected = server.protocol,
                    label = { ManualServer.label(it) },
                    onSelect = { protocol ->
                        update { it.copy(protocol = protocol, encryption = "", reserved = if (protocol == ManualServer.AMNEZIAWG) "" else it.reserved) }
                    },
                )
            }
            if (server.protocol == ManualServer.CUSTOM) {
                CustomFields(server, ::update)
            } else {
                ProtocolFields(server, ::update)
                ExpandableBlock(server.hasTransport) { TransportFields(server, ::update) }
                ExpandableBlock(server.hasSecurity) { SecurityFields(server, ::update) }
            }
        }
    }
}

@Composable
private fun ProtocolFields(server: ManualServer, update: ((ManualServer) -> ManualServer) -> Unit) {
    SectionTitle(stringResource(R.string.manual_protocol_settings))
    SettingsGroup {
        FieldRow(stringResource(R.string.name), server.name) { v -> update { it.copy(name = v) } }
        FieldRow(stringResource(R.string.manual_address), server.address, ascii = true) { v -> update { it.copy(address = v) } }
        FieldRow(stringResource(R.string.manual_port), server.port, number = true) { v -> update { it.copy(port = v) } }
        when (server.protocol) {
            ManualServer.VLESS -> {
                FieldRow("UUID", server.secret, ascii = true) { v -> update { it.copy(secret = v) } }
                ChoiceRow(
                    title = stringResource(R.string.manual_flow),
                    options = ManualServer.FLOWS,
                    selected = server.flow,
                    label = { it.ifEmpty { stringResource(R.string.server_option_unset) } },
                    onSelect = { v -> update { it.copy(flow = v) } },
                )
                FieldRow(stringResource(R.string.manual_encryption), server.encryption, placeholder = "none", ascii = true) { v ->
                    update { it.copy(encryption = v) }
                }
            }
            ManualServer.VMESS -> {
                FieldRow("UUID", server.secret, ascii = true) { v -> update { it.copy(secret = v) } }
                ChoiceRow(
                    title = stringResource(R.string.manual_security),
                    options = ManualServer.VMESS_SECURITY,
                    selected = server.encryption.ifEmpty { "auto" },
                    label = { it },
                    onSelect = { v -> update { it.copy(encryption = v) } },
                )
            }
            ManualServer.TROJAN -> {
                FieldRow(stringResource(R.string.password), server.secret, ascii = true) { v -> update { it.copy(secret = v) } }
            }
            ManualServer.SHADOWSOCKS -> {
                ChoiceRow(
                    title = stringResource(R.string.manual_method),
                    options = ManualServer.SS_METHODS,
                    selected = server.encryption.ifEmpty { ManualServer.SS_METHODS.first() },
                    label = { it },
                    onSelect = { v -> update { it.copy(encryption = v) } },
                )
                FieldRow(stringResource(R.string.password), server.secret, ascii = true) { v -> update { it.copy(secret = v) } }
                SwitchRow(stringResource(R.string.manual_uot), server.uot) { v -> update { it.copy(uot = v) } }
            }
            ManualServer.SOCKS -> {
                FieldRow(stringResource(R.string.manual_user), server.user, ascii = true) { v -> update { it.copy(user = v) } }
                FieldRow(stringResource(R.string.password), server.secret, ascii = true) { v -> update { it.copy(secret = v) } }
            }
            ManualServer.WIREGUARD, ManualServer.AMNEZIAWG -> {
                FieldRow(stringResource(R.string.manual_secret_key), server.secretKey, secret = true) { v -> update { it.copy(secretKey = v) } }
                FieldRow(stringResource(R.string.manual_local_address), server.localAddress, ascii = true) { v ->
                    update { it.copy(localAddress = v) }
                }
                FieldRow(stringResource(R.string.manual_peer_public_key), server.peerPublicKey, ascii = true) { v ->
                    update { it.copy(peerPublicKey = v) }
                }
                FieldRow("Pre-shared key", server.preSharedKey, secret = true) { v -> update { it.copy(preSharedKey = v) } }
                if (server.protocol == ManualServer.WIREGUARD) {
                    FieldRow("Reserved", server.reserved, placeholder = "0, 0, 0", ascii = true) { v -> update { it.copy(reserved = v) } }
                }
                FieldRow("MTU", server.wgMtu, number = true) { v -> update { it.copy(wgMtu = v) } }
                FieldRow("DNS", server.wgDns, placeholder = "10.0.0.1", ascii = true) { v -> update { it.copy(wgDns = v) } }
                FieldRow("Allowed IPs", server.allowedIps, ascii = true) { v -> update { it.copy(allowedIps = v) } }
                FieldRow(stringResource(R.string.manual_keepalive), server.wgKeepAlive, placeholder = "0", number = true) { v ->
                    update { it.copy(wgKeepAlive = v) }
                }
            }
            ManualServer.HYSTERIA -> {
                FieldRow(stringResource(R.string.password), server.secret, ascii = true) { v -> update { it.copy(secret = v) } }
                // Happ's "Obfs password", "Port Hopping", "Port Hopping Interval", "UDP idle timeout".
                FieldRow(stringResource(R.string.manual_obfs_password), server.obfsPassword, ascii = true) { v -> update { it.copy(obfsPassword = v) } }
                FieldRow(stringResource(R.string.manual_port_hopping), server.hopPorts, placeholder = "20000-50000", ascii = true) { v -> update { it.copy(hopPorts = v) } }
                FieldRow(stringResource(R.string.manual_hop_interval), server.hopInterval, placeholder = "30", ascii = true) { v -> update { it.copy(hopInterval = v) } }
                FieldRow(stringResource(R.string.manual_udp_idle_timeout), server.udpIdleTimeout, placeholder = "2–600", number = true) { v -> update { it.copy(udpIdleTimeout = v) } }
            }
        }
    }
    if (server.protocol == ManualServer.AMNEZIAWG) {
        SectionTitle(stringResource(R.string.manual_awg))
        SettingsGroup {
            MultilineField(stringResource(R.string.manual_awg_fields), server.wgAmnezia, placeholder = "Jc = 4\nJmin = 15\nJmax = 80") { v ->
                update { it.copy(wgAmnezia = v) }
            }
        }
        HintText(stringResource(R.string.manual_awg_hint))
    }
}

@Composable
private fun TransportFields(server: ManualServer, update: ((ManualServer) -> ManualServer) -> Unit) {
    SectionTitle(stringResource(R.string.manual_other))
    SettingsGroup {
        ChoiceRow(
            title = stringResource(R.string.manual_network),
            options = ManualServer.NETWORKS,
            selected = server.network,
            label = { it },
            onSelect = { v -> update { it.copy(network = v, headerType = "none") } },
        )
        when (server.network) {
            "tcp", "kcp" -> {
                val types = if (server.network == "tcp") ManualServer.HEADER_TYPES else ManualServer.KCP_HEADER_TYPES
                ChoiceRow(
                    title = stringResource(R.string.manual_header_type),
                    options = types,
                    selected = server.headerType.takeIf { it in types } ?: "none",
                    label = { if (it == "none") stringResource(R.string.server_option_unset) else it },
                    onSelect = { v -> update { it.copy(headerType = v) } },
                )
            }
        }
        when (server.network) {
            "tcp" -> if (server.headerType == "http") {
                FieldRow("Host", server.host, ascii = true) { v -> update { it.copy(host = v) } }
                FieldRow(stringResource(R.string.manual_path), server.path, placeholder = "/", ascii = true) { v -> update { it.copy(path = v) } }
            }
            "kcp" -> {
                if (server.headerType == "dns") {
                    FieldRow(stringResource(R.string.manual_dns_domain), server.host, placeholder = "www.baidu.com", ascii = true) { v ->
                        update { it.copy(host = v) }
                    }
                }
                FieldRow("MTU", server.kcpMtu, stringResource(R.string.manual_kcp_mtu), number = true) { v -> update { it.copy(kcpMtu = v) } }
                FieldRow("TTI", server.kcpTti, stringResource(R.string.manual_kcp_tti), number = true) { v -> update { it.copy(kcpTti = v) } }
                FieldRow("cwndMultiplier", server.kcpCwndMultiplier, stringResource(R.string.manual_kcp_cwnd), number = true) { v ->
                    update { it.copy(kcpCwndMultiplier = v) }
                }
                FieldRow("maxSendingWindow", server.kcpMaxSendingWindow, stringResource(R.string.manual_kcp_window), number = true) { v ->
                    update { it.copy(kcpMaxSendingWindow = v) }
                }
            }
            "ws", "httpupgrade" -> {
                FieldRow("Host", server.host, ascii = true) { v -> update { it.copy(host = v) } }
                FieldRow(stringResource(R.string.manual_path), server.path, placeholder = "/", ascii = true) { v -> update { it.copy(path = v) } }
            }
            "xhttp" -> {
                FieldRow("Host", server.host, ascii = true) { v -> update { it.copy(host = v) } }
                FieldRow(stringResource(R.string.manual_path), server.path, placeholder = "/", ascii = true) { v -> update { it.copy(path = v) } }
                ChoiceRow(
                    title = stringResource(R.string.manual_mode),
                    options = ManualServer.XHTTP_MODES,
                    selected = server.xhttpMode,
                    label = { it },
                    onSelect = { v -> update { it.copy(xhttpMode = v) } },
                )
                MultilineField("Extra (JSON)", server.xhttpExtra) { v -> update { it.copy(xhttpExtra = v) } }
            }
            "grpc" -> {
                FieldRow("serviceName", server.serviceName, ascii = true) { v -> update { it.copy(serviceName = v) } }
                FieldRow("Authority", server.authority, ascii = true) { v -> update { it.copy(authority = v) } }
                SwitchRow("Multi mode", server.multiMode) { v -> update { it.copy(multiMode = v) } }
            }
        }
        MultilineField(stringResource(R.string.manual_final_mask), server.finalMask, placeholder = "{ FinalMaskObject }") { v ->
            update { it.copy(finalMask = v) }
        }
    }
}

@Composable
private fun SecurityFields(server: ManualServer, update: ((ManualServer) -> ManualServer) -> Unit) {
    // Hysteria always runs over QUIC with TLS.
    val security = if (server.protocol == ManualServer.HYSTERIA) "tls" else server.security
    SectionTitle(stringResource(R.string.manual_tls))
    SettingsGroup {
        if (server.protocol != ManualServer.HYSTERIA) {
            ChoiceRow(
                title = "TLS",
                options = ManualServer.SECURITIES,
                selected = server.security,
                label = { if (it == "none") stringResource(R.string.server_option_unset) else it },
                onSelect = { v -> update { it.copy(security = v) } },
            )
        }
        if (security != "none") {
            FieldRow("SNI", server.sni, ascii = true) { v -> update { it.copy(sni = v) } }
            ChoiceRow(
                title = "Fingerprint",
                options = ManualServer.FINGERPRINTS,
                selected = server.fingerprint,
                label = { it.ifEmpty { stringResource(R.string.server_option_unset) } },
                onSelect = { v -> update { it.copy(fingerprint = v) } },
            )
        }
        if (security == "tls") {
            ChoiceRow(
                title = "ALPN",
                options = ManualServer.ALPNS,
                selected = server.alpn.takeIf { it in ManualServer.ALPNS } ?: "",
                label = { it.ifEmpty { stringResource(R.string.server_option_unset) } },
                onSelect = { v -> update { it.copy(alpn = v) } },
            )
            SwitchRow(stringResource(R.string.manual_allow_insecure), server.allowInsecure) { v -> update { it.copy(allowInsecure = v) } }
            FieldRow(stringResource(R.string.manual_pinned_cert), server.pinnedPeerCertSha256, ascii = true) { v ->
                update { it.copy(pinnedPeerCertSha256 = v) }
            }
            FieldRow(stringResource(R.string.manual_cert_names), server.verifyPeerCertByName, ascii = true) { v ->
                update { it.copy(verifyPeerCertByName = v) }
            }
            FieldRow("ECH ConfigList", server.echConfigList, ascii = true) { v -> update { it.copy(echConfigList = v) } }
        }
        if (security == "reality") {
            FieldRow("PublicKey", server.publicKey, ascii = true) { v -> update { it.copy(publicKey = v) } }
            FieldRow("ShortId", server.shortId, ascii = true) { v -> update { it.copy(shortId = v) } }
            FieldRow("SpiderX", server.spiderX, ascii = true) { v -> update { it.copy(spiderX = v) } }
            FieldRow("Mldsa65Verify", server.mldsa65Verify, ascii = true) { v -> update { it.copy(mldsa65Verify = v) } }
        }
    }
}

@Composable
private fun CustomFields(server: ManualServer, update: ((ManualServer) -> ManualServer) -> Unit) {
    SectionTitle(stringResource(R.string.manual_protocol_settings))
    SettingsGroup {
        FieldRow(stringResource(R.string.name), server.name) { v -> update { it.copy(name = v) } }
        MultilineField(stringResource(R.string.manual_custom_json), server.customJson, placeholder = "{ OutboundObject }") { v ->
            update { it.copy(customJson = v) }
        }
    }
    HintText(stringResource(R.string.manual_custom_hint))
}

/** A settings row with a text field on the right; [hint] goes under the title. */
@Composable
private fun FieldRow(
    title: String,
    value: String,
    hint: String? = null,
    placeholder: String = title,
    number: Boolean = false,
    ascii: Boolean = false,
    secret: Boolean = false,
    onChange: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Both halves fill their share, so every field ends at the row's right edge whatever the title's length.
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, color = colors.onSurface)
            if (hint != null) Text(hint, fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.width(16.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = TextStyle(fontSize = 15.sp, color = colors.onSurface, textAlign = TextAlign.End),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = !secret && !ascii && !number,
                keyboardType = when {
                    secret -> KeyboardType.Password
                    number -> KeyboardType.Number
                    ascii -> KeyboardType.Ascii
                    else -> KeyboardType.Text
                },
            ),
            modifier = Modifier.weight(1f),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterEnd) {
                    if (value.isEmpty()) {
                        Text(placeholder, fontSize = 15.sp, color = colors.onSurfaceVariant, maxLines = 1, textAlign = TextAlign.End)
                    }
                    field()
                }
            },
        )
    }
}

/** A multi-line configuration field under its title. */
@Composable
private fun MultilineField(title: String, value: String, placeholder: String = "{ }", onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontSize = 13.sp, color = colors.onSurfaceVariant)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = TextStyle(fontFamily = MonoFamily, fontSize = 13.sp, lineHeight = 18.sp, color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp),
            decorationBox = { field ->
                Box {
                    if (value.isEmpty()) {
                        Text(placeholder, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = colors.onSurfaceVariant)
                    }
                    field()
                }
            },
        )
    }
}

@Composable
private fun problemText(problem: ManualServer.Problem, protocol: String) = stringResource(
    when (problem) {
        ManualServer.Problem.ADDRESS -> if (protocol == ManualServer.WIREGUARD || protocol == ManualServer.AMNEZIAWG) {
            R.string.manual_error_wg_address
        } else R.string.manual_error_address
        ManualServer.Problem.PORT -> R.string.manual_error_port
        ManualServer.Problem.SECRET -> R.string.manual_error_secret
        ManualServer.Problem.KEYS -> R.string.manual_error_keys
        ManualServer.Problem.AMNEZIA -> R.string.manual_error_awg
        ManualServer.Problem.NUMBER -> R.string.manual_error_number
        ManualServer.Problem.JSON -> R.string.manual_error_json
    },
)

/** Keeps the half-filled form across configuration changes and process death. */
private val ManualServerSaver = Saver<ManualServer, String>(
    save = { Json.encodeToString(ManualServer.serializer(), it) },
    restore = { runCatching { Json.decodeFromString(ManualServer.serializer(), it) }.getOrNull() },
)
