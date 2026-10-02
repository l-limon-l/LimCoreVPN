import QtQuick
import QtQuick.Controls.Basic
import LimCore

// The square, hover-tinted frame every icon-only button uses; [icon] draws a morphing icon,
// or put any content inside.
Item {
    id: button
    property string icon
    property string tooltip
    property bool enabled: true
    property color iconColor: Theme.inkMuted
    property int iconSize: Theme.iconSize
    property alias hovered: mouse.containsMouse
    default property alias content: holder.data
    signal clicked()

    implicitWidth: Theme.iconButton
    implicitHeight: Theme.iconButton

    Rectangle {
        anchors.fill: parent
        radius: Theme.controlRadius
        color: mouse.containsMouse && button.enabled ? Theme.alpha(Theme.ink, 0.08) : "transparent"
        Behavior on color { ColorAnimation { duration: 120 } }
    }
    MorphIcon {
        visible: button.icon.length > 0
        anchors.centerIn: parent
        width: button.iconSize; height: button.iconSize
        icon: button.icon
        color: button.enabled ? button.iconColor : Theme.alpha(button.iconColor, 0.4)
    }
    Item {
        id: holder
        anchors.fill: parent
    }
    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        enabled: button.enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: button.clicked()
    }
    ToolTip.visible: tooltip.length > 0 && mouse.containsMouse
    ToolTip.text: tooltip
    ToolTip.delay: 600
}
