package com.limcore.desktop.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.ServiceManager
import androidx.compose.runtime.collectAsState
import com.limcore.desktop.system.WindowsSystem
import com.limcore.desktop.ui.DropdownRow
import com.limcore.desktop.ui.Group
import com.limcore.desktop.ui.Hint
import com.limcore.desktop.ui.IconAction
import com.limcore.desktop.ui.LucideIcons
import com.limcore.desktop.ui.NavRow
import com.limcore.desktop.ui.Page
import com.limcore.desktop.ui.RowDivider
import com.limcore.desktop.ui.SectionLabel
import com.limcore.desktop.ui.SwitchRow
import com.limcore.desktop.ui.TextAreaDialog
import com.limcore.desktop.ui.TextRow
import com.limcore.desktop.ui.tr
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AutoConnectType
import com.limcore.vpn.data.GeoUserAgents
import com.limcore.vpn.data.InboundAuth
import com.limcore.vpn.data.PingMode
import com.limcore.vpn.data.PingResult
import com.limcore.vpn.data.PingType
import com.limcore.vpn.data.ServerSort

@Composable
private fun settingsTitle() = tr("Настройки", "Settings")

// ---- Routing profiles (Happ format: happ://routing/add/…, JSON or base64) ----

@Composable
fun RoutingSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val routing = s.routing.collect()
    val clipboard = LocalClipboardManager.current
    val select = { id: String? ->
        s.routing.set(routing.copy(activeId = id))
        app.connection.reconnectIfActive()
    }
    Page(
        tr("Правила маршрутизации", "Routing rules"),
        parent = settingsTitle(),
        onParent = back,
        actions = {
            IconAction(LucideIcons.RouteImport, tr("Импортировать профиль из буфера обмена", "Import a profile from the clipboard")) {
                val text = clipboard.getText()?.text.orEmpty().trim()
                val payload = text.substringAfter("routing/onadd/", text.substringAfter("routing/add/", text))
                val profile = app.options.addRoutingProfile(payload, activate = true)
                app.showMessage(
                    if (profile != null) "Профиль «${profile.name}» добавлен" else "В буфере обмена нет профиля маршрутизации",
                )
                if (profile != null) app.connection.reconnectIfActive()
            }
        },
    ) {
        SectionLabel(tr("Профили", "Profiles"))
        Group {
            ProfileChoice(tr("Выключено (только правила конфигурации)", "Off (the config's own rules only)"), routing.activeId == null) { select(null) }
            routing.profiles.forEach { profile ->
                RowDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f)) {
                        ProfileChoice(profile.name, routing.activeId == profile.id) { select(profile.id) }
                    }
                    IconAction(LucideIcons.Trash, tr("Удалить", "Delete")) {
                        s.routing.set(
                            routing.copy(
                                profiles = routing.profiles.filterNot { it.id == profile.id },
                                activeId = routing.activeId.takeIf { it != profile.id },
                            ),
                        )
                        app.connection.reconnectIfActive()
                    }
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
        Hint(
            tr(
                "Правила маршрутизации решают, что идёт через прокси, что напрямую, а что блокируется. Профиль добавляется ссылкой happ://routing/add/… или limcore://routing/add/…, либо из буфера обмена (JSON или base64).",
                "Routing rules decide what goes through the proxy, what goes direct and what is blocked. Add a profile with a happ://routing/add/… or limcore://routing/add/… link or from the clipboard (JSON or base64).",
            ),
        )
        SectionLabel(tr("Геофайлы", "Geo files"))
        Group {
            DropdownRow("User Agent", GeoUserAgents.all.keys.toList(), s.geoUserAgent.collect(), { userAgentLabel(it) }) {
                s.geoUserAgent.set(it)
            }
        }
    }
}

private fun userAgentLabel(key: String) = when (key) {
    "chrome-android" -> "Chrome (Android)"
    "chrome-win" -> "Chrome (Windows)"
    "safari-mac" -> "Safari (macOS)"
    "safari-ios" -> "Safari (iOS)"
    "firefox" -> "Firefox"
    "limcore" -> "LimCore"
    else -> key
}

@Composable
private fun ProfileChoice(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(title, fontSize = 14.sp)
    }
}

// ---- Inbounds ----

@Composable
fun InboundsSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val systemProxy = app.desktop.tunnelMode.collect() == com.limcore.desktop.data.TunnelMode.SYSTEM_PROXY
    val reconnect = { app.connection.reconnectIfActive() }
    Page("Inbounds", parent = settingsTitle(), onParent = back) {
        SectionLabel("SOCKS5")
        Group {
            SwitchRow(tr("Включить SOCKS5-inbound", "Enable SOCKS5 inbound"), s.localSocks.collect()) {
                s.localSocks.set(it)
                reconnect()
            }
            RowDivider()
            PortRow(tr("Порт SOCKS5-прокси", "SOCKS5 port"), s.localSocksPort, reconnect)
            RowDivider()
            AuthRows(app, s.socksAuth, s.socksUser, s.socksPassword, reconnect)
        }
        SectionLabel("HTTP")
        Group {
            SwitchRow(
                tr("Включить HTTP-inbound", "Enable HTTP inbound"),
                s.localHttp.collect() || systemProxy,
                enabled = !systemProxy,
            ) {
                s.localHttp.set(it)
                reconnect()
            }
            RowDivider()
            PortRow(tr("Порт HTTP-прокси", "HTTP port"), s.localHttpPort, reconnect)
            RowDivider()
            AuthRows(app, s.httpAuth, s.httpUser, s.httpPassword, reconnect, enabled = !systemProxy)
        }
        if (systemProxy) {
            Hint(
                tr(
                    "Пока включён системный прокси, HTTP-inbound остаётся включённым и не защищён авторизацией: Windows не умеет передавать прокси логин и пароль.",
                    "While the system proxy is on, the HTTP inbound stays on without authorization: Windows can't pass credentials to a proxy.",
                ),
            )
        }
    }
}

@Composable
private fun PortRow(title: String, pref: AppSettings.Pref<Int>, onChange: () -> Unit) {
    TextRow(title, pref.collect().toString(), width = 110, numeric = true) { v ->
        v.toIntOrNull()?.takeIf { it in 1..65535 }?.let {
            pref.set(it)
            onChange()
        }
    }
}

@Composable
private fun AuthRows(
    app: DesktopApp,
    mode: AppSettings.Pref<InboundAuth>,
    user: AppSettings.Pref<String>,
    password: AppSettings.Pref<String>,
    onChange: () -> Unit,
    enabled: Boolean = true,
) {
    val current = mode.collect()
    DropdownRow(
        tr("Режим авторизации", "Authorization"),
        listOf(InboundAuth.DISABLED, InboundAuth.AUTO, InboundAuth.MANUAL, InboundAuth.FROM_JSON),
        current,
        {
            when (it) {
                InboundAuth.DISABLED -> tr("Отключено", "Off")
                InboundAuth.AUTO -> tr("Авто", "Auto")
                InboundAuth.MANUAL -> tr("Вручную", "Manual")
                InboundAuth.FROM_JSON -> tr("Из JSON", "From JSON")
            }
        },
        enabled = enabled,
    ) {
        mode.set(it)
        onChange()
    }
    when (current) {
        InboundAuth.MANUAL -> {
            RowDivider()
            TextRow(tr("Логин", "Username"), user.collect(), enabled = enabled) { user.set(it); onChange() }
            RowDivider()
            TextRow(tr("Пароль", "Password"), password.collect(), enabled = enabled) { password.set(it); onChange() }
        }
        InboundAuth.AUTO -> {
            val (u, p) = remember { app.options.autoProxyCredentials() }
            RowDivider()
            NavRow(tr("Логин", "Username"), u)
            RowDivider()
            NavRow(tr("Пароль", "Password"), p)
        }
        else -> Unit
    }
}

// ---- Advanced ----

@Composable
fun AdvancedSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val d = app.desktop
    val reconnect = { app.connection.reconnectIfActive() }
    var editExceptions by remember { mutableStateOf(false) }
    var editRoutes by remember { mutableStateOf(false) }
    var autostart by remember { mutableStateOf(WindowsSystem.launchAtLogin) }
    var confirmRemoveService by remember { mutableStateOf(false) }

    Page(tr("Дополнительные настройки", "Advanced settings"), parent = settingsTitle(), onParent = back) {
        SectionLabel(tr("Другие настройки", "Other settings"))
        Group {
            SwitchRow(tr("Использовать локальный DNS", "Use local DNS"), s.localDns.collect()) { s.localDns.set(it); reconnect() }
            RowDivider()
            SwitchRow(tr("Использовать DNS из JSON", "Use DNS from JSON"), s.dnsFromJson.collect()) { s.dnsFromJson.set(it); reconnect() }
            RowDivider()
            SwitchRow(tr("Анализ пакетов", "Packet sniffing"), s.sniffing.collect()) { s.sniffing.set(it); reconnect() }
            RowDivider()
            SwitchRow(
                tr("Автозапуск", "Launch at login"),
                autostart,
                subtitle = tr("Запускаться при входе в Windows и восстанавливать подключение", "Start with Windows and restore the connection"),
                enabled = WindowsSystem.isPackaged,
            ) {
                WindowsSystem.launchAtLogin = it
                s.autostart.set(it)
                autostart = WindowsSystem.launchAtLogin
            }
            RowDivider()
            SwitchRow(tr("Сворачивать в трей при закрытии", "Close to tray"), d.closeToTray.collect()) { d.closeToTray.set(it) }
            RowDivider()
            DropdownRow(tr("Уровень логов ядра", "Core log level"), AppSettings.LOG_LEVELS, s.coreLogLevel.collect(), { it }) {
                s.coreLogLevel.set(it)
                reconnect()
            }
        }

        SectionLabel(tr("Системный прокси", "System proxy"))
        Group {
            SwitchRow(tr("Не использовать системный прокси для локальных адресов", "Bypass the proxy for local addresses"), d.bypassLocal.collect()) {
                d.bypassLocal.set(it)
                reconnect()
            }
            RowDivider()
            NavRow(tr("Исключения системного прокси", "System proxy exceptions"), d.proxyExceptions.collect().ifBlank { null }) { editExceptions = true }
        }

        SectionLabel("TUN")
        Group {
            val service by app.serviceState.collectAsState()
            val busy by app.serviceBusy.collectAsState()
            NavRow(
                tr("Служба LimCore", "LimCore service"),
                when {
                    busy -> tr("Подождите…", "Please wait…")
                    service == ServiceManager.State.RUNNING -> tr("Работает", "Running")
                    service == ServiceManager.State.NEEDS_UPDATE -> tr("Нужно обновить", "Needs an update")
                    service == ServiceManager.State.STOPPED -> tr("Не отвечает — переустановить", "Not responding — reinstall")
                    else -> tr("Не установлена — установить", "Not installed — install")
                },
                subtitle = tr(
                    "Запускает TUN без прав администратора у самого приложения, как служба happd у Happ",
                    "Runs the TUN without administrator rights for the app itself, like Happ's happd",
                ),
            ) {
                if (busy) return@NavRow
                // Removing it stops TUN from working, so that asks first; installing doesn't.
                if (service == ServiceManager.State.RUNNING) confirmRemoveService = true else app.installService()
            }
            RowDivider()
            TextRow("DNS", s.vpnDns.collect(), subtitle = tr("DNS-сервер адаптера TUN", "DNS server of the TUN adapter")) { s.vpnDns.set(it.trim()) }
            RowDivider()
            TextRow("MTU", s.vpnMtu.collect().takeIf { it > 0 }?.toString() ?: "", numeric = true, placeholder = "1500", width = 110) {
                s.vpnMtu.set(it.toIntOrNull()?.coerceIn(576, 9000) ?: 0)
            }
            RowDivider()
            val routes = s.excludedRoutes.collect().lines().count { it.isNotBlank() }
            NavRow(tr("Исключённые маршруты", "Excluded routes"), if (routes > 0) routes.toString() else null) { editRoutes = true }
        }
        Hint(
            tr(
                "Службе нужны права администратора только при установке; дальше TUN включается из обычного окна. Если приложение закроется аварийно, служба сама отключит туннель через 20 секунд.",
                "The service needs administrator rights only to install; after that the TUN is switched on from the normal window. If the app crashes, the service takes the tunnel down after 20 seconds.",
            ),
        )
    }

    if (confirmRemoveService) {
        com.limcore.desktop.ui.ConfirmDialog(
            title = tr("Удалить службу LimCore?", "Remove the LimCore service?"),
            text = tr(
                "Без службы режим TUN будет работать, только если запускать LimCore от имени администратора. Удаление попросит права администратора.",
                "Without the service, TUN works only when LimCore runs as administrator. Removing it asks for administrator rights.",
            ),
            confirm = tr("Удалить", "Remove"),
            onDismiss = { confirmRemoveService = false },
        ) {
            confirmRemoveService = false
            app.uninstallService()
        }
    }
    if (editExceptions) {
        TextAreaDialog(
            title = tr("Исключения системного прокси", "System proxy exceptions"),
            initial = d.proxyExceptions.value,
            hint = tr("Адреса разделяются точкой с запятой (;), например *.example.com;10.8.*", "Separate addresses with a semicolon (;), e.g. *.example.com;10.8.*"),
            onDismiss = { editExceptions = false },
        ) {
            d.proxyExceptions.set(it.trim())
            editExceptions = false
            reconnect()
        }
    }
    if (editRoutes) {
        TextAreaDialog(
            title = tr("Исключённые маршруты", "Excluded routes"),
            initial = s.excludedRoutes.value,
            hint = tr("Сети IPv4 в обход TUN, по одной на строку (192.168.0.0/16).", "IPv4 networks that bypass the TUN, one per line (192.168.0.0/16)."),
            onDismiss = { editRoutes = false },
        ) {
            s.excludedRoutes.set(it.lines().map(String::trim).filter(String::isNotEmpty).joinToString("\n"))
            editRoutes = false
            reconnect()
        }
    }
}

// ---- Subscriptions ----

@Composable
fun SubscriptionSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    Page(tr("Подписки", "Subscriptions"), parent = settingsTitle(), onParent = back) {
        SectionLabel(tr("Обновление", "Updates"))
        Group {
            SwitchRow(tr("Автообновление подписок", "Update automatically"), s.subscriptionAutoUpdate.collect()) { s.subscriptionAutoUpdate.set(it) }
            RowDivider()
            TextRow(
                tr("Интервал, часов", "Interval, hours"),
                s.subscriptionIntervalHours.collect().takeIf { it > 0 }?.toString() ?: "",
                subtitle = tr("Пусто — как задаёт провайдер", "Empty: as the provider says"),
                numeric = true,
                width = 110,
            ) { s.subscriptionIntervalHours.set(it.toIntOrNull()?.coerceIn(0, 720) ?: 0) }
            RowDivider()
            SwitchRow(tr("Обновлять при запуске", "Update on start"), s.subscriptionUpdateOnStart.collect()) { s.subscriptionUpdateOnStart.set(it) }
            RowDivider()
            TextRow(tr("Тайм-аут запроса, с", "Request timeout, s"), s.subscriptionTimeoutSeconds.collect().toString(), numeric = true, width = 110) {
                it.toIntOrNull()?.coerceIn(5, 60)?.let(s.subscriptionTimeoutSeconds::set)
            }
        }
        SectionLabel(tr("Серверы", "Servers"))
        Group {
            DropdownRow(tr("Сортировка", "Sort"), ServerSort.entries, s.subscriptionSort.collect(), {
                when (it) {
                    ServerSort.NONE -> tr("Как в подписке", "As sent")
                    ServerSort.PING -> tr("По пингу", "By delay")
                    ServerSort.NAME -> tr("По имени", "By name")
                }
            }) { s.subscriptionSort.set(it) }
            RowDivider()
            SwitchRow(tr("Запрещать дубликаты", "Reject duplicates"), s.rejectDuplicates.collect()) { s.rejectDuplicates.set(it) }
            RowDivider()
            SwitchRow(tr("Тест пинга при запуске", "Ping on start"), s.pingOnOpen.collect()) { s.pingOnOpen.set(it) }
            RowDivider()
            SwitchRow(tr("Подключаться при запуске", "Connect on start"), s.connectOnOpen.collect()) { s.connectOnOpen.set(it) }
            RowDivider()
            DropdownRow(tr("Сервер при подключении", "Server to connect"), AutoConnectType.entries, s.connectTo.collect(), {
                when (it) {
                    AutoConnectType.LAST_USED -> tr("Последний", "Last used")
                    AutoConnectType.LOWEST_DELAY -> tr("С наименьшим пингом", "Lowest delay")
                    AutoConnectType.RANDOM -> tr("Случайный", "Random")
                }
            }) { s.connectTo.set(it) }
        }
        SectionLabel(tr("Устройство", "Device"))
        Group {
            SwitchRow(tr("Отправлять HWID", "Send HWID"), s.subscriptionSendHwid.collect()) { s.subscriptionSendHwid.set(it) }
            RowDivider()
            TextRow("HWID", s.deviceHwid.collect(), placeholder = app.realDevice.hwid, width = 260) { s.deviceHwid.set(it.trim()) }
            RowDivider()
            TextRow(tr("ОС", "OS"), s.deviceOs.collect(), placeholder = app.realDevice.os, width = 260) { s.deviceOs.set(it.trim()) }
            RowDivider()
            TextRow(tr("Версия ОС", "OS version"), s.deviceOsVersion.collect(), placeholder = app.realDevice.osVersion, width = 260) {
                s.deviceOsVersion.set(it.trim())
            }
            RowDivider()
            TextRow(tr("Модель", "Model"), s.deviceModel.collect(), placeholder = app.realDevice.model, width = 260) { s.deviceModel.set(it.trim()) }
        }
        Hint(tr("Пустое поле — настоящее значение этого компьютера.", "An empty field sends this computer's real value."))
    }
}

// ---- Ping ----

@Composable
fun PingSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    Page(tr("Пинг", "Ping"), parent = settingsTitle(), onParent = back) {
        Group {
            DropdownRow(tr("Тип пинга", "Ping type"), PingType.entries, s.pingType.collect(), {
                when (it) {
                    PingType.PROXY_GET -> tr("Через прокси (GET)", "Via proxy (GET)")
                    PingType.PROXY_HEAD -> tr("Через прокси (HEAD)", "Via proxy (HEAD)")
                    PingType.TCP -> "TCP"
                    PingType.ICMP -> "ICMP"
                }
            }) { s.pingType.set(it) }
            RowDivider()
            DropdownRow(tr("Режим", "Mode"), PingMode.entries, s.pingMode.collect(), {
                when (it) {
                    PingMode.SINGLE -> tr("Один запрос", "Single")
                    PingMode.DOUBLE -> tr("Два запроса", "Double")
                    PingMode.KEEP_ALIVE -> "Keep-alive"
                }
            }) { s.pingMode.set(it) }
            RowDivider()
            TextRow(tr("Адрес проверки", "Test URL"), s.pingUrl.collect(), width = 320) { v ->
                if (v.startsWith("http")) s.pingUrl.set(v.trim())
            }
            RowDivider()
            TextRow(tr("Тайм-аут, с", "Timeout, s"), s.pingTimeoutSeconds.collect().toString(), numeric = true, width = 110) {
                it.toIntOrNull()?.coerceIn(1, 60)?.let(s.pingTimeoutSeconds::set)
            }
            RowDivider()
            DropdownRow(tr("Результат", "Result"), PingResult.entries, s.pingResult.collect(), {
                when (it) {
                    PingResult.TIME -> tr("Время", "Time")
                    PingResult.ICON -> tr("Значок", "Icon")
                }
            }) { s.pingResult.set(it) }
        }
        Hint(
            tr(
                "Пинг через прокси запускает временное ядро с конфигурацией сервера и замеряет HTTP-запрос через него — так проверяется, что сервер действительно работает.",
                "A proxy ping runs a temporary core with the server's config and times an HTTP request through it, so it shows the server really works.",
            ),
        )
    }
}
