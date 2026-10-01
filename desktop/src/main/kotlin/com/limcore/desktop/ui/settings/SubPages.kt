package com.limcore.desktop.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.ServiceManager
import com.limcore.desktop.data.TunnelMode
import com.limcore.desktop.system.WindowsSystem
import com.limcore.desktop.ui.ConfirmDialog
import com.limcore.desktop.ui.DropdownRow
import com.limcore.desktop.ui.Group
import com.limcore.desktop.ui.Hint
import com.limcore.desktop.ui.IconAction
import com.limcore.desktop.ui.InlineField
import com.limcore.desktop.ui.LucideIcons
import com.limcore.desktop.ui.NavRow
import com.limcore.desktop.ui.NumberRow
import com.limcore.desktop.ui.Page
import com.limcore.desktop.ui.RadioRow
import com.limcore.desktop.ui.RowDivider
import com.limcore.desktop.ui.SectionLabel
import com.limcore.desktop.ui.SliderRow
import com.limcore.desktop.ui.SwitchRow
import com.limcore.desktop.ui.TextAreaDialog
import com.limcore.desktop.ui.TextRow
import com.limcore.desktop.ui.Unfold
import com.limcore.desktop.ui.tr
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.DeviceIdentity
import com.limcore.vpn.data.GeoUserAgents
import com.limcore.vpn.data.InboundAuth
import com.limcore.vpn.data.PingMode
import com.limcore.vpn.data.PingResult
import com.limcore.vpn.data.PingType
import com.limcore.vpn.data.ServerSort

// ---- Routing profiles (Happ format: happ://routing/add/…, JSON or base64) ----

@Composable
fun RoutingSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val routing = s.routing.collect()
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    val select = { id: String? ->
        s.routing.set(routing.copy(activeId = id))
        app.connection.reconnectIfActive()
    }
    val importClipboard = {
        val text = clipboard.getText()?.text.orEmpty().trim()
        val payload = text.substringAfter("routing/onadd/", text.substringAfter("routing/add/", text))
        val profile = app.options.addRoutingProfile(payload, activate = true)
        app.showMessage(if (profile != null) "Профиль «${profile.name}» добавлен" else "В буфере обмена нет профиля маршрутизации")
        if (profile != null) app.connection.reconnectIfActive()
    }
    Page(tr("Правила маршрутизации", "Routing rules"), parent = settingsTitle(), onParent = back) {
        SectionLabel(tr("Правила маршрутизации", "Routing rules")) {
            Box {
                IconAction(LucideIcons.MoreHorizontal, tr("Ещё", "More")) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(tr("Импортировать профиль из буфера обмена", "Import a profile from the clipboard")) },
                        leadingIcon = { Icon(LucideIcons.RouteImport, null, Modifier.size(16.dp)) },
                        onClick = {
                            menu = false
                            importClipboard()
                        },
                    )
                }
            }
        }
        Group {
            if (routing.profiles.isNotEmpty()) {
                RadioRow(tr("Выключено", "Off"), routing.activeId == null) { select(null) }
                routing.profiles.forEach { profile ->
                    RowDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { RadioRow(profile.name, routing.activeId == profile.id) { select(profile.id) } }
                        IconAction(LucideIcons.Trash, tr("Удалить", "Delete")) {
                            s.routing.set(
                                routing.copy(
                                    profiles = routing.profiles.filterNot { it.id == profile.id },
                                    activeId = routing.activeId.takeIf { it != profile.id },
                                ),
                            )
                            app.connection.reconnectIfActive()
                        }
                    }
                }
                RowDivider()
            }
            DropdownRow("User Agent", GeoUserAgents.all.keys.toList(), s.geoUserAgent.collect(), { userAgentLabel(it) }) {
                s.geoUserAgent.set(it)
            }
        }
        Hint(
            tr(
                "Правила маршрутизации обеспечивают гибкое управление трафиком с использованием настроек Proxy, Direct и Block. Профиль добавляется ссылкой limcore://routing/add/… (или happ://), либо из буфера обмена.",
                "Routing rules steer traffic with Proxy, Direct and Block. Add a profile with a limcore://routing/add/… (or happ://) link or from the clipboard.",
            ),
        )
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

// ---- Inbounds (Happ: SOCKS5 always there, HTTP on a switch) ----

@Composable
fun InboundsSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val systemProxy = app.desktop.tunnelMode.collect().setsSystemProxy
    val reconnect = { app.connection.reconnectIfActive() }
    Page("Inbounds", parent = settingsTitle(), onParent = back) {
        SectionLabel("SOCKS5")
        Group {
            NumberRow(tr("Порт SOCKS5 прокси", "SOCKS5 port"), s.localSocksPort.collect(), 1..65535) {
                s.localSocksPort.set(it)
                reconnect()
            }
            RowDivider()
            AuthRows(app, s.socksAuth, s.socksUser, s.socksPassword, reconnect)
        }
        Hint(authHint(s.socksAuth.collect(), "SOCKS5"))
        SectionLabel("HTTP")
        Group {
            SwitchRow(tr("Включить HTTP-inbound", "Enable HTTP inbound"), s.localHttp.collect() || systemProxy, enabled = !systemProxy) {
                s.localHttp.set(it)
                reconnect()
            }
            RowDivider()
            NumberRow(tr("Порт HTTP прокси", "HTTP port"), s.localHttpPort.collect(), 1..65535) {
                s.localHttpPort.set(it)
                reconnect()
            }
            RowDivider()
            AuthRows(app, s.httpAuth, s.httpUser, s.httpPassword, reconnect, enabled = !systemProxy)
        }
        Hint(
            if (systemProxy) {
                tr(
                    "Пока включён системный прокси, HTTP-inbound остаётся включённым и не защищён авторизацией.",
                    "While the system proxy is on, the HTTP inbound stays on without authorization.",
                )
            } else {
                authHint(s.httpAuth.collect(), "HTTP")
            },
        )
    }
}

@Composable
private fun authHint(mode: InboundAuth, name: String) = when (mode) {
    InboundAuth.DISABLED -> tr("Авторизация не применяется. Поэтому изменений в inbound не происходит.", "No authorization: the inbound is left as it is.")
    InboundAuth.AUTO -> tr("Логин и пароль созданы автоматически и защищают $name inbound.", "Generated credentials protect the $name inbound.")
    InboundAuth.MANUAL -> tr("Логин и пароль выше защищают $name inbound.", "The credentials above protect the $name inbound.")
    InboundAuth.FROM_JSON -> tr("Берутся логин и пароль inbound этого протокола из JSON-конфигурации сервера.", "The server's JSON config provides the credentials.")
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
    Unfold(current == InboundAuth.MANUAL) {
        RowDivider()
        TextRow(tr("Логин", "Username"), user.collect(), enabled = enabled) { user.set(it); onChange() }
        RowDivider()
        TextRow(tr("Пароль", "Password"), password.collect(), enabled = enabled) { password.set(it); onChange() }
    }
    Unfold(current == InboundAuth.AUTO) {
        val (u, p) = remember { app.options.autoProxyCredentials() }
        RowDivider()
        NavRow(tr("Логин", "Username"), u)
        RowDivider()
        NavRow(tr("Пароль", "Password"), p)
    }
}

// ---- Advanced (Happ: DNS, sniffing, autostart, system proxy, TUN and its provider) ----

@Composable
fun AdvancedSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val d = app.desktop
    val reconnect = { app.connection.reconnectIfActive() }
    val mode = d.tunnelMode.collect()
    var editExceptions by remember { mutableStateOf(false) }
    var editRoutes by remember { mutableStateOf(false) }
    var autostart by remember { mutableStateOf(WindowsSystem.launchAtLogin) }
    var confirmRemoveService by remember { mutableStateOf(false) }
    val service by app.serviceState.collectAsState()
    val busy by app.serviceBusy.collectAsState()

    Page(tr("Дополнительные настройки", "Advanced settings"), parent = settingsTitle(), onParent = back) {
        SectionLabel(tr("Другие настройки", "Other settings"))
        Group {
            SwitchRow(tr("Использовать локальный DNS", "Use local DNS"), s.localDns.collect()) { s.localDns.set(it); reconnect() }
            RowDivider()
            SwitchRow(tr("Использовать DNS из JSON", "Use DNS from JSON"), s.dnsFromJson.collect()) { s.dnsFromJson.set(it); reconnect() }
            RowDivider()
            SwitchRow(tr("Включить резолвинг сервера", "Resolve server addresses"), s.resolveServer.collect()) { s.resolveServer.set(it); reconnect() }
            RowDivider()
            SwitchRow(tr("Анализ пакетов", "Packet sniffing"), s.sniffing.collect()) { s.sniffing.set(it); reconnect() }
            RowDivider()
            SwitchRow(
                tr("Автозапуск", "Launch at login"),
                autostart,
                subtitle = if (WindowsSystem.isPackaged) null else tr("Доступно в установленной версии", "Available in the installed app"),
                enabled = WindowsSystem.isPackaged,
            ) {
                WindowsSystem.launchAtLogin = it
                s.autostart.set(it)
                autostart = WindowsSystem.launchAtLogin
            }
            RowDivider()
            SwitchRow(tr("Системный прокси", "System proxy"), mode.setsSystemProxy) { app.setTunnelMode(TunnelMode.of(mode.usesTun, it)) }
            RowDivider()
            SwitchRow(tr("Не использовать системный прокси для локальных адресов", "Bypass the system proxy for local addresses"), d.bypassLocal.collect()) {
                d.bypassLocal.set(it)
                reconnect()
            }
            RowDivider()
            NavRow(tr("Исключения системного прокси", "System proxy exceptions"), d.proxyExceptions.collect().ifBlank { null }) { editExceptions = true }
            RowDivider()
            SwitchRow("TUN", mode.usesTun) { app.setTunnelMode(TunnelMode.of(it, mode.setsSystemProxy)) }
            RowDivider()
            DropdownRow(tr("Провайдер TUN", "TUN provider"), listOf("xray"), "xray", { "Xray TUN" }) {}
            RowDivider()
            SwitchRow(tr("Включить DNS для TUN", "DNS for the TUN"), d.tunDns.collect()) { d.tunDns.set(it); reconnect() }
            Unfold(d.tunDns.collect()) {
                RowDivider()
                TextRow(tr("DNS-сервер", "DNS server"), s.vpnDns.collect(), width = 160) { s.vpnDns.set(it.trim()) }
            }
            RowDivider()
            NumberRow("MTU", s.vpnMtu.collect().takeIf { it > 0 } ?: 1500, 576..9000) { s.vpnMtu.set(it) }
            RowDivider()
            val routes = s.excludedRoutes.collect().lines().count { it.isNotBlank() }
            NavRow(tr("Исключённые маршруты", "Excluded routes"), if (routes > 0) routes.toString() else null) { editRoutes = true }
        }

        SectionLabel(tr("Служба LimCore", "LimCore service"))
        Group {
            NavRow(
                tr("Служба LimCore", "LimCore service"),
                when {
                    busy -> tr("Подождите…", "Please wait…")
                    service == ServiceManager.State.RUNNING -> tr("Работает", "Running")
                    service == ServiceManager.State.NEEDS_UPDATE -> tr("Нужно обновить", "Needs an update")
                    service == ServiceManager.State.STOPPED -> tr("Не отвечает", "Not responding")
                    else -> tr("Не установлена", "Not installed")
                },
            ) {
                if (busy) return@NavRow
                if (service == ServiceManager.State.RUNNING) confirmRemoveService = true else app.installService()
            }
            RowDivider()
            DropdownRow(tr("Уровень логов ядра", "Core log level"), AppSettings.LOG_LEVELS, s.coreLogLevel.collect(), { it }) {
                s.coreLogLevel.set(it)
                reconnect()
            }
        }
        Hint(
            tr(
                "Служба запускает TUN без прав администратора у самого приложения, как служба happd у Happ. Права нужны только при установке. Если приложение закроется аварийно, служба сама отключит туннель через 20 секунд.",
                "The service runs the TUN without administrator rights for the app, like Happ's happd. Rights are needed only to install it. If the app crashes, the service takes the tunnel down after 20 seconds.",
            ),
        )
    }

    if (confirmRemoveService) {
        ConfirmDialog(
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
            hint = tr("Адреса разделяются точкой с запятой (;)", "Separate addresses with a semicolon (;)"),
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
        SectionLabel(tr("Обновить", "Updates"))
        Group {
            SwitchRow(tr("Автоматическое обновление подписок", "Update subscriptions automatically"), s.subscriptionAutoUpdate.collect()) {
                s.subscriptionAutoUpdate.set(it)
            }
            RowDivider()
            NumberRow(tr("Интервал обновления (часы)", "Update interval (hours)"), s.subscriptionIntervalHours.collect().takeIf { it > 0 } ?: 1, 1..720) {
                s.subscriptionIntervalHours.set(it)
            }
            RowDivider()
            SwitchRow(tr("Уведомление обновления", "Update notifications"), s.subscriptionUpdateNotifications.collect()) {
                s.subscriptionUpdateNotifications.set(it)
            }
            RowDivider()
            SliderRow(tr("Таймаут запроса", "Request timeout"), s.subscriptionTimeoutSeconds.collect().coerceIn(3, 30), 3..30, tr("сек.", "s")) {
                s.subscriptionTimeoutSeconds.set(it)
            }
        }
        Hint(tr("Установите интервал обновления подписки во время работы приложения в часах.", "How often subscriptions update while the app runs."))
        Gap()
        Group {
            SwitchRow(tr("Обновить при открытии", "Update on start"), s.subscriptionUpdateOnStart.collect()) { s.subscriptionUpdateOnStart.set(it) }
            RowDivider()
            SwitchRow(tr("Пинг при открытии", "Ping on start"), s.pingOnOpen.collect()) { s.pingOnOpen.set(it) }
            RowDivider()
            SwitchRow(tr("Подключаться при открытии", "Connect on start"), s.connectOnOpen.collect()) { s.connectOnOpen.set(it) }
        }
        Hint(tr("Проверки обновления подписки, соединения и/или пинга будут запускаться при каждом запуске программы.", "These run every time the app starts."))
        Gap()
        Group {
            SwitchRow(tr("Запретить добавление дубликатов", "Reject duplicates"), s.rejectDuplicates.collect()) { s.rejectDuplicates.set(it) }
        }
        Hint(tr("Если эта опция включена, программа не будет добавлять серверы и подписки, которые уже есть в списке.", "Servers and subscriptions already in the list aren't added again."))
        Gap()
        Group {
            SwitchRow(tr("Сворачивание подписок", "Collapsible subscriptions"), s.subscriptionsCollapse.collect()) { s.subscriptionsCollapse.set(it) }
        }
        Hint(tr("Позволяет сворачивать подписки в списке серверов. При отключении все подписки будут развёрнуты и не могут быть свёрнуты.", "Subscriptions can be collapsed in the server list; off keeps them all open."))

        SectionLabel(tr("Отправка данных", "Device data"))
        Group {
            SwitchRow(tr("Передавать HWID", "Send HWID"), s.subscriptionSendHwid.collect()) { s.subscriptionSendHwid.set(it) }
            RowDivider()
            val custom = s.deviceHwid.collect()
            SwitchRow(tr("Альтернативный HWID", "Alternative HWID"), custom.isNotBlank(), subtitle = custom.ifBlank { null }) {
                s.deviceHwid.set(if (it) DeviceIdentity.randomHwid() else "")
            }
        }
        Hint(
            tr(
                "При обращении к адресу подписки устройство передаёт версию ОС и HWID; ни то, ни другое не содержит персональных данных. Альтернативный HWID панели считают другим устройством.",
                "Subscription requests carry the OS version and a HWID, neither of them personal. Panels count an alternative HWID as another device.",
            ),
        )

        SectionLabel(tr("Сортировка серверов в подписке", "Server order"))
        val sort = s.subscriptionSort.collect()
        Group {
            RadioRow(tr("Без сортировки", "As sent"), sort == ServerSort.NONE) { s.subscriptionSort.set(ServerSort.NONE) }
            RowDivider()
            RadioRow(tr("Сортировка по пингу", "By delay"), sort == ServerSort.PING) { s.subscriptionSort.set(ServerSort.PING) }
            RowDivider()
            RadioRow(tr("Сортировка по алфавиту", "By name"), sort == ServerSort.NAME) { s.subscriptionSort.set(ServerSort.NAME) }
        }
    }
}

@Composable
private fun Gap() = androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))

// ---- Ping ----

@Composable
fun PingSettings(app: DesktopApp, back: () -> Unit) {
    val s = app.settings
    val type = s.pingType.collect()
    val viaProxy = type == PingType.PROXY_GET || type == PingType.PROXY_HEAD
    Page(tr("Пинг", "Ping"), parent = settingsTitle(), onParent = back) {
        SectionLabel(tr("Тип пинга", "Ping type"))
        Group {
            listOf(
                PingType.PROXY_GET to "via Proxy GET",
                PingType.PROXY_HEAD to "via Proxy HEAD",
                PingType.TCP to "TCP",
                PingType.ICMP to "ICMP",
            ).forEachIndexed { i, (t, label) ->
                if (i > 0) RowDivider()
                RadioRow(label, type == t) { s.pingType.set(t) }
            }
            RowDivider()
            DropdownRow(tr("Режим (via Proxy)", "Mode (via Proxy)"), PingMode.entries, s.pingMode.collect(), {
                when (it) {
                    PingMode.SINGLE -> "default"
                    PingMode.DOUBLE -> "double"
                    PingMode.KEEP_ALIVE -> "keepalive"
                }
            }, enabled = viaProxy) { s.pingMode.set(it) }
        }
        Hint(tr("Применяется только к режимам пинга через прокси. Берётся лучший результат из 2 выполненных запросов.", "Applies to proxy pings only; the better of two requests counts."))
        Hint(tr("double — запросы отправляются в рамках одной сессии ядра с отключённым Keep-Alive. Второй запрос выполняется быстрее за счёт кэширования DNS.", "double: two requests in one core session without keep-alive; the second one gains from cached DNS."))
        Hint(tr("keepalive — запросы отправляются в рамках одной сессии ядра и одного соединения. Второй запрос замеряет чистую скорость ответа через уже установленное TLS-соединение.", "keepalive: two requests over one connection; the second times the reply through an established TLS connection."))
        SectionLabel(tr("Тестовый URL (via Proxy)", "Test URL (via Proxy)"))
        InlineField(s.pingUrl.collect(), Modifier.fillMaxWidth(), enabled = viaProxy) { v -> if (v.startsWith("http")) s.pingUrl.set(v.trim()) }
        SectionLabel(tr("Настройки интерфейса", "Display"))
        Group {
            DropdownRow(tr("Результат пинга", "Ping result"), PingResult.entries, s.pingResult.collect(), {
                when (it) {
                    PingResult.TIME -> tr("Время", "Time")
                    PingResult.ICON -> tr("Значок", "Icon")
                }
            }) { s.pingResult.set(it) }
        }
    }
}
