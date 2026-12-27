import QtQuick
import LimCore

// A quiet text button (dialogs: Cancel, Reset).
ActionControl {
    id: action
    accessibleLabel: text
    property string text
    implicitWidth: label.implicitWidth + 24
    implicitHeight: 34
    radius: height / 2
    color: mouse.containsMouse ? Theme.alpha(Theme.ink, 0.06) : "transparent"
    LText {
        id: label
        anchors.centerIn: parent
        text: action.text
        color: Theme.inkMuted
    }
    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onClicked: action.clicked()
    }
}
