import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Локальные прокси", "Local proxies")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property bool systemProxy: s.desktop_tunnel_mode === "SYSTEM_PROXY" || s.desktop_tunnel_mode === "MIXED"
    readonly property bool httpOn: s.local_http || systemProxy
    function set(key, value) {
        s[key] = value
    }
    function authHint(mode, name, port) {
        const endpoint = name + " · 127.0.0.1:" + port + ". "
        switch (mode) {
        case "AUTO": return endpoint + Theme.tr("Скопируйте созданные логин и пароль в приложение.", "Copy the generated username and password into your app.")
        case "MANUAL": return endpoint + Theme.tr("Укажите эти же логин и пароль в приложении.", "Use the same username and password in your app.")
        case "FROM_JSON": return endpoint + Theme.tr("Используются данные из JSON. Если их нет, пароль не нужен. Для ссылок пароль создаётся автоматически.",
                                                       "Uses the account in the JSON file, or no password if it has none. Links get a generated password.")
        default: return endpoint + Theme.tr("Пароль не нужен.", "No password required.")
        }
    }

    SectionLabel { text: Theme.tr("Доступ", "Access") }
    Group {
        SwitchRow {
            title: Theme.tr("Разрешить подключения из локальной сети", "Allow connections from the local network")
            subtitle: Theme.tr("Устройства в этой сети смогут подключаться без пароля.", "Devices on this network can connect without a password.")
            checked: page.s.allow_lan
            onToggled: (v) => page.set("allow_lan", v)
        }
        Unfold {
            shown: page.s.allow_lan
            RowDivider {}
            NavRow {
                clickable: false
                title: Theme.tr("Адреса в сети", "Network addresses")
                value: page.s.allow_lan ? (App.localAddresses().join(", ") || "—") : ""
            }
        }
    }

    SectionLabel { text: "SOCKS5" }
    Group {
        NumberRow { title: Theme.tr("Порт SOCKS5 прокси", "SOCKS5 proxy port"); from: 1; to: 65535; value: page.s.local_socks_port; unavailable: [page.s.local_http_port]; onChanged: (v) => page.set("local_socks_port", v) }
        RowDivider {}
        AuthRows { protocol: "socks"; modeKey: "socks_auth"; userKey: "local_proxy_user"; passwordKey: "local_proxy_password"; enabled: !page.s.allow_lan }
    }
    Hint { visible: !page.s.allow_lan; text: page.authHint(page.s.socks_auth, "SOCKS5", page.s.local_socks_port) }

    SectionLabel { text: "HTTP" }
    Group {
        SwitchRow {
            title: Theme.tr("HTTP-прокси", "HTTP proxy")
            subtitle: page.systemProxy ? Theme.tr("Системный прокси использует этот порт без пароля.", "The system proxy uses this port without a password.") : ""
            checked: page.httpOn
            enabled: !page.systemProxy
            onToggled: (v) => page.set("local_http", v)
        }
        Unfold {
            shown: page.httpOn
            RowDivider {}
            NumberRow { title: Theme.tr("Порт HTTP прокси", "HTTP proxy port"); from: 1; to: 65535; value: page.s.local_http_port; unavailable: [page.s.local_socks_port]; onChanged: (v) => page.set("local_http_port", v) }
            RowDivider {}
            AuthRows { protocol: "http"; modeKey: "http_auth"; userKey: "http_user"; passwordKey: "http_password"; enabled: !page.systemProxy && !page.s.allow_lan }
        }
    }
    Hint {
        visible: page.httpOn && !page.systemProxy && !page.s.allow_lan
        text: page.authHint(page.s.http_auth, "HTTP", page.s.local_http_port)
    }
}
