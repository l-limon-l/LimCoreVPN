import QtQuick
import LimCore
import "../Format.js" as Format

// The connection panel: the transport picker, the power button with the state and speeds under
// it, and the selected server above the ping button, as in Happ.
Rectangle {
    id: panel
    readonly property var connection: App.connection
    readonly property int state_: connection.state
    readonly property bool connected: state_ === 2
    readonly property string error: connection.error
    readonly property bool needsService: error === "needs-service" || error === "service-outdated"

    radius: Theme.panelRadius
    color: Theme.panelOnWindow

    TransportDropdown {
        anchors.top: parent.top
        anchors.topMargin: 22
        anchors.right: parent.right
        anchors.rightMargin: 24
        width: Math.min(260, parent.width - 48)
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

    Column {
        anchors.centerIn: parent
        anchors.verticalCenterOffset: -45
        width: parent.width - 48
        spacing: 0

        PowerButton {
            anchors.horizontalCenter: parent.horizontalCenter
            state_: panel.state_
            onClicked: panel.connection.toggle()
        }
        Item { width: 1; height: 20 }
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
            Behavior on height { NumberAnimation { duration: 260; easing.type: Easing.OutQuint } }
            Row {
                anchors.horizontalCenter: parent.horizontalCenter
                anchors.bottom: parent.bottom
                spacing: 20
                opacity: panel.connected ? 1 : 0
                Behavior on opacity { NumberAnimation { duration: 260 } }
                Speed { icon: "ArrowDown"; value: (panel.connection.traffic.proxyDown || 0) + (panel.connection.traffic.directDown || 0) }
                Speed { icon: "ArrowUp"; value: (panel.connection.traffic.proxyUp || 0) + (panel.connection.traffic.directUp || 0) }
            }
        }
        // A DPI bypass (zapret) running while connected breaks the VPN: stop it from here, as in Happ.
        Item {
            width: parent.width
            height: App.interceptor.length > 0 ? interceptorColumn.implicitHeight + 16 : 0
            clip: true
            Behavior on height { NumberAnimation { duration: 300; easing.type: Easing.OutQuint } }
            Column {
                id: interceptorColumn
                y: 16
                width: parent.width
                spacing: 10
                opacity: App.interceptor.length > 0 ? 1 : 0
                Behavior on opacity { NumberAnimation { duration: 200 } }
                LText {
                    width: Math.min(parent.width, 340)
                    anchors.horizontalCenter: parent.horizontalCenter
                    horizontalAlignment: Text.AlignHCenter
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    maximumLineCount: 5
                    color: Theme.error
                    text: Theme.tr("Работает " + App.interceptor + ": он перехватывает трафик и мешает VPN, соединение может пропадать.",
                                   App.interceptor + " is running: it intercepts traffic and interferes with the VPN, the connection may drop.")
                }
                SecondaryButton {
                    anchors.horizontalCenter: parent.horizontalCenter
                    icon: "X"
                    text: Theme.tr("Завершить " + App.interceptor, "Stop " + App.interceptor)
                    onClicked: App.stopInterceptors()
                }
            }
        }
        // Errors, and the service TUN mode needs, as in Happ.
        Item {
            width: parent.width
            height: panel.error.length > 0 ? errorColumn.implicitHeight + 16 : 0
            clip: true
            Behavior on height { NumberAnimation { duration: 300; easing.type: Easing.OutQuint } }
            Column {
                id: errorColumn
                y: 16
                width: parent.width
                spacing: 10
                opacity: panel.error.length > 0 ? 1 : 0
                Behavior on opacity { NumberAnimation { duration: 200 } }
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

    // Happ: the selected server's flag and name above the ping button, on a tile.
    Rectangle {
        anchors.fill: selectedBox
        anchors.margins: -16
        radius: Theme.tileRadius
        color: Theme.tile
    }
    Column {
        id: selectedBox
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 28
        anchors.horizontalCenter: parent.horizontalCenter
        width: parent.width - 60
        spacing: 10
        readonly property string selected: App.selectedId
        readonly property var pingValue: (App.pingRevision, App.pingOf(selected))
        readonly property bool measured: pingValue !== undefined
        readonly property int ping: measured ? pingValue : -1

        FlagBadge {
            visible: parent.selected.length > 0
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
                width: Math.min(implicitWidth, panel.width - 140)
                text: App.selectedName
                font.pixelSize: 14
            }
            Item {
                visible: selectedBox.measured
                anchors.verticalCenter: parent.verticalCenter
                width: Math.max(20, selectedPing.width)
                height: 20
                MorphIcon {
                    anchors.centerIn: parent
                    width: 20; height: 20
                    dots: 60
                    dotScale: 2.4
                    active: selectedBox.ping === -2
                    color: Theme.ink
                }
                PingLabel {
                    id: selectedPing
                    anchors.centerIn: parent
                    visible: selectedBox.ping !== -2
                    value: selectedBox.ping
                }
            }
        }
        Item { width: 1; height: 2 }
        PrimaryButton {
            anchors.horizontalCenter: parent.horizontalCenter
            width: 200
            text: Theme.tr("Тест пинга", "Ping test")
            enabled: parent.selected.length > 0
            onClicked: App.pingProfiles([parent.selected])
        }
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
