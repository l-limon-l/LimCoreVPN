import QtQuick
import LimCore

// A compact switch: a small thumb when off, a larger one when on.
Item {
    id: sw
    property bool checked: false
    property real progress: checked ? 1 : 0
    Behavior on progress { NumberAnimation { duration: 180; easing.type: Easing.InOutCubic } }
    signal toggled(bool value)

    implicitWidth: 32
    implicitHeight: 18
    opacity: enabled ? 1 : 0.4
    activeFocusOnTab: true
    Accessible.role: Accessible.CheckBox
    Accessible.checkable: true
    Accessible.checked: checked
    Accessible.onPressAction: { if (sw.enabled) sw.toggled(!sw.checked) }
    Keys.onSpacePressed: { if (sw.enabled) sw.toggled(!sw.checked) }

    Rectangle {
        anchors.fill: parent
        radius: height / 2
        color: sw.checked ? Theme.primary : Theme.outline
        Behavior on color { ColorAnimation { duration: 180 } }
    }
    Rectangle {
        id: thumb
        objectName: "switchThumb"
        width: 10 + 4 * sw.progress
        height: width
        radius: width / 2
        anchors.verticalCenter: parent.verticalCenter
        anchors.alignWhenCentered: false
        x: sw.height / 2 + (sw.width - sw.height) * sw.progress - width / 2
        color: Theme.surfaceContainerLow
    }
    Rectangle {
        anchors.fill: parent
        anchors.margins: -3
        radius: height / 2
        color: "transparent"
        border.width: sw.activeFocus ? 1 : 0
        border.color: Theme.primary
    }
    MouseArea {
        anchors.fill: parent
        enabled: sw.enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: sw.toggled(!sw.checked)
    }
}
