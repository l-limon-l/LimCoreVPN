package com.limcore.vpn.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.FragmentSettings
import com.limcore.vpn.data.InboundAuth
import com.limcore.vpn.data.MuxSettings
import com.limcore.vpn.data.IpMode
import com.limcore.vpn.data.PerAppMode
import com.limcore.vpn.data.ThemeMode
import com.limcore.vpn.data.ErrorReports
import com.limcore.vpn.telemetry.Telemetry
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.morph.MorphIcon
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import com.limcore.vpn.ui.TextInputDialog
import com.limcore.vpn.xray.XrayConfigBuilder

enum class SettingsRoute {
    MAIN, LANGUAGE, INTERFACE, COLORS, PER_APP, PING, URL_SCHEMES, ABOUT, LOGS, VPN, INBOUNDS, ROUTING, SUBSCRIPTIONS, STATISTICS, FAQ, RESET, MEME,
}

@Composable
fun languageLabel(language: AppLanguage) = when (language) {
    AppLanguage.AUTO -> "Auto"
    AppLanguage.ENGLISH -> "English"
    AppLanguage.RUSSIAN -> "Русский"
}

@Composable
fun perAppModeLabel(mode: PerAppMode) = stringResource(
    when (mode) {
        PerAppMode.OFF -> R.string.per_app_off
        PerAppMode.ON -> R.string.per_app_on
        PerAppMode.BYPASS -> R.string.per_app_bypass
    },
)

/**
 * Main settings in Happ's order: interface, tunnel (routing, per-app, fragmentation, noises,
 * mux, IP type, inbounds, Xray TUN), advanced (VPN, subscriptions, ping, LAN, ports,
 * autostart), other (statistics, logs, core logs, reset) and information.
 * [onSettingsChanged] is called after options that affect a running connection.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    appVersion: String,
    onOpen: (SettingsRoute) -> Unit,
    onBack: () -> Unit,
    onSettingsChanged: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val logLevel by settings.coreLogLevel.state.collectAsStateWithLifecycle()
    val usageStats by settings.telemetryUsage.state.collectAsStateWithLifecycle()
    val errorReports by settings.telemetryErrors.state.collectAsStateWithLifecycle()
    val language by settings.language.state.collectAsStateWithLifecycle()
    val theme by settings.theme.state.collectAsStateWithLifecycle()
    val perAppMode by settings.perAppMode.state.collectAsStateWithLifecycle()
    val fragment by settings.fragment.state.collectAsStateWithLifecycle()
    val mux by settings.mux.state.collectAsStateWithLifecycle()
    val byedpi by settings.byedpi.state.collectAsStateWithLifecycle()
    val byedpiArgs by settings.byedpiArgs.state.collectAsStateWithLifecycle()
    val xrayTun by settings.xrayTun.state.collectAsStateWithLifecycle()
    val tunMtu by settings.vpnMtu.state.collectAsStateWithLifecycle()
    val autostart by settings.autostart.state.collectAsStateWithLifecycle()
    val ipMode by settings.ipMode.state.collectAsStateWithLifecycle()
    val allowLan by settings.allowLan.state.collectAsStateWithLifecycle()
    val socksPort by settings.localSocksPort.state.collectAsStateWithLifecycle()
    val httpPort by settings.localHttpPort.state.collectAsStateWithLifecycle()
    val socks by settings.localSocks.state.collectAsStateWithLifecycle()
    val http by settings.localHttp.state.collectAsStateWithLifecycle()
    val socksAuth by settings.socksAuth.state.collectAsStateWithLifecycle()
    val httpAuth by settings.httpAuth.state.collectAsStateWithLifecycle()
    val routing by settings.routing.state.collectAsStateWithLifecycle()
    val routingName = routing.active?.name ?: stringResource(R.string.routing_none)
    var editing by remember { mutableStateOf<Field?>(null) }
    val copied = stringResource(R.string.copied)
    // What was copied last: its copy mark turns into a tick for a moment.
    var justCopied by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(justCopied) {
        if (justCopied != null) {
            delay(1400)
            justCopied = null
        }
    }
    val copy: (String) -> Unit = { text ->
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LimCore", text))
        justCopied = text
        onMessage(copied)
    }
    fun setFragment(value: FragmentSettings) {
        settings.fragment.set(value)
        onSettingsChanged()
    }
    fun setMux(value: MuxSettings) {
        settings.mux.set(value)
        onSettingsChanged()
    }

    SettingsPage(stringResource(R.string.settings), onBack) {
        SectionTitle(stringResource(R.string.section_interface))
        SettingsGroup {
            NavigationRow(stringResource(R.string.language)) { onOpen(SettingsRoute.LANGUAGE) }
            ChoiceRow(
                title = stringResource(R.string.theme),
                options = ThemeMode.entries,
                selected = theme,
                label = { themeLabel(it) },
                onSelect = { settings.theme.set(it) },
            )
            NavigationRow(stringResource(R.string.colors)) { onOpen(SettingsRoute.COLORS) }
            NavigationRow(stringResource(R.string.interface_settings)) { onOpen(SettingsRoute.INTERFACE) }
            NavigationRow(stringResource(R.string.meme_settings)) { onOpen(SettingsRoute.MEME) }
        }

        SectionTitle(stringResource(R.string.section_tunnel))
        SettingsGroup {
            NavigationRow(stringResource(R.string.routing), routingName.takeIf { routing.active != null }) {
                onOpen(SettingsRoute.ROUTING)
            }
            NavigationRow(stringResource(R.string.per_app_proxy), perAppModeLabel(perAppMode).takeIf { perAppMode != PerAppMode.OFF }) {
                onOpen(SettingsRoute.PER_APP)
            }
            SwitchRow(stringResource(R.string.fragment), fragment.enabled, stringResource(R.string.fragment_hint)) {
                setFragment(fragment.copy(enabled = it))
            }
            ExpandableRows(fragment.enabled) {
                ChoiceRow(
                    title = stringResource(R.string.fragment_packets),
                    options = listOf("tlshello", "1-3"),
                    selected = fragment.packets,
                    label = { it },
                    onSelect = { setFragment(fragment.copy(packets = it)) },
                )
                ValueRow(stringResource(R.string.fragment_length), fragment.length) { editing = Field.FRAG_LENGTH }
                ValueRow(stringResource(R.string.fragment_interval), fragment.interval) { editing = Field.FRAG_INTERVAL }
                ValueRow(stringResource(R.string.fragment_max_split), fragment.maxSplit) { editing = Field.FRAG_SPLIT }
            }
            SwitchRow(stringResource(R.string.fragment_noises), fragment.noises) { setFragment(fragment.copy(noises = it)) }
            ExpandableRows(fragment.noises) {
                ChoiceRow(
                    title = stringResource(R.string.noise_type),
                    options = FragmentSettings.NOISE_TYPES,
                    selected = fragment.noiseType,
                    label = { it },
                    onSelect = { setFragment(fragment.copy(noiseType = it)) },
                )
                ValueRow(stringResource(R.string.noise_packet), fragment.noisePacket) { editing = Field.NOISE_PACKET }
                ValueRow(stringResource(R.string.noise_delay), fragment.noiseDelay) { editing = Field.NOISE_DELAY }
            }
            SwitchRow(stringResource(R.string.byedpi), byedpi, stringResource(R.string.byedpi_hint)) {
                settings.byedpi.set(it)
                onSettingsChanged()
            }
            ExpandableRows(byedpi) {
                ValueRow(stringResource(R.string.byedpi_args), byedpiArgs) { editing = Field.BYEDPI_ARGS }
            }
            SwitchRow(stringResource(R.string.mux), mux.enabled, stringResource(R.string.mux_hint)) { setMux(mux.copy(enabled = it)) }
            ExpandableRows(mux.enabled) {
                ValueRow(stringResource(R.string.mux_tcp), mux.concurrency.toString(), stringResource(R.string.mux_range)) {
                    editing = Field.MUX_TCP
                }
                ValueRow(stringResource(R.string.mux_xudp), mux.xudpConcurrency.toString(), stringResource(R.string.mux_range)) {
                    editing = Field.MUX_XUDP
                }
                ChoiceRow(
                    title = stringResource(R.string.mux_quic),
                    options = MuxSettings.QUIC_MODES,
                    selected = mux.xudpProxyUDP443,
                    label = { it },
                    onSelect = { setMux(mux.copy(xudpProxyUDP443 = it)) },
                )
            }
            ChoiceRow(
                title = stringResource(R.string.ip_mode),
                options = IpMode.entries,
                selected = ipMode,
                label = {
                    stringResource(
                        when (it) {
                            IpMode.IPV4 -> R.string.ip_mode_v4
                            IpMode.IPV6 -> R.string.ip_mode_v6
                            IpMode.IPV4_IPV6 -> R.string.ip_mode_dual
                        },
                    )
                },
                onSelect = {
                    settings.ipMode.set(it)
                    onSettingsChanged()
                },
            )
            NavigationRow(stringResource(R.string.inbounds)) { onOpen(SettingsRoute.INBOUNDS) }
            SwitchRow(stringResource(R.string.xray_tun), xrayTun) {
                settings.xrayTun.set(it)
                onSettingsChanged()
            }
            ExpandableRows(xrayTun) {
                ValueRow(
                    stringResource(R.string.xray_tun_mtu),
                    (tunMtu.takeIf { it > 0 } ?: XrayConfigBuilder.TUN_MTU).toString(),
                    stringResource(R.string.mtu_range),
                ) { editing = Field.TUN_MTU }
            }
        }

        SectionTitle(stringResource(R.string.section_advanced))
        SettingsGroup {
            NavigationRow(stringResource(R.string.vpn_settings)) { onOpen(SettingsRoute.VPN) }
            NavigationRow(stringResource(R.string.subscriptions)) { onOpen(SettingsRoute.SUBSCRIPTIONS) }
            NavigationRow(stringResource(R.string.ping)) { onOpen(SettingsRoute.PING) }
            val open = (socks && socksAuth == InboundAuth.DISABLED) || (http && httpAuth == InboundAuth.DISABLED)
            SwitchRow(
                stringResource(R.string.allow_lan),
                allowLan,
                stringResource(R.string.lan_auth_warning).takeIf { allowLan && open },
            ) {
                settings.allowLan.set(it)
                // LAN access needs a local inbound.
                if (it && !socks && !http) settings.localSocks.set(true)
                onSettingsChanged()
            }
            ExpandableRows(allowLan) {
                val ip = remember { lanAddresses().firstOrNull().orEmpty() }
                ValueRow(stringResource(R.string.current_ip), ip.ifEmpty { "—" }) { if (ip.isNotEmpty()) copy(ip) }
                if (socks) {
                    ValueRow(stringResource(R.string.socks_port), socksPort.toString(), trailing = { CopyMark(justCopied == socksPort.toString()) }) {
                        copy(socksPort.toString())
                    }
                }
                if (http) {
                    ValueRow(stringResource(R.string.http_port), httpPort.toString(), trailing = { CopyMark(justCopied == httpPort.toString()) }) {
                        copy(httpPort.toString())
                    }
                }
            }
            SwitchRow(stringResource(R.string.autostart), autostart) { settings.autostart.set(it) }
        }

        SectionTitle(stringResource(R.string.section_other))
        SettingsGroup {
            NavigationRow(stringResource(R.string.statistics)) { onOpen(SettingsRoute.STATISTICS) }
            NavigationRow(stringResource(R.string.logs)) { onOpen(SettingsRoute.LOGS) }
            ChoiceRow(
                title = stringResource(R.string.core_log_level),
                options = AppSettings.LOG_LEVELS,
                selected = logLevel,
                label = { it },
                onSelect = {
                    settings.coreLogLevel.set(it)
                    onSettingsChanged()
                },
            )
            if (Telemetry.ENDPOINT.isNotBlank()) {
                SwitchRow(stringResource(R.string.telemetry_usage), usageStats, stringResource(R.string.telemetry_usage_hint)) {
                    settings.telemetryUsage.set(it)
                }
                ChoiceRow(
                    title = stringResource(R.string.telemetry_errors),
                    options = ErrorReports.entries,
                    selected = errorReports,
                    label = { errorReportsLabel(it) },
                    onSelect = settings.telemetryErrors::set,
                )
            }
            NavigationRow(stringResource(R.string.reset_title), danger = true) { onOpen(SettingsRoute.RESET) }
        }

        SectionTitle(stringResource(R.string.section_info))
        SettingsGroup {
            NavigationRow("FAQ") { onOpen(SettingsRoute.FAQ) }
            NavigationRow(stringResource(R.string.url_schemes)) { onOpen(SettingsRoute.URL_SCHEMES) }
            NavigationRow(stringResource(R.string.about), appVersion, monoValue = true) { onOpen(SettingsRoute.ABOUT) }
        }
    }

    editing?.let { field ->
        val (title, current) = when (field) {
            Field.FRAG_LENGTH -> R.string.fragment_length to fragment.length
            Field.FRAG_INTERVAL -> R.string.fragment_interval to fragment.interval
            Field.FRAG_SPLIT -> R.string.fragment_max_split to fragment.maxSplit
            Field.NOISE_PACKET -> R.string.noise_packet to fragment.noisePacket
            Field.NOISE_DELAY -> R.string.noise_delay to fragment.noiseDelay
            Field.MUX_TCP -> R.string.mux_tcp to mux.concurrency.toString()
            Field.MUX_XUDP -> R.string.mux_xudp to mux.xudpConcurrency.toString()
            Field.TUN_MTU -> R.string.xray_tun_mtu to (tunMtu.takeIf { it > 0 } ?: XrayConfigBuilder.TUN_MTU).toString()
            Field.BYEDPI_ARGS -> R.string.byedpi_args to byedpiArgs
        }
        val invalid = stringResource(R.string.invalid_value)
        TextInputDialog(
            title = title,
            label = when (field) {
                Field.MUX_TCP, Field.MUX_XUDP -> R.string.mux_range
                Field.TUN_MTU -> R.string.mtu_range
                Field.NOISE_PACKET -> R.string.noise_packet
                Field.BYEDPI_ARGS -> R.string.byedpi_args_hint
                else -> R.string.range_hint
            },
            multiline = false,
            initial = current,
            confirmLabel = R.string.save,
            onDismiss = { editing = null },
            onConfirm = { input ->
                editing = null
                val value = input.trim()
                val number = value.toIntOrNull()
                val ok = when (field) {
                    Field.FRAG_LENGTH -> RANGE.matches(value).also { if (it) setFragment(fragment.copy(length = value)) }
                    Field.FRAG_INTERVAL -> RANGE.matches(value).also { if (it) setFragment(fragment.copy(interval = value)) }
                    Field.FRAG_SPLIT -> RANGE.matches(value).also { if (it) setFragment(fragment.copy(maxSplit = value)) }
                    Field.NOISE_DELAY -> RANGE.matches(value).also { if (it) setFragment(fragment.copy(noiseDelay = value)) }
                    Field.NOISE_PACKET -> {
                        val valid = value.isNotEmpty() && (fragment.noiseType != "rand" || RANGE.matches(value))
                        valid.also { if (it) setFragment(fragment.copy(noisePacket = value)) }
                    }
                    Field.MUX_TCP -> (number != null && number in -1..1024).also { if (it) setMux(mux.copy(concurrency = number!!)) }
                    Field.MUX_XUDP -> (number != null && number in -1..1024).also { if (it) setMux(mux.copy(xudpConcurrency = number!!)) }
                    Field.BYEDPI_ARGS -> {
                        settings.byedpiArgs.set(value.ifEmpty { AppSettings.DEFAULT_BYEDPI_ARGS })
                        onSettingsChanged()
                        true
                    }
                    Field.TUN_MTU -> (number != null && number in 68..65535).also {
                        if (it) {
                            settings.vpnMtu.set(number!!)
                            onSettingsChanged()
                        }
                    }
                }
                if (!ok) onMessage(invalid)
            },
        )
    }
}

@Composable
private fun CopyMark(done: Boolean) {
    MorphIcon(if (done) LucideIcons.Check else LucideIcons.Copy, null, size = 16.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

private enum class Field { FRAG_LENGTH, FRAG_INTERVAL, FRAG_SPLIT, NOISE_PACKET, NOISE_DELAY, MUX_TCP, MUX_XUDP, TUN_MTU, BYEDPI_ARGS }

/** "50-100" or "10". */
private val RANGE = Regex("""\d{1,5}(-\d{1,5})?""")

/** Happ's "Reset": settings only, or everything (the app closes). */
@Composable
fun ResetScreen(onBack: () -> Unit, onResetSettings: () -> Unit, onFullReset: () -> Unit) {
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    SettingsPage(stringResource(R.string.reset_title), onBack) {
        SectionTitle(stringResource(R.string.reset_title))
        SettingsGroup {
            NavigationRow(stringResource(R.string.reset_settings), danger = true) { confirm = false }
        }
        HintText(stringResource(R.string.reset_settings_description))
        Spacer(Modifier.height(8.dp))
        SettingsGroup {
            NavigationRow(stringResource(R.string.full_reset), danger = true) { confirm = true }
        }
        HintText(stringResource(R.string.full_reset_description))
    }
    confirm?.let { full ->
        ConfirmDialog(
            title = stringResource(if (full) R.string.full_reset_confirm else R.string.reset_settings_confirm),
            text = stringResource(if (full) R.string.full_reset_hint else R.string.reset_settings_hint),
            confirmLabel = R.string.reset,
            onConfirm = {
                confirm = null
                if (full) onFullReset() else onResetSettings()
            },
            onDismiss = { confirm = null },
        )
    }
}

@Composable
fun errorReportsLabel(mode: ErrorReports) = stringResource(
    when (mode) {
        ErrorReports.ASK -> R.string.telemetry_errors_ask
        ErrorReports.ALWAYS -> R.string.telemetry_errors_always
        ErrorReports.NEVER -> R.string.telemetry_errors_never
    },
)

@Composable
fun themeLabel(mode: ThemeMode) = stringResource(
    when (mode) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.DARK -> R.string.theme_dark
        ThemeMode.LIGHT -> R.string.theme_light
    },
)

