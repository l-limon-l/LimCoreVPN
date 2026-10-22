import QtQuick
import LimCore

// The settings tree's root, as Happ's: interface, tunnel, more, other, about.
Page {
    id: page
    title: Theme.tr("Настройки", "Settings")
    signal navigate(string route)
    signal leave(string section)

    readonly property var s: App.settings
    function set(key, value) {
        App.settings[key] = value
    }

    SectionLabel { text: Theme.tr("Настройки интерфейса", "Interface") }
    Group {
        DropdownRow {
            title: Theme.tr("Язык", "Language")
            options: ["AUTO", "ENGLISH", "RUSSIAN"]
            current: page.s.language
            labelOf: (v) => v === "AUTO" ? Theme.tr("Системный", "System") : v === "ENGLISH" ? "English" : "Русский"
            onPicked: (v) => page.s.language = v
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Тема", "Theme")
            options: ["SYSTEM", "DARK", "LIGHT"]
            current: page.s.theme
            labelOf: (v) => v === "SYSTEM" ? Theme.tr("Системная", "System") : v === "DARK" ? Theme.tr("Тёмная", "Dark") : Theme.tr("Светлая", "Light")
            onPicked: (v) => page.s.theme = v
        }
        RowDivider {}
        NavRow { title: Theme.tr("Цвета", "Colors"); onClicked: page.navigate("colors") }
        RowDivider {}
        NavRow { title: Theme.tr("Настройки интерфейса", "Interface settings"); onClicked: page.navigate("interface") }
        RowDivider {}
        NavRow { title: Theme.tr("Мем-настройки", "Meme settings"); onClicked: page.navigate("meme") }
    }

    SectionLabel { text: Theme.tr("Настройки туннеля", "Tunnel") }
    Group {
        NavRow { title: Theme.tr("Правила маршрутизации", "Routing rules"); value: App.activeRoutingName; onClicked: page.navigate("routing") }
        RowDivider {}
        NavRow { title: Theme.tr("Настройки прокси для приложений", "Per-app proxy"); onClicked: page.navigate("perApp") }
        RowDivider {}
        // Fragmentation and its noise; the options unfold under the switch, as in Happ.
        SwitchRow {
            title: Theme.tr("Включить фрагментацию", "Fragmentation")
            checked: page.s.fragment_enabled
            onToggled: (v) => page.set("fragment_enabled", v)
        }
        Unfold {
            shown: page.s.fragment_enabled
            RowDivider {}
            DropdownRow {
                title: Theme.tr("Пакеты фрагментации", "Packets")
                options: ["tlshello", "1-1", "1-2", "1-3", "1-5"]
                current: page.s.fragment_packets
                onPicked: (v) => page.set("fragment_packets", v)
            }
            RowDivider {}
            TextRow { title: Theme.tr("Длина фрагмента (мин-макс)", "Length (min-max)"); fieldWidth: 110; value: page.s.fragment_length; onEdited: (v) => page.set("fragment_length", v.trim()) }
            RowDivider {}
            TextRow { title: Theme.tr("Задержка фрагментации (мин-макс)", "Interval (min-max)"); fieldWidth: 110; value: page.s.fragment_interval; onEdited: (v) => page.set("fragment_interval", v.trim()) }
            RowDivider {}
            TextRow { title: Theme.tr("Максимальное разделение фрагмента (мин-макс)", "Max split (min-max)"); fieldWidth: 110; value: page.s.fragment_max_split; onEdited: (v) => page.set("fragment_max_split", v.trim()) }
            RowDivider {}
            SwitchRow { title: Theme.tr("Включить шумы", "Noise"); checked: page.s.fragment_noises; onToggled: (v) => page.set("fragment_noises", v) }
            Unfold {
                shown: page.s.fragment_noises
                RowDivider {}
                DropdownRow {
                    title: Theme.tr("Тип шума", "Noise type")
                    options: ["rand", "str", "hex", "base64"]
                    current: page.s.noise_type
                    onPicked: (v) => page.set("noise_type", v)
                }
                RowDivider {}
                TextRow { title: Theme.tr("Пакет шума", "Noise packet"); fieldWidth: 110; value: page.s.noise_packet; onEdited: (v) => page.set("noise_packet", v.trim()) }
                RowDivider {}
                TextRow { title: Theme.tr("Задержка шума (мин-макс)", "Noise delay (min-max)"); fieldWidth: 110; value: page.s.noise_delay; onEdited: (v) => page.set("noise_delay", v.trim()) }
            }
        }
        RowDivider {}
        // Happ's AntiFilter: byedpi in front of the server connection; it replaces the fragmentation above.
        SwitchRow {
            title: "AntiFilter (byedpi)"
            subtitle: page.s.byedpi && page.s.fragment_enabled ? Theme.tr("Вместо фрагментации Xray", "Instead of Xray's fragmentation") : ""
            checked: page.s.byedpi
            onToggled: (v) => page.set("byedpi", v)
        }
        Unfold {
            shown: page.s.byedpi
            RowDivider {}
            TextRow {
                title: Theme.tr("Параметры byedpi", "byedpi options")
                fieldWidth: 300
                value: page.s.byedpi_args
                onEdited: (v) => page.set("byedpi_args", v.trim())
            }
            Hint {
                leftPadding: 16
                rightPadding: 16
                bottomPadding: 12
                text: Theme.tr("Соединение с сервером идёт через byedpi: он делит, переставляет и подделывает первые пакеты, чтобы DPI не узнал протокол. Параметры — как в командной строке byedpi (--split, --disorder, --fake, --tlsrec, --auto…). Файлы не принимаются: данные указываются после двоеточия (--fake-data :…). На Linux работает в режиме системного прокси.",
                               "The connection to the server goes through byedpi, which splits, reorders and fakes its first packets so DPI doesn't recognise the protocol. Options as on byedpi's command line (--split, --disorder, --fake, --tlsrec, --auto…). Files aren't accepted: give data after a colon (--fake-data :…). On Linux it works in the system proxy mode.")
            }
        }
        RowDivider {}
        SwitchRow { title: Theme.tr("Включить мультиплексор", "Multiplexing (mux)"); checked: page.s.mux; onToggled: (v) => page.set("mux", v) }
        Unfold {
            shown: page.s.mux
            RowDivider {}
            NumberRow { title: Theme.tr("TCP соединения (диапазон от -1 до 1024)", "TCP connections (-1…1024)"); from: -1; to: 1024; value: page.s.mux_concurrency; onChanged: (v) => page.set("mux_concurrency", v) }
            RowDivider {}
            NumberRow { title: Theme.tr("XUDP соединения (диапазон от -1 до 1024)", "XUDP connections (-1…1024)"); from: -1; to: 1024; value: page.s.mux_xudp; onChanged: (v) => page.set("mux_xudp", v) }
            RowDivider {}
            DropdownRow {
                title: Theme.tr("Обработка QUIC", "QUIC handling")
                options: ["reject", "allow", "skip"]
                current: page.s.mux_quic
                labelOf: (v) => v === "reject" ? Theme.tr("Отклонять", "Reject") : v === "allow" ? Theme.tr("Разрешать", "Allow") : Theme.tr("Пропускать мимо mux", "Skip mux")
                onPicked: (v) => page.set("mux_quic", v)
            }
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Предпочитаемый тип IP", "Preferred IP")
            options: ["IPV4", "IPV6", "IPV4_IPV6"]
            current: page.s.ip_mode
            labelOf: (v) => v === "IPV4" ? "IPv4" : v === "IPV6" ? "IPv6" : "Auto"
            onPicked: (v) => page.set("ip_mode", v)
        }
        RowDivider {}
        NavRow {
            title: "Inbounds"
            value: page.s.socks_auth === "DISABLED" && !page.s.local_http ? Theme.tr("Отключено", "Off") : Theme.tr("Включено", "On")
            onClicked: page.navigate("inbounds")
        }
    }

    SectionLabel { text: Theme.tr("Дополнительные настройки", "More") }
    Group {
        NavRow { title: Theme.tr("Дополнительные настройки", "Advanced settings"); onClicked: page.navigate("advanced") }
        RowDivider {}
        NavRow { title: Theme.tr("Подписки", "Subscriptions"); onClicked: page.navigate("subscriptions") }
        RowDivider {}
        NavRow { title: Theme.tr("Пинг", "Ping"); onClicked: page.navigate("ping") }
        RowDivider {}
        SwitchRow { title: Theme.tr("Разрешить подключения из LAN", "Allow LAN connections"); checked: page.s.allow_lan; onToggled: (v) => page.set("allow_lan", v) }
        // Happ's "Current IP": where LAN devices find the proxies.
        Unfold {
            shown: page.s.allow_lan
            RowDivider {}
            NavRow { clickable: false; title: Theme.tr("Текущий IP", "Current IP"); value: page.s.allow_lan ? App.localAddresses().join(", ") : "" }
            RowDivider {}
            NavRow { clickable: false; title: Theme.tr("SOCKS5 прокси", "SOCKS5 proxy"); value: (App.localAddresses()[0] || "0.0.0.0") + ":" + page.s.local_socks_port }
            RowDivider {}
            NavRow { clickable: false; title: Theme.tr("HTTP прокси", "HTTP proxy"); value: (App.localAddresses()[0] || "0.0.0.0") + ":" + page.s.local_http_port }
        }
    }

    SectionLabel { text: Theme.tr("Другие", "Other") }
    Group {
        NavRow { title: Theme.tr("Логи", "Logs"); onClicked: page.leave("logs") }
        RowDivider {}
        NavRow { title: Theme.tr("Создать отчёт", "Create a report"); subtitle: Theme.tr("Логи и сводка в zip в папке «Загрузки»", "Logs and a summary in a zip in Downloads"); onClicked: App.createReport() }
        RowDivider {}
        // Telemetry (core/Telemetry), only in builds that have a server for it.
        Unfold {
            shown: App.telemetryEnabled
            SwitchRow {
                title: Theme.tr("Анонимная статистика", "Anonymous statistics")
                subtitle: Theme.tr("Раз в день: случайный ID установки, версии приложения и системы, страна (по часовому поясу) и сколько подключений не удалось, без адресов и имён",
                                   "Once a day: a random install id, app and system versions, the country (from the time zone), and how many connections failed, without addresses or names")
                checked: page.s.telemetry_usage
                onToggled: (v) => page.set("telemetry_usage", v)
            }
            RowDivider {}
            DropdownRow {
                title: Theme.tr("Отчёты об ошибках", "Error reports")
                subtitle: Theme.tr("Падения и ошибки подключения с концом лога, без адресов, ссылок и ключей",
                                   "Crashes and connection errors with the end of the log, without addresses, links or keys")
                options: ["ASK", "ALWAYS", "NEVER"]
                current: page.s.telemetry_errors
                labelOf: (v) => v === "ASK" ? Theme.tr("Спрашивать", "Ask") : v === "ALWAYS" ? Theme.tr("Отправлять сами", "Send automatically") : Theme.tr("Не отправлять", "Don't send")
                onPicked: (v) => page.set("telemetry_errors", v)
            }
            RowDivider {}
        }
        NavRow { title: Theme.tr("Сброс", "Reset"); danger: true; onClicked: page.navigate("reset") }
    }

    SectionLabel { text: Theme.tr("О программе", "About") }
    Group {
        NavRow { title: Theme.tr("Часто задаваемые вопросы", "FAQ"); onClicked: App.openUrl("https://github.com/l-limon-l/LimCoreVPN#readme") }
        RowDivider {}
        NavRow { title: Theme.tr("URL-схемы", "URL schemes"); onClicked: page.navigate("urlSchemes") }
        RowDivider {}
        NavRow { title: Theme.tr("О программе", "About"); onClicked: page.leave("about") }
    }
}
