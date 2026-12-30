import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Пинг", "Ping")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property bool viaProxy: s.ping_type_user === "PROXY_GET" || s.ping_type_user === "PROXY_HEAD"

    SectionLabel { text: Theme.tr("Способ проверки", "Test method") }
    Group {
        Repeater {
            model: [["PROXY_GET", Theme.tr("GET через прокси", "GET through proxy")],
                    ["PROXY_HEAD", Theme.tr("HEAD через прокси", "HEAD through proxy")],
                    ["TCP", "TCP"], ["ICMP", "ICMP"]]
            Column {
                required property var modelData
                required property int index
                width: parent ? parent.width : 0
                RowDivider { visible: index > 0 }
                RadioRow { title: modelData[1]; selected: page.s.ping_type_user === modelData[0]; onClicked: page.s.ping_type_user = modelData[0] }
            }
        }
        Unfold {
            shown: page.viaProxy
            RowDivider {}
            DropdownRow {
                title: Theme.tr("Запросы", "Requests")
                options: ["SINGLE", "DOUBLE", "KEEP_ALIVE"]
                current: page.s.ping_mode
                labelOf: (v) => v === "SINGLE" ? Theme.tr("Один запрос", "One request")
                              : v === "DOUBLE" ? Theme.tr("Два запроса", "Two requests") : "Keep-alive"
                onPicked: (v) => page.s.ping_mode = v
            }
            RowDivider {}
            TextRow {
                objectName: "pingAddress"
                title: Theme.tr("Адрес для проверки", "Test URL")
                settingKey: "ping_url"
                fieldWidth: 330
            }
        }
    }
    Hint {
        text: !page.viaProxy
            ? (page.s.ping_type_user === "TCP"
                ? Theme.tr("Проверяет соединение с портом сервера напрямую.", "Opens a direct connection to the server port.")
                : Theme.tr("Проверяет доступность адреса. Некоторые серверы не отвечают на ICMP.", "Checks whether the address responds. Some servers block ICMP."))
            : page.s.ping_mode === "SINGLE"
                ? Theme.tr("Время запроса через прокси включает установку соединения.", "The request through the proxy includes connection setup time.")
            : page.s.ping_mode === "DOUBLE"
                ? Theme.tr("Из двух запросов по разным соединениям выбирается самый быстрый.", "Shows the faster of two requests over separate connections.")
                : Theme.tr("Второй запрос использует то же соединение, если оно доступно. Показывается лучший результат.", "The second request reuses the connection when possible. The faster result is shown.")
    }
    SectionLabel { text: Theme.tr("Ограничения", "Limits") }
    Group {
        NumberRow { title: Theme.tr("Время ожидания, с", "Timeout (seconds)"); from: 1; to: 60; value: page.s.ping_timeout; onChanged: (v) => page.s.ping_timeout = v }
        RowDivider {}
        NumberRow { title: Theme.tr("Одновременные проверки", "Concurrent tests"); from: 1; to: 32; value: page.s.ping_concurrency; onChanged: (v) => page.s.ping_concurrency = v }
    }

    SectionLabel { text: Theme.tr("Отображение", "Display") }
    Group {
        DropdownRow {
            title: Theme.tr("Результат пинга", "Ping result")
            options: ["PROVIDER", "TIME", "ICON"]
            current: page.s.ping_result_user
            labelOf: (v) => v === "PROVIDER" ? Theme.tr("По настройкам провайдера", "Provider default")
                          : v === "TIME" ? Theme.tr("Время", "Time") : Theme.tr("Значок", "Icon")
            onPicked: (v) => page.s.ping_result_user = v
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Цвет пинга", "Ping color")
            options: ["PROVIDER", "LATENCY", "AVAILABILITY"]
            current: page.s.ping_color_user
            labelOf: (v) => v === "PROVIDER" ? Theme.tr("По настройкам провайдера", "Provider default")
                          : v === "LATENCY" ? Theme.tr("По задержке", "By delay") : Theme.tr("По доступности", "By availability")
            onPicked: (v) => page.s.ping_color_user = v
        }
    }
}
