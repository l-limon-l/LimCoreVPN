import QtQuick
import LimCore
import "../Format.js" as Format

// The connection panel: the transport picker, the power button with the state and speeds under
// it, and the selected server above the ping button, as in Happ.
Rectangle {
    id: panel
    property bool compact: false
    signal showServers()
    readonly property real neededHeight: centerArea.y + details.implicitHeight + 112 + selectedBox.implicitHeight + 46
    readonly property var connection: App.connection
    readonly property int state_: connection.state
    readonly property bool connected: state_ === 2
    readonly property string error: connection.error
    readonly property bool needsService: error === "needs-service" || error === "service-outdated"

    radius: Theme.panelRadius
    color: Theme.panelOnWindow

    IconButton {
        id: browseServers
        objectName: "compactShowServers"
        visible: panel.compact
        anchors.left: parent.left
        anchors.leftMargin: 12
        anchors.verticalCenter: transport.verticalCenter
        icon: "ChevronDown"
        tooltip: Theme.tr("К списку серверов", "Show server list")
        onClicked: panel.showServers()
    }
    TransportDropdown {
        id: transport
        anchors.top: parent.top
        anchors.topMargin: panel.compact ? 12 : 22
        anchors.right: parent.right
        anchors.rightMargin: 24
        width: Math.max(0, Math.min(260, parent.width - (panel.compact ? browseServers.width + 46 : 48)))
    }
    ReconnectHint {
        id: reconnect
        anchors.top: transport.bottom
        anchors.topMargin: 10
        anchors.right: transport.right
        width: transport.width
        z: 1
    }

    SecondaryButton {
        id: unblock
        width: Math.min(implicitWidth, panel.width - 32)
        visible: ["linux", "windows"].indexOf(Qt.platform.os) >= 0 && App.settings.kill_switch_active && panel.state_ === 0
        anchors.top: transport.bottom
        anchors.topMargin: 8
        anchors.horizontalCenter: parent.horizontalCenter
        text: Theme.tr("Интернет заблокирован · Снять", "Internet blocked · Unblock")
        onClicked: panel.connection.disconnectNow()
        z: 2
    }

    // Milliseconds since the connection came up, ticking every second.
    property real now: Date.now()
    Timer {
        running: panel.connected
        repeat: true
        interval: 1000
        triggeredOnStart: true
        onTriggered: panel.now = Date.now()
    }

    // Keep connection status and service actions between the toolbar and the server card.
    Flickable {
        id: centerArea
        anchors.top: unblock.visible ? unblock.bottom : reconnect.visible ? reconnect.bottom : transport.bottom
        anchors.topMargin: 8
        anchors.bottom: selectedBox.top
        anchors.bottomMargin: panel.compact ? 18 : 28
        anchors.horizontalCenter: parent.horizontalCenter
        width: parent.width - 32
        clip: true
        contentWidth: width
        contentHeight: Math.max(height, controls.implicitHeight)
        interactive: contentHeight > height
        boundsBehavior: Flickable.StopAtBounds

        Column {
            id: controls
            width: centerArea.width
            y: Math.max(0, (centerArea.height - implicitHeight) / 2)

            Item {
                width: parent.width
                height: Math.max(panel.compact ? 96 : 120, Math.min(260, width, centerArea.height - details.implicitHeight - 12))
                PowerButton {
                    anchors.centerIn: parent
                    scale: parent.height / height
                    state_: panel.state_
                    onClicked: panel.connection.toggle()
                }
            }
            Item { width: 1; height: 12 }
            Column {
                id: details
                width: parent.width
                LText {
                    id: status
                    anchors.horizontalCenter: parent.horizontalCenter
                    font.pixelSize: 16
                    font.family: panel.connected ? Theme.mono : Theme.font
                    color: Theme.inkMuted
                    text: {
                        switch (panel.state_) {
                        case 1: return Theme.tr("Подключение…", "Connecting…")
                        case 2: return Format.duration(panel.now - panel.connection.since)
                        case 3: return Theme.tr("Отключение…", "Disconnecting…")
                        default: return Theme.tr("Не подключено", "Not connected")
                        }
                    }
                }
                // Speeds unfold under the timer once connected.
                Item {
                    width: parent.width
                    height: panel.connected ? 34 : 0
                    clip: true
                    Behavior on height { enabled: !Theme.reduceMotion; NumberAnimation { duration: 260; easing.type: Easing.OutQuint } }
                    Row {
                        anchors.horizontalCenter: parent.horizontalCenter
                        anchors.bottom: parent.bottom
                        spacing: 20
                        opacity: panel.connected ? 1 : 0
                        Behavior on opacity { enabled: !Theme.reduceMotion; NumberAnimation { duration: 260 } }
                        Speed { icon: "ArrowDown"; value: (panel.connection.traffic.proxyDown || 0) + (panel.connection.traffic.directDown || 0) }
                        Speed { icon: "ArrowUp"; value: (panel.connection.traffic.proxyUp || 0) + (panel.connection.traffic.directUp || 0) }
                    }
                }
                // Settings → Interface → «Показывать статистику на главном окне» (B11).
                Item {
                    id: statsBox
                    readonly property bool shown: panel.connected && App.settings.main_stats
                    readonly property var t: panel.connection.traffic
                    readonly property var ip: panel.connection.exitIp
                    width: parent.width
                    height: shown ? stats.implicitHeight + 14 : 0
                    clip: true
                    Behavior on height { enabled: !Theme.reduceMotion; NumberAnimation { duration: 260; easing.type: Easing.OutQuint } }
                    Column {
                        id: stats
                        width: parent.width
                        anchors.horizontalCenter: parent.horizontalCenter
                        anchors.bottom: parent.bottom
                        spacing: 4
                        opacity: parent.shown ? 1 : 0
                        Behavior on opacity { enabled: !Theme.reduceMotion; NumberAnimation { duration: 260 } }
                        StatLine {
                            width: parent.width
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            elide: Text.ElideNone
                            anchors.horizontalCenter: parent.horizontalCenter
                            text: Theme.tr("Загружено ", "Down ") + Format.bytes((statsBox.t.proxyDownTotal || 0) + (statsBox.t.directDownTotal || 0), Theme.ru)
                                  + Theme.tr(" · отдано ", " · up ") + Format.bytes((statsBox.t.proxyUpTotal || 0) + (statsBox.t.directUpTotal || 0), Theme.ru)
                        }
                        StatLine {
                            width: parent.width
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            elide: Text.ElideNone
                            anchors.horizontalCenter: parent.horizontalCenter
                            readonly property real app: statsBox.t.appMemory || 0
                            readonly property real core: statsBox.t.coreMemory || 0
                            text: Theme.tr("Память ", "Memory ") + Format.bytes(app + core, Theme.ru)
                                  + (core > 0 ? Theme.tr(" (приложение ", " (app ") + Format.bytes(app, Theme.ru) + Theme.tr(", ядро ", ", core ") + Format.bytes(core, Theme.ru) + ")" : "")
                        }
                        Row {
                            anchors.horizontalCenter: parent.horizontalCenter
                            spacing: 6
                            FlagBadge {
                                visible: (statsBox.ip.country || "").length > 0
                                anchors.verticalCenter: parent.verticalCenter
                                code: statsBox.ip.country || ""
                                size: 14
                            }
                            StatLine { text: "IP " + (statsBox.ip.ip || "…") }
                        }
                    }
                }
                // Errors, and the service TUN mode needs, as in Happ.
                Item {
                    width: parent.width
                    height: panel.error.length > 0 ? errorColumn.implicitHeight + 16 : 0
                    clip: true
                    Behavior on height { enabled: !Theme.reduceMotion; NumberAnimation { duration: 300; easing.type: Easing.OutQuint } }
                    Column {
                        id: errorColumn
                        y: 16
                        width: parent.width
                        spacing: 10
                        opacity: panel.error.length > 0 ? 1 : 0
                        Behavior on opacity { enabled: !Theme.reduceMotion; NumberAnimation { duration: 200 } }
                        LText {
                            width: Math.min(parent.width, 340)
                            anchors.horizontalCenter: parent.horizontalCenter
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            elide: Text.ElideNone
                            maximumLineCount: 5
                            color: panel.needsService ? Theme.inkMuted : Theme.error
                            text: panel.error === "service-outdated"
                                  ? Theme.tr("Службу LimCore нужно обновить до версии приложения. ", "The LimCore service needs updating to this app's version. ") + Theme.adminPrompt
                                  : panel.error === "needs-service"
                                    ? (App.gameMode
                                       ? Theme.tr("Для режима TUN нужна служба LimCore. Установите её один раз в режиме рабочего стола: в игровом режиме пароль не запросить.",
                                                  "TUN mode needs the LimCore service. Install it once in Desktop Mode: Game Mode can't ask for a password.")
                                       : Theme.tr("Для режима TUN нужна служба LimCore. Она устанавливается один раз. ", "TUN mode needs the LimCore service. It's installed once. ") + Theme.adminPrompt)
                                    : panel.error
                        }
                        SecondaryButton {
                            visible: panel.needsService
                            anchors.horizontalCenter: parent.horizontalCenter
                            icon: "Shield"
                            text: App.serviceBusy ? Theme.tr("Установка…", "Installing…")
                                : panel.error === "service-outdated" ? Theme.tr("Обновить службу", "Update the service")
                                : Theme.tr("Установить службу", "Install the service")
                            onClicked: if (!App.serviceBusy) {
                                panel.connection.clearError()
                                App.installService(true)
                            }
                        }
                    }
                }
            }
        }
    }

    // Happ: the selected server's flag and name above the ping button, on a tile.
    Rectangle {
        anchors.fill: selectedBox
        anchors.margins: panel.compact ? -8 : -16
        radius: Theme.tileRadius
        color: Theme.tile
    }
    Column {
        id: selectedBox
        objectName: "selectedCard"
        anchors.bottom: parent.bottom
        anchors.bottomMargin: panel.compact ? 18 : 28
        anchors.horizontalCenter: parent.horizontalCenter
        width: parent.width - (panel.compact ? 36 : 60)
        spacing: panel.compact ? 4 : 10
        readonly property string selected: App.selectedId
        readonly property var pingValue: (App.pingRevision, App.pingOf(selected))
        readonly property bool measured: pingValue !== undefined
        readonly property int ping: measured ? pingValue : -1

        FlagBadge {
            visible: parent.selected.length > 0 && !panel.compact
            anchors.horizontalCenter: parent.horizontalCenter
            code: App.selectedFlag
            size: 34
        }
        Row {
            visible: parent.selected.length > 0
            anchors.horizontalCenter: parent.horizontalCenter
            spacing: 8
            LText {
                anchors.verticalCenter: parent.verticalCenter
                width: Math.max(0, Math.min(implicitWidth, selectedBox.width - (pingSlot.visible ? pingSlot.width + 8 : 0)
                                            - (quickPing.visible ? quickPing.width + 8 : 0)))
                text: App.selectedName
                maximumLineCount: 2
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                font.pixelSize: 14
            }
            Item {
                id: pingSlot
                visible: selectedBox.measured
                anchors.verticalCenter: parent.verticalCenter
                width: selectedPing.asIcon ? 20 : Math.max(20, Theme.pingSlot)
                height: 20
                PingIcon {
                    anchors.centerIn: parent
                    width: 20; height: 20
                    dots: 60
                    dotScale: 2.4
                    active: selectedBox.ping === -2
                    color: Theme.ink
                }
                PingLabel {
                    id: selectedPing
                    profileId: selectedBox.selected
                    anchors.centerIn: parent
                    visible: selectedBox.ping !== -2
                    value: selectedBox.ping
                }
            }
            IconButton {
                id: quickPing
                objectName: "compactPing"
                visible: panel.compact
                enabled: selectedBox.ping !== -2
                anchors.verticalCenter: parent.verticalCenter
                icon: "Gauge"
                tooltip: Theme.tr("Проверить пинг", "Test latency")
                onClicked: App.pingProfiles([selectedBox.selected])
            }
        }
        Item { visible: !panel.compact; width: 1; height: 2 }
        PrimaryButton {
            visible: !panel.compact
            anchors.horizontalCenter: parent.horizontalCenter
            width: Math.min(200, parent.width)
            text: parent.ping === -2 ? Theme.tr("Проверка…", "Testing…") : Theme.tr("Тест пинга", "Ping test")
            enabled: parent.selected.length > 0 && parent.ping !== -2
            onClicked: App.pingProfiles([parent.selected])
        }
    }

    component StatLine: LText {
        font.pixelSize: 12
        font.family: Theme.mono
        color: Theme.inkMuted
    }

    component Speed: Row {
        property string icon
        property real value
        spacing: 4
        MorphIcon {
            anchors.verticalCenter: parent.verticalCenter
            width: 14; height: 14
            icon: parent.icon
            color: Theme.inkMuted
        }
        LText {
            text: Format.speed(parent.value, Theme.ru)
            font.family: Theme.mono
            color: Theme.inkMuted
        }
    }
}
