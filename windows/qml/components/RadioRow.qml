import QtQuick
import LimCore

// One choice of a radio list: a ring that fills from the middle when chosen.
Rectangle {
    id: row
    property string title
    property string subtitle
    property bool selected: false
    activeFocusOnTab: true
    Accessible.role: Accessible.RadioButton
    Accessible.name: title
    Accessible.checkable: true
    Accessible.checked: selected
    Accessible.onPressAction: { if (row.enabled) row.clicked() }
    Keys.onSpacePressed: { if (row.enabled) row.clicked() }
    default property alias trailing: trailingRow.data
    signal clicked()

    width: parent ? parent.width : 0
    implicitHeight: Math.max(Theme.rowHeight, texts.implicitHeight + 12)
    color: mouse.containsMouse && enabled ? Theme.tileHover : Theme.tile
    Behavior on color { ColorAnimation { duration: 160 } }

    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        enabled: row.enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: row.clicked()
    }
    Rectangle {
        id: ring
        objectName: "radioRing"
        x: 16
        anchors.verticalCenter: parent.verticalCenter
        width: 18; height: 18; radius: 9
        color: "transparent"
        border.width: 1.5
        border.color: row.selected ? Theme.primary : Theme.alpha(Theme.outline, row.enabled ? 1 : 0.4)
        Rectangle {
            objectName: "radioDot"
            anchors.centerIn: parent
            anchors.alignWhenCentered: false
            width: row.selected ? 9 : 0
            height: width
            radius: width / 2
            color: Theme.primary
            Behavior on width { SpringAnimation { spring: 6; damping: 0.35; epsilon: 0.05 } }
        }
    }
    Column {
        id: texts
        anchors.left: ring.right
        anchors.leftMargin: 12
        anchors.right: trailingRow.left
        anchors.rightMargin: 8
        anchors.verticalCenter: parent.verticalCenter
        LText {
            width: parent.width
            text: row.title
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            font.pixelSize: 14
            color: row.enabled ? Theme.ink : Theme.inkMuted
        }
        LText {
            width: parent.width
            visible: row.subtitle.length > 0
            text: row.subtitle
            font.pixelSize: 12
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: Theme.inkMuted
        }
    }
    Row {
        id: trailingRow
        anchors.right: parent.right
        anchors.rightMargin: 8
        anchors.verticalCenter: parent.verticalCenter
    }
}
