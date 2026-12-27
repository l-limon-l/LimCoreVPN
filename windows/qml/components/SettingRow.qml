import QtQuick
import LimCore

// A settings row: title and subtitle on the left, [controls] on the right; hover-tinted when clickable.
Rectangle {
    id: row
    property string title
    property string subtitle
    property string errorMessage
    property bool danger: false
    property bool enabled: true
    property bool clickable: false
    default property alias controls: controlsRow.data
    signal clicked()
    /** A locked control can explain why it is unavailable. */
    signal disabledClicked()

    width: parent ? parent.width : 0
    readonly property bool stacked: controlsRow.implicitWidth > 0 && width < controlsRow.implicitWidth + 220
    implicitHeight: Math.max(Theme.rowHeight, 16 + (stacked
        ? texts.implicitHeight + 8 + controlsRow.implicitHeight
        : Math.max(texts.implicitHeight, controlsRow.implicitHeight)))
    color: mouse.containsMouse && clickable && enabled ? Theme.tileHover : Theme.tile
    Behavior on color { ColorAnimation { duration: 160 } }

    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        enabled: row.clickable
        cursorShape: row.clickable && row.enabled ? Qt.PointingHandCursor : Qt.ArrowCursor
        onClicked: row.enabled ? row.clicked() : row.disabledClicked()
    }
    Column {
        id: texts
        objectName: "settingText"
        anchors.left: parent.left
        anchors.leftMargin: 16
        anchors.right: row.stacked ? parent.right : controlsRow.left
        anchors.rightMargin: row.stacked ? 16 : 12
        y: row.stacked ? 8 : Math.round((row.height - height) / 2)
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
            visible: text.length > 0
            text: row.errorMessage || row.subtitle
            font.pixelSize: 12
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: row.errorMessage ? Theme.error : Theme.inkMuted
        }
    }
    Row {
        id: controlsRow
        objectName: "settingControls"
        anchors.right: parent.right
        anchors.rightMargin: 16
        // The layout can switch while zooming. Keep one vertical constraint
        // so the previous center anchor can never override the stacked gap.
        y: row.stacked ? texts.y + texts.height + 8 : Math.round((row.height - height) / 2)
        spacing: 8
    }
}
