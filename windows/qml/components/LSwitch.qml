import QtQuick
import LimCore

// A Material switch whose thumb carries ✕ that flows into ✓ as it turns on (as on Android).
Item {
    id: sw
    property bool checked: false
    property bool enabled: true
    signal toggled(bool value)

    implicitWidth: 44
    implicitHeight: 24
    opacity: enabled ? 1 : 0.4

    Rectangle {
        id: track
        anchors.fill: parent
        radius: height / 2
        color: sw.checked ? Theme.primary : Theme.surfaceContainerHighest
        border.width: sw.checked ? 0 : 2
        border.color: Theme.outline
        Behavior on color { ColorAnimation { duration: 180 } }
    }
    Rectangle {
        id: thumb
        width: sw.checked || press.pressed ? 18 : 14
        height: width
        radius: width / 2
        anchors.verticalCenter: parent.verticalCenter
        x: sw.checked ? parent.width - width - 3 : 5
        color: sw.checked ? Theme.inkOnPrimary : Theme.outline
        Behavior on x { SpringAnimation { spring: 5; damping: 0.42; epsilon: 0.1 } }
        Behavior on width { NumberAnimation { duration: 140 } }
        Behavior on color { ColorAnimation { duration: 180 } }

        MorphIcon {
            anchors.centerIn: parent
            width: 12; height: 12
            icon: sw.checked ? "Check" : "X"
            lineWidth: 2.6
            color: sw.checked ? Theme.primary : Theme.surfaceContainerHighest
        }
    }
    MouseArea {
        id: press
        anchors.fill: parent
        enabled: sw.enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: sw.toggled(!sw.checked)
    }
}
