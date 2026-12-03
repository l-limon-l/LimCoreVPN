import QtQuick
import LimCore

// Changes that wait for the next connection (routing profiles) made while connected: says so and
// offers to reconnect now (happ-desktop.md C3). Settings that go into the running config
// reconnect by themselves and never show it.
Rectangle {
    id: hint
    readonly property bool shown: App.pendingReconnect && App.connection.state === 2
    visible: shown
    width: parent ? parent.width : 300
    implicitHeight: shown ? content.implicitHeight + 20 : 0
    radius: Theme.tileRadius
    color: Theme.tile

    Column {
        id: content
        x: 12
        y: 10
        width: parent.width - 24
        spacing: 8
        LText {
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: Theme.inkMuted
            text: Theme.tr("Изменения вступят в силу при следующем подключении.", "Changes apply on the next connection.")
        }
        SecondaryButton {
            icon: "Refresh"
            text: Theme.tr("Переподключиться сейчас", "Reconnect now")
            onClicked: App.reconnectNow()
        }
    }
}
