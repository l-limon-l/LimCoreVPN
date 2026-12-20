import QtQuick
import LimCore

// Happ's advanced settings: DNS, sniffing, autostart, the system proxy, the TUN and its provider.
Page {
    id: page
    title: Theme.tr("Дополнительные настройки", "Advanced settings")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property string mode: s.desktop_tunnel_mode
    readonly property bool usesTun: mode === "TUN" || mode === "MIXED"
    readonly property bool setsProxy: mode === "SYSTEM_PROXY" || mode === "MIXED"
    signal navigate(string route)
    function set(key, value) {
        s[key] = value
    }

    SectionLabel { text: Theme.tr("Другие настройки", "Other settings") }
    Group {
        SwitchRow {
            title: Theme.tr("DNS через VPN", "DNS through VPN")
            subtitle: Theme.tr("Заменяет DNS подписки. Запросы и резервный DNS идут через VPN; адрес VPN-сервера определяется отдельно через DoH.", "Overrides subscription DNS. Queries and fallback DNS use the VPN; VPN server addresses use separate DoH bootstrap.")
            checked: page.s.dns_through_vpn
            onToggled: (v) => page.set("dns_through_vpn", v)
        }
        RowDivider {}
        SwitchRow { title: Theme.tr("Использовать локальный DNS", "Use local DNS"); checked: page.s.local_dns; onToggled: (v) => page.set("local_dns", v) }
        RowDivider {}
        SwitchRow { title: Theme.tr("Использовать DNS из JSON", "Use DNS from JSON"); checked: page.s.dns_from_json; onToggled: (v) => page.set("dns_from_json", v) }
        RowDivider {}
        SwitchRow { title: Theme.tr("Включить резолвинг сервера", "Resolve server addresses"); checked: page.s.resolve_server; onToggled: (v) => page.set("resolve_server", v) }
        Unfold {
            shown: page.s.resolve_server
            RowDivider {}
            TextRow { title: Theme.tr("DNS IP для резолвинга сервера", "DNS IP for resolving servers"); fieldWidth: 180; value: page.s.resolve_dns_ip; onEdited: (v) => page.s.resolve_dns_ip = v.trim() }
            RowDivider {}
            TextRow { title: Theme.tr("DNS домен для резолвинга сервера", "DNS domain for resolving servers"); fieldWidth: 280; value: page.s.resolve_dns_domain; onEdited: (v) => page.s.resolve_dns_domain = v.trim() }
        }
        RowDivider {}
        SwitchRow {
            visible: ["linux", "windows"].indexOf(Qt.platform.os) >= 0
            enabled: page.s.kill_switch || (page.s.desktop_tun_provider === "XRAY" && ["TUN", "MIXED"].indexOf(page.s.desktop_tunnel_mode) >= 0)
            title: Theme.tr("Блокировать интернет без VPN", "Block internet without VPN")
            subtitle: Theme.tr("Требуются Xray TUN и служба LimCore. В Linux также нужны nftables. При сбое блокировка сохранится до ручного отключения.",
                               "Requires Xray TUN and the LimCore service. Linux also requires nftables. After a crash the block remains until you disconnect.")
            checked: page.s.kill_switch
            onToggled: (v) => page.set("kill_switch", v)
        }
        RowDivider { visible: lanAccess.visible }
        SwitchRow {
            id: lanAccess
            visible: ["linux", "windows"].indexOf(Qt.platform.os) >= 0 && page.s.kill_switch
            title: Theme.tr("Разрешить локальную сеть", "Allow local network")
            checked: page.s.kill_switch_lan
            onToggled: (v) => page.set("kill_switch_lan", v)
        }
        RowDivider { visible: ["linux", "windows"].indexOf(Qt.platform.os) >= 0 }
        SwitchRow {
            title: Theme.tr("Переключать на рабочий сервер", "Switch to a working server")
            subtitle: Theme.tr("При наличии трафика после двух неудачных проверок искать замену в той же подписке", "After two failed checks during traffic, try other servers in the same subscription")
            checked: page.s.auto_switch
            onToggled: (v) => page.set("auto_switch", v)
        }
        RowDivider {}
        SwitchRow { title: Theme.tr("Анализ пакетов", "Packet sniffing"); checked: page.s.sniffing; onToggled: (v) => page.set("sniffing", v) }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Торренты в обход VPN", "Bypass torrents")
            subtitle: Theme.tr("BitTorrent идёт напрямую, мимо сервера: провайдер VPN не видит торренты", "BitTorrent goes direct, not through the server, so the VPN provider doesn't see torrents")
            checked: page.s.torrent_bypass
            onToggled: (v) => page.set("torrent_bypass", v)
        }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Автозапуск", "Launch at login")
            subtitle: App.isPackaged ? "" : Theme.tr("Доступно в установленной версии", "Available in the installed app")
            enabled: App.isPackaged
            checked: App.launchAtLogin
            onToggled: (v) => App.launchAtLogin = v
        }
        Unfold {
            shown: App.launchAtLogin
            RowDivider {}
            SwitchRow {
                title: Theme.tr("Запуск в свернутом режиме (только при автозапуске)", "Start minimized (at login only)")
                checked: page.s.desktop_start_minimized
                onToggled: (v) => page.s.desktop_start_minimized = v
            }
        }
        RowDivider {}
        SwitchRow { title: Theme.tr("Системный прокси", "System proxy"); checked: page.setsProxy; onToggled: (v) => App.setTunnelMode(page.usesTun, v) }
        // Happ shows the proxy's exceptions only while it is set.
        Unfold {
            shown: page.setsProxy
            RowDivider {}
            SwitchRow {
                title: Theme.tr("Не использовать системный прокси для локальных адресов", "Bypass the system proxy for local addresses")
                checked: page.s.desktop_bypass_local
                onToggled: (v) => page.set("desktop_bypass_local", v)
            }
            RowDivider {}
            NavRow {
                title: Theme.tr("Исключения системного прокси", "System proxy exceptions")
                value: page.s.desktop_proxy_exceptions
                onClicked: exceptions.open()
            }
        }
        RowDivider {}
        SwitchRow { title: "TUN"; checked: page.usesTun; onToggled: (v) => App.setTunnelMode(v, page.setsProxy) }
        // The provider and its DNS belong to the TUN, so they unfold under it.
        Unfold {
            shown: page.usesTun
            RowDivider {}
            // Happ's tun-type: Xray's own tun inbound, or sing-box / tun2proxy in front of Xray's SOCKS inbound.
            DropdownRow {
                title: Theme.tr("Провайдер TUN", "TUN provider")
                subtitle: page.s.desktop_tun_provider === "TUN2PROXY" && page.s.per_app_mode !== "OFF"
                          ? Theme.tr("Прокси для приложений с tun2proxy не работает", "Per-app proxy doesn't work with tun2proxy") : ""
                options: ["XRAY", "SINGBOX", "TUN2PROXY"]
                current: page.s.desktop_tun_provider
                labelOf: (v) => v === "SINGBOX" ? "Sing-box" : v === "TUN2PROXY" ? "tun2proxy" : "Xray TUN"
                onPicked: (v) => page.set("desktop_tun_provider", v)
            }
            Unfold {
                shown: page.s.desktop_tun_provider === "SINGBOX"
                RowDivider {}
                DropdownRow {
                    title: Theme.tr("Режим TUN", "TUN mode")
                    options: ["SYSTEM", "GVISOR", "MIXED"]
                    current: page.s.desktop_tun_stack
                    labelOf: (v) => v === "GVISOR" ? "gVisor" : v === "MIXED" ? "Mixed" : "System"
                    onPicked: (v) => page.set("desktop_tun_stack", v)
                }
                RowDivider {}
                // C4: the user's own sing-box configuration instead of LimCore's.
                DropdownRow {
                    title: Theme.tr("Конфигурация TUN", "TUN configuration")
                    subtitle: page.s.desktop_tun_custom.length > 0
                              ? Theme.tr("Прокси для приложений недоступен при пользовательской конфигурации", "Per-app proxy is unavailable with a custom configuration") : ""
                    options: ["DEFAULT", "CUSTOM"]
                    current: page.s.desktop_tun_custom.length > 0 ? "CUSTOM" : "DEFAULT"
                    labelOf: (v) => v === "CUSTOM" ? Theme.tr("Пользовательская…", "Custom…") : Theme.tr("По умолчанию", "Default")
                    onPicked: (v) => {
                        if (v === "DEFAULT") page.set("desktop_tun_custom", "")
                        else page.editTunConfig()
                    }
                }
                NavRow {
                    visible: page.s.desktop_tun_custom.length > 0
                    title: Theme.tr("Изменить конфигурацию TUN", "Edit the TUN configuration")
                    onClicked: page.editTunConfig()
                }
            }
            RowDivider {}
            SwitchRow { title: Theme.tr("Включить DNS для TUN", "DNS for the TUN"); checked: page.s.desktop_tun_dns; onToggled: (v) => page.set("desktop_tun_dns", v) }
            Unfold {
                shown: page.s.desktop_tun_dns
                RowDivider {}
                TextRow {
                    title: Theme.tr("Адрес DNS для TUN", "TUN DNS address")
                    subtitle: Theme.tr("Если в активном профиле маршрутизации задан удалённый DNS, используется он", "The active routing profile's remote DNS takes precedence")
                    fieldWidth: 160
                    value: page.s.vpn_dns
                    onEdited: (v) => { if (App.validCidr(v.trim())) page.set("vpn_dns", v.trim()) }
                }
            }
        }
        RowDivider {}
        NavRow {
            readonly property int count: page.s.excluded_routes.split("\n").filter((l) => l.trim().length > 0).length
            title: Theme.tr("Исключённые маршруты", "Excluded routes")
            value: count > 0 ? String(count) : ""
            onClicked: page.navigate("excludedRoutes")
        }
    }

    TextAreaDialog {
        id: exceptions
        title: Theme.tr("Исключения системного прокси", "System proxy exceptions")
        initial: page.s.desktop_proxy_exceptions
        hint: Theme.tr("Адреса разделяются точкой с запятой (;)", "Separate addresses with a semicolon (;)")
        onSaved: (text) => page.set("desktop_proxy_exceptions", text.trim())
    }

    function editTunConfig() {
        if (page.s.desktop_tun_custom.length > 0) {
            tunEditor.initial = page.s.desktop_tun_custom
            tunEditor.open()
        } else {
            App.requestTunTemplate()
        }
    }
    Connections {
        target: App
        function onTunTemplateReady(config, error) {
            if (error.length > 0) return App.showMessage(error)
            tunEditor.initial = config
            tunEditor.open()
        }
    }
    TextAreaDialog {
        id: tunEditor
        title: Theme.tr("Конфигурация TUN (sing-box)", "TUN configuration (sing-box)")
        hint: Theme.tr("Конфигурация sing-box для провайдера TUN. Выход «proxy» (сервер LimCore), выход «direct» и первые правила маршрутизации LimCore заполняет сам; файлы и раздел experimental не принимаются.",
                       "A sing-box configuration for the TUN provider. LimCore fills the \"proxy\" outbound (its server), the \"direct\" outbound and the first routing rules itself; files and the experimental section aren't accepted.")
        onSaved: (text) => {
            const problem = App.tunCustomProblem(text)
            if (problem.length > 0) return App.showMessage(problem, 6000)
            page.set("desktop_tun_custom", text.trim())
        }
    }
}
