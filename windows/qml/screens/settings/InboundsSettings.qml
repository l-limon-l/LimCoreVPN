import QtQuick
import LimCore

// Inbounds in Happ's layout: SOCKS5 is always there (port, authorization); HTTP has its switch
// and shows its port and authorization while it's on.
Page {
    id: page
    title: "Inbounds"
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property bool systemProxy: s.desktop_tunnel_mode === "SYSTEM_PROXY" || s.desktop_tunnel_mode === "MIXED"
    readonly property bool httpOn: s.local_http || systemProxy
    function set(key, value) {
        s[key] = value
    }
    // SOCKS5 and HTTP can't share a port (the second inbound wouldn't open).
    function setPort(key, value, other) {
        if (value === other) {
            App.showMessage(Theme.tr("У SOCKS5 и HTTP должны быть разные порты", "SOCKS5 and HTTP need different ports"))
            return
        }
        page.set(key, value)
    }

    function authHint(mode, name, port) {
        switch (mode) {
        case "AUTO": return Theme.tr("Пароль создаётся автоматически и применяется к " + name + " inbound с портом " + port + ". Если конфигурация в формате JSON, inbound принудительно перезаписывается, чтобы включить авторизацию.",
                                     "A password is generated and applied to the " + name + " inbound with port " + port + ". For a JSON config the inbound is overwritten to enable authorization.")
        case "MANUAL": return Theme.tr("Логин и пароль из полей выше применяются к " + name + " inbound с портом " + port + ". Если конфигурация в формате JSON, inbound принудительно перезаписывается, чтобы включить авторизацию.",
                                       "The user and password above are applied to the " + name + " inbound with port " + port + ". For a JSON config the inbound is overwritten to enable authorization.")
        case "FROM_JSON": return Theme.tr("Для JSON-конфигурации: если у " + name + " inbound с портом " + port + " уже есть данные авторизации, он не меняется и они используются в туннеле. Для конфигураций из ссылок пароль создаётся автоматически.",
                                          "For a JSON config: if the " + name + " inbound with port " + port + " already has an account, it's kept and used for the tunnel. Configs from links get a generated password.")
        default: return Theme.tr("Авторизация не применяется. Поэтому изменений в inbound не происходит.", "Authorization isn't applied, so the inbounds are left as they are.")
        }
    }

    Hint {
        visible: page.s.allow_lan
        text: Theme.tr("Пока подключения из LAN разрешены, inbounds не защищены авторизацией.", "While LAN connections are allowed, the inbounds aren't protected with authorization.")
    }

    SectionLabel { text: "SOCKS5" }
    Group {
        NumberRow { title: Theme.tr("Порт SOCKS5 прокси", "SOCKS5 proxy port"); from: 1; to: 65535; value: page.s.local_socks_port; onChanged: (v) => page.setPort("local_socks_port", v, page.s.local_http_port) }
        RowDivider {}
        AuthRows { protocol: "socks"; modeKey: "socks_auth"; userKey: "local_proxy_user"; passwordKey: "local_proxy_password"; enabled: !page.s.allow_lan }
    }
    Hint { text: page.authHint(page.s.socks_auth, "SOCKS", page.s.local_socks_port) }

    SectionLabel { text: "HTTP" }
    Group {
        SwitchRow {
            title: Theme.tr("Включить HTTP-inbound", "Enable HTTP inbound")
            checked: page.httpOn
            enabled: !page.systemProxy
            onToggled: (v) => page.set("local_http", v)
        }
        Unfold {
            shown: page.httpOn
            RowDivider {}
            NumberRow { title: Theme.tr("Порт HTTP прокси", "HTTP proxy port"); from: 1; to: 65535; value: page.s.local_http_port; onChanged: (v) => page.setPort("local_http_port", v, page.s.local_socks_port) }
            RowDivider {}
            AuthRows { protocol: "http"; modeKey: "http_auth"; userKey: "http_user"; passwordKey: "http_password"; enabled: !page.systemProxy && !page.s.allow_lan }
        }
    }
    Hint {
        visible: page.httpOn
        text: page.systemProxy
              ? Theme.tr("Пока включён системный прокси, HTTP-inbound остаётся включённым и не защищён авторизацией.", "While the system proxy is on, the HTTP inbound stays on without authorization.")
              : page.authHint(page.s.http_auth, "HTTP", page.s.local_http_port)
    }
}
