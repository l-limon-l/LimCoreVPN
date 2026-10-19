import QtQuick
import LimCore

Rectangle {
    id: button
    property string text
    property string icon
    property bool enabled: true
    signal clicked()

    implicitWidth: label.implicitWidth + (icon.length ? 26 : 0) + 36
    implicitHeight: Theme.buttonHeight
    radius: height / 2
    color: mouse.containsMouse ? Theme.tileHover : Theme.tile
    border.color: Theme.outlineVariant
    border.width: 1
    opacity: enabled ? 1 : 0.5
    Behavior on color { ColorAnimation { duration: 120 } }

    Row {
        width: Math.min(implicitWidth, Math.max(0, button.width - 32))
        anchors.centerIn: parent
        spacing: 10
        MorphIcon {
            visible: button.icon.length > 0
            width: 16; height: 16
            anchors.verticalCenter: parent.verticalCenter
            icon: button.icon
            color: Theme.inkMuted
        }
        LText {
            id: label
            width: Math.max(0, Math.min(implicitWidth, button.width - 32 - (button.icon.length ? 26 : 0)))
            text: button.text
            font.pixelSize: 14
        }
    }
    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        enabled: button.enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: button.clicked()
    }
}
