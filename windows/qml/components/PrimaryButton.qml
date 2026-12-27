import QtQuick
import LimCore

// The design's main button (neutral: near-white on dark, near-black on light).
ActionControl {
    id: button
    accessibleLabel: text
    border.width: activeFocus ? 3 : 0
    border.color: Theme.inkOnPrimary
    property string text
    property string icon

    implicitWidth: Math.max(120, label.implicitWidth + (icon.length ? 24 : 0) + 44)
    implicitHeight: Theme.buttonHeight
    radius: height / 2
    color: !enabled ? Theme.alpha(Theme.ink, 0.12) : mouse.pressed ? Qt.darker(Theme.primary, 1.15) : mouse.containsMouse ? Qt.darker(Theme.primary, 1.07) : Theme.primary
    Behavior on color { ColorAnimation { duration: 120 } }
    scale: mouse.pressed ? 0.97 : 1
    Behavior on scale { NumberAnimation { duration: 120 } }

    Row {
        width: Math.min(implicitWidth, Math.max(0, button.width - 32))
        anchors.centerIn: parent
        spacing: 8
        MorphIcon {
            visible: button.icon.length > 0
            width: 16; height: 16
            anchors.verticalCenter: parent.verticalCenter
            icon: button.icon
            color: label.color
        }
        LText {
            id: label
            width: Math.max(0, Math.min(implicitWidth, button.width - 32 - (button.icon.length ? 24 : 0)))
            text: button.text
            font.pixelSize: 14
            font.weight: Font.Medium
            color: button.enabled ? Theme.inkOnPrimary : Theme.alpha(Theme.ink, 0.38)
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
