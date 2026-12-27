import QtQuick
import LimCore

// One menu row: an icon, or for choices an accent bar on the current one.
ActionControl {
    id: entry
    accessibleLabel: text
    Accessible.role: Accessible.MenuItem
    Accessible.selected: selected === true
    onClicked: triggered()
    property string text
    property string icon
    property bool danger: false
    // For choices: undefined = a plain item, true/false = the current one or not.
    property var selected: undefined
    signal triggered()

    width: parent ? parent.width : 180
    implicitWidth: label.implicitWidth + 52
    height: 32
    radius: Theme.controlRadius
    color: (mouse.containsMouse || activeFocus) && enabled ? Theme.alpha(Theme.ink, 0.08) : "transparent"
    Behavior on color { ColorAnimation { duration: 100 } }
    readonly property color content: !enabled ? Theme.alpha(Theme.ink, 0.38) : danger ? Theme.error : Theme.ink

    Rectangle {
        visible: entry.selected !== undefined
        x: 10
        anchors.verticalCenter: parent.verticalCenter
        width: 3; height: 14; radius: 2
        color: entry.selected === true ? Theme.primary : "transparent"
    }
    MorphIcon {
        visible: entry.selected === undefined && entry.icon.length > 0
        x: 10
        anchors.verticalCenter: parent.verticalCenter
        width: 16; height: 16
        icon: entry.icon
        color: entry.danger || !entry.enabled ? entry.content : Theme.inkMuted
    }
    LText {
        id: label
        x: entry.selected !== undefined || entry.icon.length > 0 ? 36 : 10
        anchors.verticalCenter: parent.verticalCenter
        width: parent.width - x - 10
        text: entry.text
        color: entry.content
    }
    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        enabled: entry.enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: entry.triggered()
    }
}
