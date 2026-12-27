import QtQuick
import LimCore

// The same activation path for a mouse, a keyboard and assistive technology.
// Do not repeat commands such as import or delete when a key is held down.
Rectangle {
    id: control
    signal clicked()
    property string accessibleLabel
    function activate(event) {
        if (enabled && (!event || !event.isAutoRepeat)) clicked()
    }
    activeFocusOnTab: enabled
    Accessible.role: Accessible.Button
    Accessible.name: accessibleLabel
    Accessible.onPressAction: activate(null)
    Keys.onSpacePressed: (event) => activate(event)
    Keys.onReturnPressed: (event) => activate(event)
    Keys.onEnterPressed: (event) => activate(event)
    color: "transparent"

    Rectangle {
        anchors.fill: parent
        anchors.margins: 1
        radius: control.radius
        z: 100
        visible: control.activeFocus
        color: "transparent"
        border.width: 2
        border.color: Theme.primary
    }
}
