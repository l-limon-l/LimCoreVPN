package com.limcore.vpn.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ConnectionMode
import com.limcore.vpn.data.FragmentSettings
import com.limcore.vpn.data.IpMode
import com.limcore.vpn.data.PerAppMode
import com.limcore.vpn.data.ThemeMode
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.TextInputDialog

enum class SettingsRoute { MAIN, LANGUAGE, INTERFACE, PER_APP, PING, URL_SCHEMES, ABOUT, LOGS, VPN, INBOUNDS, ROUTING, SUBSCRIPTIONS, STATISTICS, FAQ }

@Composable
fun languageLabel(language: AppLanguage) = when (language) {
    AppLanguage.AUTO -> stringResource(R.string.language_auto)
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
 * Main settings list following the design: Interface, Tunnel, Advanced, Other, Information.
 * [onSettingsChanged] is called after options that affect a running connection.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    appVersion: String,
    onOpen: (SettingsRoute) -> Unit,
    onBack: () -> Unit,
    onSettingsChanged: () -> Unit,
    onFullReset: () -> Unit,
) {
    val connectionMode by settings.connectionMode.state.collectAsStateWithLifecycle()
    val logLevel by settings.coreLogLevel.state.collectAsStateWithLifecycle()
    var confirmFullReset by remember { mutableStateOf(false) }
    val language by settings.language.state.collectAsStateWithLifecycle()
    val theme by settings.theme.state.collectAsStateWithLifecycle()
    val perAppMode by settings.perAppMode.state.collectAsStateWithLifecycle()
    val fragment by settings.fragment.state.collectAsStateWithLifecycle()
    val mux by settings.mux.state.collectAsStateWithLifecycle()
    val xrayTun by settings.xrayTun.state.collectAsStateWithLifecycle()
    val autostart by settings.autostart.state.collectAsStateWithLifecycle()
    val ipMode by settings.ipMode.state.collectAsStateWithLifecycle()
    val allowLan by settings.allowLan.state.collectAsStateWithLifecycle()
    val routing by settings.routing.state.collectAsStateWithLifecycle()
    val routingName = routing.active?.name ?: stringResource(R.string.routing_none)
    var confirmReset by remember { mutableStateOf(false) }

    SettingsPage(stringResource(R.string.settings), onBack) {
        SectionTitle(stringResource(R.string.section_interface))
        SettingsGroup {
            NavigationRow(stringResource(R.string.language), languageLabel(language)) { onOpen(SettingsRoute.LANGUAGE) }
            ChoiceRow(
                title = stringResource(R.string.theme),
                options = ThemeMode.entries,
                selected = theme,
                label = { themeLabel(it) },
                onSelect = { settings.theme.set(it) },
            )
            NavigationRow(stringResource(R.string.interface_settings)) { onOpen(SettingsRoute.INTERFACE) }
        }

        SectionTitle(stringResource(R.string.section_tunnel))
        SettingsGroup {
            ChoiceRow(
                title = stringResource(R.string.connection_mode),
                options = ConnectionMode.entries,
                selected = connectionMode,
                label = { stringResource(if (it == ConnectionMode.VPN) R.string.mode_vpn else R.string.mode_proxy) },
                onSelect = {
                    settings.connectionMode.set(it)
                    onSettingsChanged()
                },
            )
            NavigationRow(stringResource(R.string.routing), routingName) { onOpen(SettingsRoute.ROUTING) }
            NavigationRow(stringResource(R.string.per_app_proxy), perAppModeLabel(perAppMode)) {
                onOpen(SettingsRoute.PER_APP)
            }
            FragmentRows(fragment) {
                settings.fragment.set(it)
                onSettingsChanged()
            }
            SwitchRow(stringResource(R.string.mux), mux, stringResource(R.string.mux_hint)) {
                settings.mux.set(it)
                onSettingsChanged()
            }
            ChoiceRow(
                title = stringResource(R.string.ip_mode),
                options = IpMode.entries,
                selected = ipMode,
                label = { stringResource(if (it == IpMode.IPV4) R.string.ip_mode_v4 else R.string.ip_mode_dual) },
                onSelect = {
                    settings.ipMode.set(it)
                    onSettingsChanged()
                },
            )
            NavigationRow(stringResource(R.string.inbounds)) { onOpen(SettingsRoute.INBOUNDS) }
            SwitchRow(stringResource(R.string.xray_tun), xrayTun, stringResource(R.string.xray_tun_hint)) {
                settings.xrayTun.set(it)
                onSettingsChanged()
            }
        }

        SectionTitle(stringResource(R.string.section_advanced))
        SettingsGroup {
            NavigationRow(stringResource(R.string.vpn_settings)) { onOpen(SettingsRoute.VPN) }
            NavigationRow(stringResource(R.string.subscriptions)) { onOpen(SettingsRoute.SUBSCRIPTIONS) }
            NavigationRow(stringResource(R.string.ping)) { onOpen(SettingsRoute.PING) }
            SwitchRow(stringResource(R.string.allow_lan), allowLan, stringResource(R.string.allow_lan_main_hint)) {
                settings.allowLan.set(it)
                // LAN access needs the local proxy.
                if (it) settings.localSocks.set(true)
                onSettingsChanged()
            }
            SwitchRow(stringResource(R.string.autostart), autostart, stringResource(R.string.autostart_hint)) {
                settings.autostart.set(it)
            }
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
            NavigationRow(stringResource(R.string.reset_settings), danger = true) { confirmReset = true }
            NavigationRow(stringResource(R.string.full_reset), danger = true) { confirmFullReset = true }
        }
        if (connectionMode == ConnectionMode.PROXY) {
            HintText(stringResource(R.string.mode_proxy_hint))
        }

        SectionTitle(stringResource(R.string.section_info))
        SettingsGroup {
            NavigationRow("FAQ") { onOpen(SettingsRoute.FAQ) }
            NavigationRow(stringResource(R.string.url_schemes)) { onOpen(SettingsRoute.URL_SCHEMES) }
            NavigationRow(stringResource(R.string.about), appVersion, monoValue = true) { onOpen(SettingsRoute.ABOUT) }
        }
    }

    if (confirmFullReset) {
        ConfirmDialog(
            title = stringResource(R.string.full_reset_confirm),
            text = stringResource(R.string.full_reset_hint),
            confirmLabel = R.string.reset,
            onConfirm = {
                confirmFullReset = false
                onFullReset()
            },
            onDismiss = { confirmFullReset = false },
        )
    }

    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.reset_settings_confirm),
            text = stringResource(R.string.reset_settings_hint),
            confirmLabel = R.string.reset,
            onConfirm = {
                confirmReset = false
                settings.reset()
                onSettingsChanged()
            },
            onDismiss = { confirmReset = false },
        )
    }
}

@Composable
fun themeLabel(mode: ThemeMode) = stringResource(
    when (mode) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.DARK -> R.string.theme_dark
        ThemeMode.LIGHT -> R.string.theme_light
    },
)

private enum class FragmentField { LENGTH, INTERVAL, MAX_SPLIT }

/** The design's fragmentation block: a switch that expands into its parameters. */
@Composable
private fun FragmentRows(fragment: FragmentSettings, onChange: (FragmentSettings) -> Unit) {
    var editing by remember { mutableStateOf<FragmentField?>(null) }
    SwitchRow(stringResource(R.string.fragment), fragment.enabled, stringResource(R.string.fragment_hint)) {
        onChange(fragment.copy(enabled = it))
    }
    if (!fragment.enabled) return

    val packetOptions = listOf("tlshello", "1-3")
    SegmentedRow(
        title = stringResource(R.string.fragment_packets),
        options = packetOptions,
        selected = fragment.packets.takeIf { it in packetOptions } ?: "tlshello",
        label = { it },
        onSelect = { onChange(fragment.copy(packets = it)) },
    )
    ValueChipRow(stringResource(R.string.fragment_length), stringResource(R.string.fragment_length_hint), fragment.length) {
        editing = FragmentField.LENGTH
    }
    ValueChipRow(stringResource(R.string.fragment_interval), stringResource(R.string.fragment_interval_hint), fragment.interval) {
        editing = FragmentField.INTERVAL
    }
    ValueChipRow(stringResource(R.string.fragment_max_split), null, fragment.maxSplit) {
        editing = FragmentField.MAX_SPLIT
    }
    SwitchRow(stringResource(R.string.fragment_noises), fragment.noises, stringResource(R.string.fragment_noises_hint)) {
        onChange(fragment.copy(noises = it))
    }

    editing?.let { field ->
        val (title, current) = when (field) {
            FragmentField.LENGTH -> R.string.fragment_length to fragment.length
            FragmentField.INTERVAL -> R.string.fragment_interval to fragment.interval
            FragmentField.MAX_SPLIT -> R.string.fragment_max_split to fragment.maxSplit
        }
        TextInputDialog(
            title = title,
            label = R.string.range_hint,
            multiline = false,
            initial = current,
            confirmLabel = R.string.save,
            onDismiss = { editing = null },
            onConfirm = { input ->
                editing = null
                val value = input.trim()
                if (RANGE.matches(value)) {
                    onChange(
                        when (field) {
                            FragmentField.LENGTH -> fragment.copy(length = value)
                            FragmentField.INTERVAL -> fragment.copy(interval = value)
                            FragmentField.MAX_SPLIT -> fragment.copy(maxSplit = value)
                        },
                    )
                }
            },
        )
    }
}

/** "50-100" or "10". */
private val RANGE = Regex("""\d{1,5}(-\d{1,5})?""")
