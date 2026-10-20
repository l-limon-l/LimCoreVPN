import QtQuick
import QtQuick.Controls.Basic
import LimCore

// The logs, with Happ's tabs: the app's own log, the core, the tunnel, connections,
// subscriptions and the service. Files are re-read every 1.5 s while their tab is open.
Page {
    id: page
    title: Theme.tr("Логи", "Logs")
    scroll: false

    readonly property var tabs: [
        ["app", Theme.tr("Основной лог", "App log")],
        ["core", Theme.tr("Лог ядра", "Core log")],
        ["tunnel", Theme.tr("Лог туннеля", "Tunnel log")],
        ["access", Theme.tr("Лог соединений", "Connections")],
        ["subscriptions", Theme.tr("Лог подписок", "Subscriptions log")],
        ["service", Theme.tr("Лог службы", "Service log")],
    ]
    property string tab: "app"
    property string text
    property int appLines: App.log.rowCount()
    Connections {
        target: App.log
        function onAdded() { page.appLines++; if (["app", "subscriptions", "tunnel"].indexOf(page.tab) >= 0) page.reload() }
    }

    function linesWithTag(tag) {
        return App.readLog("app").split("\n").filter((l) => l.indexOf("] [" + tag + "]") >= 0).join("\n")
    }
    function reload() {
        switch (tab) {
        case "app": text = App.readLog("app"); break
        case "subscriptions": text = linesWithTag("SUBSCRIPTION"); break
        // The tunnel: the app's TUN lines followed by what Xray's tun inbound reported.
        case "tunnel": text = [linesWithTag("TUN"), App.readLog("core").split("\n").filter((l) => /tun/i.test(l)).join("\n")].filter((t) => t.length).join("\n"); break
        default: text = App.readLog(tab)
        }
    }
    onTabChanged: reload()
    Component.onCompleted: reload()
    Timer {
        running: ["core", "access", "service", "tunnel"].indexOf(page.tab) >= 0
        repeat: true
        interval: 1500
        onTriggered: page.reload()
    }

    Row {
        id: reportHint
        width: parent.width
        spacing: 8
        height: Math.max(28, reportLabel.implicitHeight)
        MorphIcon { width: 16; height: 16; anchors.verticalCenter: parent.verticalCenter; icon: "Info"; color: Theme.inkMuted }
        LText { id: reportLabel; width: parent.width - 24; wrapMode: Text.Wrap; elide: Text.ElideNone; anchors.verticalCenter: parent.verticalCenter; text: Theme.tr("Нажмите Ctrl+R, чтобы создать отчёт", "Press Ctrl+R to create a report"); color: Theme.inkMuted }
    }
    Item { width: 1; height: 8 }
    // Tabs in a pill strip; the pill under the chosen one slides over to the next choice.
    Item {
        id: strip
        width: parent.width
        height: 42
        Rectangle {
            id: tabsCard
            anchors.left: parent.left
            anchors.right: more.left
            anchors.rightMargin: 6
            height: parent.height
            radius: height / 2
            color: Theme.tile
            clip: true
            Flickable {
                anchors.fill: parent
                anchors.margins: 4
                contentWidth: tabRow.width
                flickableDirection: Flickable.HorizontalFlick
                boundsBehavior: Flickable.StopAtBounds
                // The chosen tab's pill, a shade off the strip (as the phone app's ping picker).
                Rectangle {
                    id: marker
                    height: 34
                    radius: height / 2
                    color: Theme.tileSelected
                    x: tabRow.selectedX
                    width: tabRow.selectedWidth
                    Behavior on x { NumberAnimation { duration: 260; easing.type: Easing.OutCubic } }
                    Behavior on width { NumberAnimation { duration: 260; easing.type: Easing.OutCubic } }
                }
                Row {
                    id: tabRow
                    property real selectedX: 0
                    property real selectedWidth: 0
                    Repeater {
                        model: page.tabs
                        Item {
                            id: tabItem
                            required property var modelData
                            readonly property bool chosen: page.tab === modelData[0]
                            width: label.implicitWidth + 36
                            height: 34
                            onChosenChanged: if (chosen) { tabRow.selectedX = x; tabRow.selectedWidth = width }
                            onXChanged: if (chosen) tabRow.selectedX = x
                            onWidthChanged: if (chosen) tabRow.selectedWidth = width
                            Component.onCompleted: if (chosen) { tabRow.selectedX = x; tabRow.selectedWidth = width }
                            LText {
                                id: label
                                anchors.centerIn: parent
                                text: tabItem.modelData[1]
                                color: tabItem.chosen ? Theme.ink : Theme.inkMuted
                                font.weight: tabItem.chosen ? Font.DemiBold : Font.Normal
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: page.tab = tabItem.modelData[0]
                            }
                        }
                    }
                }
            }
        }
        // Happ keeps the log menu at the end of the tab strip.
        IconButton {
            id: more
            anchors.right: parent.right
            anchors.verticalCenter: parent.verticalCenter
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.toggle()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry { text: Theme.tr("Создать отчёт", "Create a report"); icon: "FileDown"; onTriggered: { menu.close(); App.createReport() } }
                MenuEntry {
                    visible: App.telemetryEnabled
                    text: Theme.tr("Отправить разработчику", "Send to the developer")
                    icon: "Send"
                    onTriggered: { menu.close(); sendLogs.open() }
                }
                MenuEntry { text: Theme.tr("Копировать", "Copy"); icon: "Copy"; onTriggered: { menu.close(); App.copyText(page.text) } }
                MenuEntry {
                    text: Theme.tr("Очистить логи", "Clear logs")
                    icon: "Trash"
                    danger: true
                    onTriggered: { menu.close(); App.clearLogs(); page.reload() }
                }
                // How much Xray writes to the core and access logs.
                MenuDivider {}
                MenuLabel { text: Theme.tr("Уровень логов ядра", "Core log level") }
                Repeater {
                    model: ["none", "error", "warning", "info", "debug"]
                    MenuEntry {
                        required property string modelData
                        text: modelData
                        selected: App.settings.core_log_level === modelData
                        onTriggered: {
                            menu.close()
                            App.settings.core_log_level = modelData
                        }
                    }
                }
            }
        }
    }
    Item { width: 1; height: 10 }
    Rectangle {
        width: parent.width
        height: Math.max(0, parent.height - reportHint.height - 8 - 42 - 10 - 20)
        radius: Theme.cardRadius
        color: Theme.tile
        clip: true

        LText {
            anchors.centerIn: parent
            visible: page.text.trim().length === 0
            text: Theme.tr("Пока пусто", "Nothing yet")
            color: Theme.inkMuted
        }
        ScrollView {
            id: scroller
            anchors.fill: parent
            anchors.margins: 12
            visible: page.text.trim().length > 0
            TextArea {
                id: area
                readOnly: true
                selectByMouse: true
                wrapMode: TextArea.NoWrap
                textFormat: TextEdit.PlainText
                text: page.text
                color: Theme.ink
                selectionColor: Theme.alpha(Theme.primary, 0.35)
                font.family: Theme.mono
                font.pixelSize: 12
                background: null
                // New lines keep the view at the bottom.
                onTextChanged: Qt.callLater(() => { scroller.ScrollBar.vertical.position = 1 - scroller.ScrollBar.vertical.size })
            }
        }
    }

    SendLogsDialog { id: sendLogs }
}
