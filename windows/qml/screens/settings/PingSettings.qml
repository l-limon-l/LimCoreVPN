import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Пинг", "Ping")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property bool viaProxy: s.ping_type === "PROXY_GET" || s.ping_type === "PROXY_HEAD"

    SectionLabel { text: Theme.tr("Тип пинга", "Ping type") }
    Group {
        Repeater {
            model: [["PROXY_GET", "via Proxy GET"], ["PROXY_HEAD", "via Proxy HEAD"], ["TCP", "TCP"], ["ICMP", "ICMP"]]
            Column {
                required property var modelData
                required property int index
                width: parent ? parent.width : 0
                RowDivider { visible: index > 0 }
                RadioRow { title: modelData[1]; selected: page.s.ping_type === modelData[0]; onClicked: page.s.ping_type = modelData[0] }
            }
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Режим (via Proxy)", "Mode (via Proxy)")
            enabled: page.viaProxy
            options: ["SINGLE", "DOUBLE", "KEEP_ALIVE"]
            current: page.s.ping_mode
            labelOf: (v) => v === "SINGLE" ? "default" : v === "DOUBLE" ? "double" : "keepalive"
            onPicked: (v) => page.s.ping_mode = v
        }
        RowDivider {}
        NumberRow { title: Theme.tr("Таймаут (секунды)", "Timeout (seconds)"); from: 1; to: 60; value: page.s.ping_timeout; onChanged: (v) => page.s.ping_timeout = v }
        RowDivider {}
        NumberRow { title: Theme.tr("Серверов в пинге одновременно", "Servers pinged at once"); from: 1; to: 32; value: page.s.ping_concurrency; onChanged: (v) => page.s.ping_concurrency = v }
    }
    Hint { text: Theme.tr("TCP и ICMP проверяют сервер напрямую, мимо VPN, и при подключении тоже. Пинг через прокси проверяет каждый IP-адрес сервера и показывает лучший.", "TCP and ICMP reach the server directly, past the VPN, connected or not. A proxy ping tries every IP address of the server and shows the best.") }
    Hint { text: Theme.tr("Чем больше серверов в пинге одновременно, тем быстрее проверка, но тем больше памяти и соединений нужно на время пинга.", "More servers at once finish sooner but take more memory and connections while pinging.") }
    Hint { text: Theme.tr("Применяется только к режимам пинга через прокси. Берётся лучший результат из 2 выполненных запросов.", "Applies to proxy pings only; the better of two requests counts.") }
    Hint { text: Theme.tr("double — запросы отправляются в рамках одной сессии ядра с отключённым Keep-Alive. Второй запрос выполняется быстрее за счёт кэширования DNS.", "double: two requests in one core session without keep-alive; the second one gains from cached DNS.") }
    Hint { text: Theme.tr("keepalive — запросы отправляются в рамках одной сессии ядра и одного соединения. Второй запрос замеряет чистую скорость ответа через уже установленное TLS-соединение.", "keepalive: two requests over one connection; the second times the reply through an established TLS connection.") }

    SectionLabel { text: Theme.tr("Тестовый URL (via Proxy)", "Test URL (via Proxy)") }
    InlineField {
        width: parent.width
        enabled: page.viaProxy
        text: page.s.ping_url
        onEdited: (v) => { if (v.trim().startsWith("http")) page.s.ping_url = v.trim() }
    }

    SectionLabel { text: Theme.tr("Настройки интерфейса", "Display") }
    Group {
        DropdownRow {
            title: Theme.tr("Результат пинга", "Ping result")
            options: ["PROVIDER", "TIME", "ICON"]
            current: page.s.ping_result_user
            labelOf: (v) => v === "PROVIDER" ? Theme.tr("Как у провайдера", "As the provider sets")
                          : v === "TIME" ? Theme.tr("Время", "Time") : Theme.tr("Значок", "Icon")
            onPicked: (v) => page.s.ping_result_user = v
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Цвет пинга", "Ping color")
            options: ["PROVIDER", "LATENCY", "AVAILABILITY"]
            current: page.s.ping_color_user
            labelOf: (v) => v === "PROVIDER" ? Theme.tr("Как у провайдера", "As the provider sets")
                          : v === "LATENCY" ? Theme.tr("По задержке", "By delay") : Theme.tr("По доступности", "By availability")
            onPicked: (v) => page.s.ping_color_user = v
        }
    }
}
