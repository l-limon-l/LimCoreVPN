import QtQuick
import LimCore

// Inbounds, as in Happ: SOCKS5 always there, HTTP on a switch.
Page {
    id: page
    title: "Inbounds"
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property bool systemProxy: s.desktop_tunnel_mode === "SYSTEM_PROXY" || s.desktop_tunnel_mode === "MIXED"
    function set(key, value) {
        s[key] = value
        App.connection.reconnectIfActive()
    }
    function authHint(mode, name) {
        switch (mode) {
        case "AUTO": return Theme.tr("Логин и пароль созданы автоматически и защищают " + name + " inbound.", "Generated credentials protect the " + name + " inbound.")
        case "MANUAL": return Theme.tr("Логин и пароль выше защищают " + name + " inbound.", "The credentials above protect the " + name + " inbound.")
        case "FROM_JSON": return Theme.tr("Берутся логин и пароль inbound этого протокола из JSON-конфигурации сервера.", "The server's JSON config provides the credentials.")
        default: return Theme.tr("Авторизация не применяется. Поэтому изменений в inbound не происходит.", "No authorization: the inbound is left as it is.")
        }
    }

    SectionLabel { text: "SOCKS5" }
    Group {
        NumberRow { title: Theme.tr("Порт SOCKS5 прокси", "SOCKS5 port"); from: 1; to: 65535; value: page.s.local_socks_port; onChanged: (v) => page.set("local_socks_port", v) }
        RowDivider {}
        AuthRows { modeKey: "socks_auth"; userKey: "local_proxy_user"; passwordKey: "local_proxy_password" }
    }
    Hint { text: page.authHint(page.s.socks_auth, "SOCKS5") }

    SectionLabel { text: "HTTP" }
    Group {
        SwitchRow {
            title: Theme.tr("Включить HTTP-inbound", "Enable HTTP inbound")
            checked: page.s.local_http || page.systemProxy
            enabled: !page.systemProxy
            onToggled: (v) => page.set("local_http", v)
        }
        RowDivider {}
        NumberRow { title: Theme.tr("Порт HTTP прокси", "HTTP port"); from: 1; to: 65535; value: page.s.local_http_port; onChanged: (v) => page.set("local_http_port", v) }
        RowDivider {}
        AuthRows { modeKey: "http_auth"; userKey: "http_user"; passwordKey: "http_password"; enabled: !page.systemProxy }
    }
    Hint {
        text: page.systemProxy
              ? Theme.tr("Пока включён системный прокси, HTTP-inbound остаётся включённым и не защищён авторизацией.", "While the system proxy is on, the HTTP inbound stays on without authorization.")
              : page.authHint(page.s.http_auth, "HTTP")
    }
}
