import QtQuick
import LimCore

// A program in the per-app lists: its own icon, name and path; [glyph] draws an app icon
// instead (the "Add…" row).
Rectangle {
    id: row
    property string name
    property string path
    property string subtitle: path
    property string glyph
    property bool muted: false
    signal clicked(real x)

    width: parent ? parent.width : 0
    implicitHeight: 52
    color: mouse.containsMouse ? Theme.surfaceContainerHigh : Theme.surfaceContainer
    Behavior on color { ColorAnimation { duration: 160 } }

    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onClicked: (event) => row.clicked(event.x)
    }
    Image {
        id: icon
        visible: row.glyph.length === 0
        x: 16
        anchors.verticalCenter: parent.verticalCenter
        width: 24; height: 24
        sourceSize: Qt.size(32, 32)
        asynchronous: true
        smooth: true
        source: visible ? "image://appicon/" + encodeURIComponent(row.path) : ""
    }
    MorphIcon {
        visible: row.glyph.length > 0
        x: 16
        anchors.verticalCenter: parent.verticalCenter
        width: 22; height: 22
        icon: row.glyph
        color: Theme.ink
    }
    Column {
        anchors.left: parent.left
        anchors.leftMargin: 52
        anchors.right: parent.right
        anchors.rightMargin: 16
        anchors.verticalCenter: parent.verticalCenter
        spacing: 2
        LText {
            width: parent.width
            text: row.name
            font.pixelSize: 14
            color: row.muted ? Theme.inkMuted : Theme.ink
        }
        LText {
            width: parent.width
            visible: row.subtitle.length > 0
            text: row.subtitle
            font.pixelSize: 11
            elide: Text.ElideMiddle
            color: Theme.inkMuted
        }
    }
}
