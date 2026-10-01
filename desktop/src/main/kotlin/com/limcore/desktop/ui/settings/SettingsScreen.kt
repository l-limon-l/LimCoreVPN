package com.limcore.desktop.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.CoreClient
import com.limcore.desktop.core.ServiceManager
import com.limcore.desktop.data.DesktopSettings
import com.limcore.desktop.system.SystemProxy
import com.limcore.desktop.ui.smoothWheel
import com.limcore.desktop.ui.ConfirmDialog
import com.limcore.desktop.ui.DropdownRow
import com.limcore.desktop.ui.Group
import com.limcore.desktop.ui.Hint
import com.limcore.desktop.ui.IconAction
import com.limcore.desktop.ui.LucideIcons
import com.limcore.desktop.ui.NavRow
import com.limcore.desktop.ui.NumberRow
import com.limcore.desktop.ui.Page
import com.limcore.desktop.ui.RadioRow
import com.limcore.desktop.ui.RowDivider
import com.limcore.desktop.ui.SectionLabel
import com.limcore.desktop.ui.SwitchRow
import com.limcore.desktop.ui.TextRow
import com.limcore.desktop.ui.Unfold
import com.limcore.desktop.ui.drillTransition
import com.limcore.desktop.ui.tr
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.FragmentSettings
import com.limcore.vpn.data.IpMode
import com.limcore.vpn.data.MuxSettings
import com.limcore.vpn.data.PerAppMode
import com.limcore.vpn.data.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings pages, laid out as Happ's. */
sealed interface SettingsRoute {
    data object Main : SettingsRoute
    data object Interface : SettingsRoute
    data object Routing : SettingsRoute
    data object PerApp : SettingsRoute
    data object Inbounds : SettingsRoute
    data object Advanced : SettingsRoute
    data object Subscriptions : SettingsRoute
    data object Ping : SettingsRoute
    data object Reset : SettingsRoute
    data object UrlSchemes : SettingsRoute
}

/** Where a settings row leads outside the settings (Logs, About). */
enum class SettingsExit { LOGS, ABOUT }

@Composable
fun SettingsScreen(app: DesktopApp, route: SettingsRoute, navigate: (SettingsRoute) -> Unit, leave: (SettingsExit) -> Unit) {
    val back = { navigate(SettingsRoute.Main) }
    AnimatedContent(
        targetState = route,
        transitionSpec = { drillTransition(forward = targetState != SettingsRoute.Main) },
    ) { current ->
        when (current) {
            SettingsRoute.Main -> MainSettings(app, navigate, leave)
            SettingsRoute.Interface -> InterfaceSettings(app, back)
            SettingsRoute.Routing -> RoutingSettings(app, back)
            SettingsRoute.PerApp -> PerAppSettings(app, back)
            SettingsRoute.Inbounds -> InboundsSettings(app, back)
            SettingsRoute.Advanced -> AdvancedSettings(app, back)
            SettingsRoute.Subscriptions -> SubscriptionSettings(app, back)
            SettingsRoute.Ping -> PingSettings(app, back)
            SettingsRoute.Reset -> ResetSettings(app, back)
            SettingsRoute.UrlSchemes -> UrlSchemesSettings(back)
        }
    }
}

/** Reads a setting as Compose state. */
@Composable
fun <T> AppSettings.Pref<T>.collect(): T = state.collectAsState().value

@Composable
fun <T> DesktopSettings.Pref<T>.collect(): T = state.collectAsState().value

@Composable
fun settingsTitle() = tr("Настройки", "Settings")

@Composable
private fun MainSettings(app: DesktopApp, navigate: (SettingsRoute) -> Unit, leave: (SettingsExit) -> Unit) {
    val s = app.settings
    val uri = LocalUriHandler.current
    val reconnect = { app.connection.reconnectIfActive() }

    Page(settingsTitle()) {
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
            NavRow(tr("Настройки интерфейса", "Interface settings")) { navigate(SettingsRoute.Interface) }
        }

        SectionLabel(tr("Настройки туннеля", "Tunnel"))
        Group {
            NavRow(tr("Правила маршрутизации", "Routing rules"), s.routing.collect().active?.name) { navigate(SettingsRoute.Routing) }
            RowDivider()
            NavRow(tr("Настройки прокси для приложений", "Per-app proxy")) { navigate(SettingsRoute.PerApp) }
            RowDivider()
            FragmentationRows(app)
            RowDivider()
            MuxRows(app)
            RowDivider()
            DropdownRow(tr("Предпочитаемый тип IP", "Preferred IP"), IpMode.entries, s.ipMode.collect(), {
                when (it) {
                    IpMode.IPV4 -> "IPv4"
                    IpMode.IPV6 -> "IPv6"
                    IpMode.IPV4_IPV6 -> "Auto"
                }
            }) {
                s.ipMode.set(it)
                reconnect()
            }
            RowDivider()
            val socksAuth = s.socksAuth.collect()
            NavRow(
                "Inbounds",
                if (socksAuth == com.limcore.vpn.data.InboundAuth.DISABLED && !s.localHttp.collect()) tr("Отключено", "Off") else tr("Включено", "On"),
            ) { navigate(SettingsRoute.Inbounds) }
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
            NavRow(tr("Логи", "Logs")) { leave(SettingsExit.LOGS) }
            RowDivider()
            NavRow(tr("Сброс", "Reset"), danger = true) { navigate(SettingsRoute.Reset) }
        }

        SectionLabel(tr("О программе", "About"))
        Group {
            NavRow(tr("Часто задаваемые вопросы", "FAQ")) { runCatching { uri.openUri(FAQ_URL) } }
            RowDivider()
            NavRow(tr("URL-схемы", "URL schemes")) { navigate(SettingsRoute.UrlSchemes) }
            RowDivider()
            NavRow(tr("О программе", "About")) { leave(SettingsExit.ABOUT) }
        }
    }
}

private const val FAQ_URL = "https://github.com/l-limon-l/LimCoreVPN#readme"

/** Fragmentation and its noise; the options unfold under the switch, as in Happ. */
@Composable
private fun FragmentationRows(app: DesktopApp) {
    val s = app.settings
    val f = s.fragment.collect()
    fun update(change: (FragmentSettings) -> FragmentSettings) {
        s.fragment.set(change(s.fragment.value))
        app.connection.reconnectIfActive()
    }
    SwitchRow(tr("Включить фрагментацию", "Fragmentation"), f.enabled) { v -> update { it.copy(enabled = v) } }
    Unfold(f.enabled) {
        RowDivider()
        DropdownRow(tr("Пакеты фрагментации", "Packets"), FRAGMENT_PACKETS, f.packets, { it }) { v -> update { it.copy(packets = v) } }
        RowDivider()
        TextRow(tr("Длина фрагмента (мин-макс)", "Length (min-max)"), f.length, width = 110) { v -> update { it.copy(length = v.trim()) } }
        RowDivider()
        TextRow(tr("Задержка фрагментации (мин-макс)", "Interval (min-max)"), f.interval, width = 110) { v -> update { it.copy(interval = v.trim()) } }
        RowDivider()
        TextRow(tr("Максимальное разделение фрагмента (мин-макс)", "Max split (min-max)"), f.maxSplit, width = 110) { v -> update { it.copy(maxSplit = v.trim()) } }
        RowDivider()
        SwitchRow(tr("Включить шумы", "Noise"), f.noises) { v -> update { it.copy(noises = v) } }
        Unfold(f.noises) {
            RowDivider()
            DropdownRow(tr("Тип шума", "Noise type"), FragmentSettings.NOISE_TYPES, f.noiseType, { it }) { v -> update { it.copy(noiseType = v) } }
            RowDivider()
            TextRow(tr("Пакет шума", "Noise packet"), f.noisePacket, width = 110) { v -> update { it.copy(noisePacket = v.trim()) } }
            RowDivider()
            TextRow(tr("Задержка шума (мин-макс)", "Noise delay (min-max)"), f.noiseDelay, width = 110) { v -> update { it.copy(noiseDelay = v.trim()) } }
        }
    }
}

private val FRAGMENT_PACKETS = listOf("tlshello", "1-1", "1-2", "1-3", "1-5")

@Composable
private fun MuxRows(app: DesktopApp) {
    val s = app.settings
    val mux = s.mux.collect()
    fun update(change: (MuxSettings) -> MuxSettings) {
        s.mux.set(change(s.mux.value))
        app.connection.reconnectIfActive()
    }
    SwitchRow(tr("Включить мультиплексор", "Multiplexing (mux)"), mux.enabled) { v -> update { it.copy(enabled = v) } }
    Unfold(mux.enabled) {
        RowDivider()
        NumberRow(tr("TCP соединения (диапазон от -1 до 1024)", "TCP connections (-1…1024)"), mux.concurrency, -1..1024) { v -> update { it.copy(concurrency = v) } }
        RowDivider()
        NumberRow(tr("XUDP соединения (диапазон от -1 до 1024)", "XUDP connections (-1…1024)"), mux.xudpConcurrency, -1..1024) { v -> update { it.copy(xudpConcurrency = v) } }
        RowDivider()
        DropdownRow(tr("Обработка QUIC", "QUIC handling"), MuxSettings.QUIC_MODES, mux.xudpProxyUDP443, {
            when (it) {
                "reject" -> tr("Отклонять", "Reject")
                "allow" -> tr("Разрешать", "Allow")
                else -> tr("Пропускать мимо mux", "Skip mux")
            }
        }) { v -> update { it.copy(xudpProxyUDP443 = v) } }
    }
}

// ---- Interface ----

@Composable
private fun InterfaceSettings(app: DesktopApp, back: () -> Unit) {
    val d = app.desktop
    Page(tr("Настройки интерфейса", "Interface settings"), parent = settingsTitle(), onParent = back) {
        SectionLabel(tr("Выберите масштаб интерфейса", "Interface scale"))
        Group {
            DropdownRow(tr("Масштаб интерфейса", "Interface scale"), DesktopSettings.UI_SCALES, d.uiScale.collect(), { "$it%" }) { d.uiScale.set(it) }
        }
        Hint(tr("Используйте Ctrl+колесо прокрутки для быстрой настройки масштаба интерфейса", "Use Ctrl+mouse wheel to change the scale quickly"))
        SectionLabel(tr("Выберите графический бэкенд", "Graphics backend"))
        Group {
            DropdownRow(tr("Графический бэкенд", "Graphics backend"), DesktopSettings.RENDER_APIS, d.renderApi.collect(), {
                when (it) {
                    "DIRECT3D" -> "Direct3D"
                    "OPENGL" -> "OpenGL"
                    "SOFTWARE" -> tr("Без ускорения (ЦП)", "Software (CPU)")
                    else -> tr("По умолчанию", "Default")
                }
            }) { d.renderApi.set(it) }
        }
        Hint(
            tr(
                "Выберите другой графический бэкенд, если у вас возникают проблемы с отрисовкой. Отрисовка без аппаратного ускорения (на ЦП) значительно медленнее, но иногда помогает решить проблемы с отображением. Применяется после перезапуска.",
                "Pick another backend if the window draws wrong. Software rendering is much slower but sometimes helps. Applies after a restart.",
            ),
        )
        SectionLabel(tr("Окно", "Window"))
        Group {
            SwitchRow(tr("Сворачивать в трей при закрытии", "Close to tray"), d.closeToTray.collect()) { d.closeToTray.set(it) }
        }
    }
}

// ---- Per-app proxy ----

@Composable
private fun PerAppSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val mode = s.perAppMode.collect()
    val apps = s.perAppPackages.collect().sortedBy { it.lowercase() }
    var menu by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val reconnect = { app.connection.reconnectIfActive() }
    Page(tr("Настройки прокси для приложений", "Per-app proxy"), parent = settingsTitle(), onParent = back) {
        SectionLabel(tr("Режим маршрутизации трафика", "Traffic routing mode"))
        Group {
            RadioRow(
                tr("Системные настройки", "System settings"),
                mode == PerAppMode.OFF,
                tr("Маршрутизация по приложениям отключена. Ко всем приложениям применяются общие настройки туннеля.", "Per-app routing is off: every app follows the tunnel settings."),
            ) { s.perAppMode.set(PerAppMode.OFF); reconnect() }
            RowDivider()
            RadioRow(
                tr("Прямое подключение для выбранных приложений", "Direct for the chosen apps"),
                mode == PerAppMode.BYPASS,
                tr("Трафик выбранных приложений идёт в обход VPN-туннеля, напрямую в интернет. Остальные приложения по-прежнему идут через прокси.", "The chosen apps go straight to the internet; the rest go through the proxy."),
            ) { s.perAppMode.set(PerAppMode.BYPASS); reconnect() }
            RowDivider()
            RadioRow(
                tr("Прокси только для выбранных приложений", "Proxy only for the chosen apps"),
                mode == PerAppMode.ON,
                tr("Через VPN-туннель идёт только трафик выбранных приложений. Все остальные приложения подключаются напрямую.", "Only the chosen apps use the tunnel; everything else connects directly."),
            ) { s.perAppMode.set(PerAppMode.ON); reconnect() }
        }
        SectionLabel(tr("Выбранные приложения", "Chosen apps")) {
            Box {
                IconAction(LucideIcons.MoreHorizontal, tr("Добавить", "Add")) { menu = true }
                com.limcore.desktop.ui.AppMenu(menu, onDismiss = { menu = false }) {
                    com.limcore.desktop.ui.MenuItem(tr("Из списка процессов", "From running processes"), LucideIcons.Activity) {
                        menu = false
                        picking = true
                    }
                    com.limcore.desktop.ui.MenuItem(tr("Выбрать…", "Choose…"), LucideIcons.FileText) {
                        menu = false
                        chooseExe()?.let { s.perAppPackages.set(s.perAppPackages.value + it); reconnect() }
                    }
                }
            }
        }
        Group {
            apps.forEach { exe ->
                androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { NavRow(exe) }
                    IconAction(LucideIcons.Trash, tr("Убрать", "Remove")) {
                        s.perAppPackages.set(s.perAppPackages.value - exe)
                        reconnect()
                    }
                }
                RowDivider()
            }
            NavRow(tr("Добавить…", "Add…")) { picking = true }
        }
        Hint(
            tr(
                "Приложения узнаются по имени исполняемого файла (например, chrome.exe). Работает во всех режимах; в режиме системного прокси — только для приложений, которые им пользуются.",
                "Apps are matched by their executable name (e.g. chrome.exe). Works in every mode; with the system proxy only for apps that use it.",
            ),
        )
    }
    if (picking) {
        ProcessPicker(onDismiss = { picking = false }) { exe ->
            picking = false
            s.perAppPackages.set(s.perAppPackages.value + exe)
            reconnect()
        }
    }
}

/** Windows' file dialog for an .exe; its file name (what Xray's process rules match). */
private fun chooseExe(): String? {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, "LimCore", java.awt.FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.endsWith(".exe", ignoreCase = true) }
    dialog.file = "*.exe"
    dialog.isVisible = true
    return dialog.file?.takeIf { it.endsWith(".exe", ignoreCase = true) }
}

/** Programs running now, by executable name, to pick one for the per-app list. */
@Composable
private fun ProcessPicker(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var names by remember { mutableStateOf(emptyList<String>()) }
    var filter by remember { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        names = withContext(Dispatchers.IO) {
            ProcessHandle.allProcesses().toList()
                .mapNotNull { p -> p.info().command().orElse(null)?.substringAfterLast('\\') }
                .filter { it.endsWith(".exe", ignoreCase = true) }
                .distinctBy { it.lowercase() }
                .sortedBy { it.lowercase() }
        }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Из списка процессов", "From running processes")) },
        text = {
            androidx.compose.foundation.layout.Column {
                com.limcore.desktop.ui.InlineField(filter, Modifier.fillMaxWidth(), placeholder = tr("Поиск", "Search")) { filter = it }
                androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                val pickerState = androidx.compose.foundation.lazy.rememberLazyListState()
                androidx.compose.foundation.lazy.LazyColumn(Modifier.size(width = 420.dp, height = 320.dp).smoothWheel(pickerState), state = pickerState) {
                    items(names.filter { filter.isBlank() || filter.lowercase() in it.lowercase() }.size) { i ->
                        val name = names.filter { filter.isBlank() || filter.lowercase() in it.lowercase() }[i]
                        NavRow(name) { onPick(name) }
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(tr("Закрыть", "Close")) } },
    )
}

// ---- Reset ----

@Composable
private fun ResetSettings(app: DesktopApp, back: () -> Unit) {
    var confirm by remember { mutableStateOf<ResetKind?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Page(tr("Сброс", "Reset"), parent = settingsTitle(), onParent = back) {
        Group {
            NavRow(
                tr("Сбросить настройки пользователя", "Reset user data"),
                subtitle = tr("Удаляются все подписки, серверы и настройки приложения.", "All subscriptions, servers and settings are removed."),
            ) { confirm = ResetKind.USER_DATA }
            RowDivider()
            NavRow(
                tr("Сбросить настройки", "Reset settings"),
                subtitle = tr("Настройки вернутся к значениям по умолчанию; подписки, серверы и профили маршрутизации останутся.", "Settings go back to defaults; subscriptions, servers and routing profiles stay."),
            ) { confirm = ResetKind.SETTINGS }
            RowDivider()
            NavRow(
                tr("Сбросить конфигурацию туннеля", "Reset the tunnel"),
                subtitle = tr("Отключает туннель, возвращает системный прокси Windows и убирает адаптер LimCore.", "Disconnects, restores the Windows system proxy and removes the LimCore adapter."),
            ) { confirm = ResetKind.TUNNEL }
            RowDivider()
            NavRow(
                tr("Перезапустить службу", "Restart the service"),
                subtitle = tr("Переустанавливает службу LimCore, если подключение зависло и остальное не помогло.", "Reinstalls the LimCore service if connecting is stuck and nothing else helped."),
            ) { confirm = ResetKind.SERVICE }
        }
    }
    confirm?.let { kind ->
        ConfirmDialog(
            title = when (kind) {
                ResetKind.USER_DATA -> tr("Удалить все данные?", "Delete all data?")
                ResetKind.SETTINGS -> tr("Сбросить настройки?", "Reset settings?")
                ResetKind.TUNNEL -> tr("Сбросить туннель?", "Reset the tunnel?")
                ResetKind.SERVICE -> tr("Перезапустить службу?", "Restart the service?")
            },
            text = if (kind == ResetKind.SERVICE) tr("Windows попросит права администратора.", "Windows asks for administrator rights.") else tr("Это нельзя отменить.", "This can't be undone."),
            confirm = tr("Сбросить", "Reset"),
            onDismiss = { confirm = null },
        ) {
            confirm = null
            when (kind) {
                ResetKind.USER_DATA -> {
                    app.connection.disconnect()
                    app.repository.data.value.subscriptions.forEach { app.deleteSubscription(it.id) }
                    app.repository.data.value.profiles.forEach { app.deleteProfile(it.id) }
                    app.settings.reset()
                    app.desktop.reset()
                    app.syncConnectionMode()
                }
                ResetKind.SETTINGS -> {
                    val routing = app.settings.routing.value
                    app.settings.reset()
                    app.settings.routing.set(routing)
                    app.desktop.reset()
                    app.syncConnectionMode()
                    app.connection.reconnectIfActive()
                }
                ResetKind.TUNNEL -> scope.launch {
                    app.connection.disconnect().join()
                    withContext(Dispatchers.IO) {
                        runCatching { CoreClient.stop() }
                        SystemProxy.restore()
                    }
                    app.showMessage("Туннель сброшен")
                }
                ResetKind.SERVICE -> app.installService()
            }
        }
    }
}

private enum class ResetKind { USER_DATA, SETTINGS, TUNNEL, SERVICE }

// ---- URL schemes ----

@Composable
private fun UrlSchemesSettings(back: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val groups = listOf(
        tr("Запустить VPN-туннель", "Start the tunnel") to listOf("limcore://connect", "limcore://open"),
        tr("Остановить VPN-туннель", "Stop the tunnel") to listOf("limcore://disconnect", "limcore://close"),
        tr("Переключить VPN-туннель", "Toggle the tunnel") to listOf("limcore://toggle"),
        tr("Добавить сервер", "Add a server") to listOf("limcore://add/{url}"),
        tr("Маршрутизация", "Routing") to listOf("limcore://routing/add/{profile}", "limcore://routing/onadd/{profile}", "limcore://routing/off"),
    )
    Page(tr("URL-схемы", "URL schemes"), parent = settingsTitle(), onParent = back) {
        groups.forEach { (title, links) ->
            SectionLabel(title)
            Group {
                links.forEachIndexed { i, link ->
                    if (i > 0) RowDivider()
                    NavRow(link) { clipboard.setText(AnnotatedString(link)) }
                }
            }
        }
        Hint(tr("Щелчок копирует ссылку. Ссылки happ:// тоже открываются в LimCore.", "Click to copy. happ:// links open in LimCore as well."))
    }
}
