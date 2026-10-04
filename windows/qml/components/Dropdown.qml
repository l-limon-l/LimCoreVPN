import QtQuick
import LimCore

// A value picked from a menu, shown in a box (Happ's combo box). options are values,
// labelOf turns one into its text.
Rectangle {
    id: box
    property var options: []
    property var current
    property var labelOf: function(v) { return String(v) }
    property bool enabled: true
    property bool menuOpen: menu.opened
    signal picked(var value)

    implicitWidth: 210
    implicitHeight: Theme.controlHeight
    radius: Theme.controlRadius
    color: Theme.alpha(Theme.surfaceContainerHighest, enabled ? 1 : 0.5)

    LText {
        anchors.left: parent.left
        anchors.leftMargin: 12
        anchors.right: chevron.left
        anchors.rightMargin: 8
        anchors.verticalCenter: parent.verticalCenter
        text: String(box.labelOf(box.current) ?? "")
        color: box.enabled ? Theme.ink : Theme.inkMuted
    }
    MorphIcon {
        id: chevron
        anchors.right: parent.right
        anchors.rightMargin: 10
        anchors.verticalCenter: parent.verticalCenter
        width: 14; height: 14
        icon: menu.opened ? "ChevronUp" : "ChevronDown"
        color: Theme.inkMuted
    }
    MouseArea {
        anchors.fill: parent
        enabled: box.enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: menu.toggle()
    }
    AppMenu {
        id: menu
        minWidth: Math.max(160, box.width)
        Repeater {
            model: box.options
            MenuEntry {
                required property var modelData
                text: String(box.labelOf(modelData) ?? "")
                selected: modelData === box.current
                onTriggered: {
                    menu.close()
                    box.picked(modelData)
                }
            }
        }
    }
}
