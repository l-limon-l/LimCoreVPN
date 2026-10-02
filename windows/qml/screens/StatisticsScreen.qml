import QtQuick
import LimCore
import "../Format.js" as Format

// Happ's statistics: the server, proxy throughput, proxy usage, direct usage; then totals.
Page {
    id: page
    title: Theme.tr("Статистика", "Statistics")
    readonly property var connection: App.connection
    readonly property bool connected: connection.state === 2
    readonly property var traffic: connection.traffic
    readonly property var summary: App.trafficSummary
    property real now: Date.now()
    Timer { running: page.connected; repeat: true; interval: 1000; triggeredOnStart: true; onTriggered: page.now = Date.now() }
    function dash(value) { return connected ? value : "-" }
    function bytes(v) { return Format.bytes(v || 0, Theme.ru) }
    function speed(v) { return Format.speed(v || 0, Theme.ru) }

    SectionLabel { text: Theme.tr("Сервер", "Server") }
    Group {
        NavRow {
            clickable: false
            title: Theme.tr("Время начала", "Started")
            value: page.connected ? Format.dateTimeSeconds(page.connection.since) : Theme.tr("Не подключён", "Not connected")
        }
        RowDivider {}
        NavRow { clickable: false; title: Theme.tr("Время подключения", "Connected for"); value: page.dash(Format.duration(page.now - page.connection.since)) }
    }
    SectionLabel { text: Theme.tr("Пропускная способность прокси", "Proxy throughput") }
    Group {
        NavRow { clickable: false; title: Theme.tr("Загрузка", "Download"); value: page.dash(page.speed(page.traffic.proxyDown)) }
        RowDivider {}
        NavRow { clickable: false; title: Theme.tr("Выгрузка", "Upload"); value: page.dash(page.speed(page.traffic.proxyUp)) }
    }
    SectionLabel { text: Theme.tr("Использование данных через прокси", "Data through the proxy") }
    Group {
        NavRow { clickable: false; title: Theme.tr("Загрузка", "Download"); value: page.dash(page.bytes(page.traffic.proxyDownTotal)) }
        RowDivider {}
        NavRow { clickable: false; title: Theme.tr("Выгрузка", "Upload"); value: page.dash(page.bytes(page.traffic.proxyUpTotal)) }
    }
    SectionLabel { text: Theme.tr("Прямое использование данных", "Direct data") }
    Group {
        NavRow { clickable: false; title: Theme.tr("Прямая загрузка", "Direct download"); value: page.dash(page.bytes(page.traffic.directDownTotal)) }
        RowDivider {}
        NavRow { clickable: false; title: Theme.tr("Прямая выгрузка", "Direct upload"); value: page.dash(page.bytes(page.traffic.directUpTotal)) }
    }
    SectionLabel { text: Theme.tr("Всего", "Totals") }
    Group {
        NavRow { clickable: false; title: Theme.tr("Сегодня", "Today"); value: page.bytes(page.summary.today) }
        RowDivider {}
        NavRow { clickable: false; title: Theme.tr("За месяц", "This month"); value: page.bytes(page.summary.month) }
        RowDivider {}
        NavRow { clickable: false; title: Theme.tr("За всё время", "All time"); value: page.bytes(page.summary.total) }
    }
}
