package com.limcore.desktop.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.Composable
import com.limcore.desktop.ui.drillTransition
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.data.DesktopSettings
import com.limcore.desktop.data.TunnelMode
import com.limcore.desktop.ui.ConfirmDialog
import com.limcore.desktop.ui.DropdownRow
import com.limcore.desktop.ui.Group
import com.limcore.desktop.ui.Hint
import com.limcore.desktop.ui.NavRow
import com.limcore.desktop.ui.Page
import com.limcore.desktop.ui.RowDivider
import com.limcore.desktop.ui.SectionLabel
import com.limcore.desktop.ui.SwitchRow
import com.limcore.desktop.ui.TextRow
import com.limcore.desktop.ui.tr
import com.limcore.desktop.ui.tunnelModeLabel
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.IpMode
import com.limcore.vpn.data.ThemeMode

sealed interface SettingsRoute {
    data object Main : SettingsRoute
    data object Routing : SettingsRoute
    data object Inbounds : SettingsRoute
    data object Advanced : SettingsRoute
    data object Subscriptions : SettingsRoute
    data object Ping : SettingsRoute
    data object Fragmentation : SettingsRoute
}

@Composable
fun SettingsScreen(app: DesktopApp, route: SettingsRoute, navigate: (SettingsRoute) -> Unit) {
    val back = { navigate(SettingsRoute.Main) }
    AnimatedContent(
        targetState = route,
        transitionSpec = { drillTransition(forward = targetState != SettingsRoute.Main) },
    ) { current -> SettingsPage(app, current, navigate, back) }
}

@Composable
private fun SettingsPage(app: DesktopApp, route: SettingsRoute, navigate: (SettingsRoute) -> Unit, back: () -> Unit) {
    when (route) {
        SettingsRoute.Main -> MainSettings(app, navigate)
        SettingsRoute.Routing -> RoutingSettings(app, back)
        SettingsRoute.Inbounds -> InboundsSettings(app, back)
        SettingsRoute.Advanced -> AdvancedSettings(app, back)
        SettingsRoute.Subscriptions -> SubscriptionSettings(app, back)
        SettingsRoute.Ping -> PingSettings(app, back)
        SettingsRoute.Fragmentation -> FragmentationSettings(app, back)
    }
}

/** Reads a setting as Compose state. */
@Composable
fun <T> AppSettings.Pref<T>.collect(): T = state.collectAsState().value

@Composable
fun <T> DesktopSettings.Pref<T>.collect(): T = state.collectAsState().value

@Composable
private fun MainSettings(app: DesktopApp, navigate: (SettingsRoute) -> Unit) {
    val s = app.settings
    val d = app.desktop
    var confirmReset by remember { mutableStateOf(false) }
    val reconnect = { app.connection.reconnectIfActive() }

    Page(tr("Настройки", "Settings")) {
        SectionLabel(tr("Настройки интерфейса", "Interface"))
        Group {
            DropdownRow(tr("Язык", "Language"), AppLanguage.entries, s.language.collect(), {
                when (it) {
                    AppLanguage.AUTO -> tr("Системный", "System")
                    AppLanguage.ENGLISH -> "English"
                    AppLanguage.RUSSIAN -> "Русский"
                }
            }) { s.language.set(it) }
            RowDivider()
            DropdownRow(tr("Тема", "Theme"), ThemeMode.entries, s.theme.collect(), {
                when (it) {
                    ThemeMode.SYSTEM -> tr("Системная", "System")
                    ThemeMode.DARK -> tr("Тёмная", "Dark")
                    ThemeMode.LIGHT -> tr("Светлая", "Light")
                }
            }) { s.theme.set(it) }
            RowDivider()
            DropdownRow(tr("Масштаб интерфейса", "Interface scale"), DesktopSettings.UI_SCALES, d.uiScale.collect(), { "$it%" }) {
                d.uiScale.set(it)
            }
        }

        SectionLabel(tr("Настройки туннеля", "Tunnel"))
        Group {
            DropdownRow(tr("Режим подключения", "Connection mode"), TunnelMode.entries, d.tunnelMode.collect(), { tunnelModeLabel(it) }) {
                app.setTunnelMode(it)
            }
            RowDivider()
            val routing = s.routing.collect()
            NavRow(tr("Правила маршрутизации", "Routing rules"), routing.active?.name ?: tr("Выключено", "Off")) { navigate(SettingsRoute.Routing) }
            RowDivider()
            val fragment = s.fragment.collect()
            SwitchRow(tr("Включить фрагментацию", "Fragmentation"), fragment.enabled) {
                s.fragment.set(fragment.copy(enabled = it))
                reconnect()
            }
            RowDivider()
            NavRow(tr("Параметры фрагментации и шума", "Fragmentation and noise options")) { navigate(SettingsRoute.Fragmentation) }
            RowDivider()
            val mux = s.mux.collect()
            SwitchRow(tr("Включить мультиплексор", "Multiplexing (mux)"), mux.enabled) {
                s.mux.set(mux.copy(enabled = it))
                reconnect()
            }
            RowDivider()
            DropdownRow(tr("Предпочитаемый тип IP", "Preferred IP"), IpMode.entries, s.ipMode.collect(), {
                when (it) {
                    IpMode.IPV4 -> "IPv4"
                    IpMode.IPV4_IPV6 -> "IPv4 + IPv6"
                }
            }) {
                s.ipMode.set(it)
                reconnect()
            }
            RowDivider()
            val inbounds = listOfNotNull(
                "SOCKS ${s.localSocksPort.collect()}".takeIf { s.localSocks.collect() },
                "HTTP ${s.localHttpPort.collect()}".takeIf { s.localHttp.collect() },
            ).joinToString(", ").ifEmpty { tr("Отключено", "Off") }
            NavRow("Inbounds", inbounds) { navigate(SettingsRoute.Inbounds) }
        }

        SectionLabel(tr("Дополнительные настройки", "More"))
        Group {
            NavRow(tr("Дополнительные настройки", "Advanced settings")) { navigate(SettingsRoute.Advanced) }
            RowDivider()
            NavRow(tr("Подписки", "Subscriptions")) { navigate(SettingsRoute.Subscriptions) }
            RowDivider()
            NavRow(tr("Пинг", "Ping")) { navigate(SettingsRoute.Ping) }
            RowDivider()
            SwitchRow(tr("Разрешить подключения из LAN", "Allow LAN connections"), s.allowLan.collect()) {
                s.allowLan.set(it)
                reconnect()
            }
        }

        SectionLabel(tr("Другие", "Other"))
        Group {
            NavRow(tr("Сброс", "Reset"), danger = true) { confirmReset = true }
        }
        Hint(tr("Сброс возвращает настройки по умолчанию; серверы и подписки остаются.", "Reset restores default settings; servers and subscriptions stay."))
    }

    if (confirmReset) {
        ConfirmDialog(
            title = tr("Сбросить настройки?", "Reset settings?"),
            text = tr("Все настройки вернутся к значениям по умолчанию.", "All settings go back to their defaults."),
            confirm = tr("Сбросить", "Reset"),
            onDismiss = { confirmReset = false },
        ) {
            confirmReset = false
            s.reset()
            app.desktop.reset()
            app.syncConnectionMode()
            app.connection.reconnectIfActive()
        }
    }
}

@Composable
private fun FragmentationSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val f = s.fragment.collect()
    val mux = s.mux.collect()
    fun update(change: (com.limcore.vpn.data.FragmentSettings) -> com.limcore.vpn.data.FragmentSettings) {
        s.fragment.set(change(s.fragment.value))
        app.connection.reconnectIfActive()
    }
    Page(tr("Фрагментация", "Fragmentation"), parent = tr("Настройки", "Settings"), onParent = back) {
        SectionLabel(tr("Фрагментация TLS", "TLS fragmentation"))
        Group {
            SwitchRow(tr("Включить фрагментацию", "Fragmentation"), f.enabled) { v -> update { it.copy(enabled = v) } }
            RowDivider()
            TextRow(tr("Пакеты", "Packets"), f.packets, subtitle = "tlshello, 1-3") { v -> update { it.copy(packets = v) } }
            RowDivider()
            TextRow(tr("Длина", "Length"), f.length) { v -> update { it.copy(length = v) } }
            RowDivider()
            TextRow(tr("Интервал, мс", "Interval, ms"), f.interval) { v -> update { it.copy(interval = v) } }
            RowDivider()
            TextRow("Max split", f.maxSplit) { v -> update { it.copy(maxSplit = v) } }
        }
        SectionLabel(tr("Шум UDP", "UDP noise"))
        Group {
            SwitchRow(tr("Включить шум", "Noise"), f.noises) { v -> update { it.copy(noises = v) } }
            RowDivider()
            DropdownRow(tr("Тип", "Type"), com.limcore.vpn.data.FragmentSettings.NOISE_TYPES, f.noiseType, { it }) { v -> update { it.copy(noiseType = v) } }
            RowDivider()
            TextRow(tr("Пакет", "Packet"), f.noisePacket) { v -> update { it.copy(noisePacket = v) } }
            RowDivider()
            TextRow(tr("Задержка, мс", "Delay, ms"), f.noiseDelay) { v -> update { it.copy(noiseDelay = v) } }
        }
        SectionLabel(tr("Мультиплексор", "Mux"))
        Group {
            TextRow(tr("TCP-соединений", "TCP connections"), mux.concurrency.toString(), subtitle = "-1…1024") { v ->
                v.toIntOrNull()?.coerceIn(-1, 1024)?.let { s.mux.set(s.mux.value.copy(concurrency = it)) }
            }
            RowDivider()
            TextRow(tr("XUDP-соединений", "XUDP connections"), mux.xudpConcurrency.toString()) { v ->
                v.toIntOrNull()?.coerceIn(-1, 1024)?.let { s.mux.set(s.mux.value.copy(xudpConcurrency = it)) }
            }
            RowDivider()
            DropdownRow("QUIC", com.limcore.vpn.data.MuxSettings.QUIC_MODES, mux.xudpProxyUDP443, { it }) {
                s.mux.set(s.mux.value.copy(xudpProxyUDP443 = it))
            }
        }
        Hint(tr("Мультиплексор не применяется к XTLS Vision, XHTTP и Hysteria.", "Mux is not used with XTLS Vision, XHTTP and Hysteria."))
    }
}
