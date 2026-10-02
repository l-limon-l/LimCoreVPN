import QtQuick
import QtQuick.Layouts
import LimCore

// A settings row: title and subtitle on the left, [controls] on the right; hover-tinted when clickable.
Rectangle {
    id: row
    property string title
    property string subtitle
    property bool danger: false
    property bool enabled: true
    property bool clickable: false
    default property alias controls: controlsRow.data
    signal clicked()

    width: parent ? parent.width : 0
    implicitHeight: Math.max(Theme.rowHeight, texts.implicitHeight + 12)
    color: mouse.containsMouse && clickable && enabled ? Theme.surfaceContainerHigh : Theme.surfaceContainer
    Behavior on color { ColorAnimation { duration: 160 } }

    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        enabled: row.clickable && row.enabled
        cursorShape: row.clickable && row.enabled ? Qt.PointingHandCursor : Qt.ArrowCursor
        onClicked: row.clicked()
    }
    Column {
        id: texts
        anchors.left: parent.left
        anchors.leftMargin: 16
        anchors.right: controlsRow.left
        anchors.rightMargin: 12
        anchors.verticalCenter: parent.verticalCenter
        spacing: 2
        LText {
            width: parent.width
            text: row.title
            font.pixelSize: 14
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: row.danger ? Theme.error : row.enabled ? Theme.ink : Theme.alpha(Theme.ink, 0.45)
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
        id: controlsRow
        anchors.right: parent.right
        anchors.rightMargin: 16
        anchors.verticalCenter: parent.verticalCenter
        spacing: 8
    }
}
