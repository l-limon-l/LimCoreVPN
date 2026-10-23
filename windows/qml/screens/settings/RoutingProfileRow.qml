import QtQuick
import LimCore

// One routing profile in a list: (on a subscription's page) the radio that selects it, its name,
// a spinner while its geo files download, a red mark when they failed, and a chevron. A click
// opens its editor; a right click offers «Удалить».
Rectangle {
    id: row
    property string title
    property bool radio: false
    property bool selected: false
    /** The radio works (its geo files are in, not a JSON subscription). */
    property bool selectable: true
    property bool downloading: false
    property bool failed: false
    /** Right click offers deleting it (not for JSON subscriptions, not while downloading). */
    property bool deletable: true
    signal openRequested()
    signal selectRequested()
    signal deleteRequested()

    width: parent ? parent.width : 0
    implicitHeight: Theme.rowHeight
    color: mouse.containsMouse ? Theme.tileHover : Theme.tile
    Behavior on color { ColorAnimation { duration: 160 } }

    MouseArea {
        id: mouse
        objectName: "profileRowArea"
        anchors.fill: parent
        hoverEnabled: true
        acceptedButtons: Qt.LeftButton | Qt.RightButton
        cursorShape: Qt.PointingHandCursor
        onClicked: (event) => {
            if (event.button === Qt.RightButton) {
                if (!row.deletable) return
                menu.x = event.x
                menu.y = event.y
                menu.open()
                return
            }
            row.openRequested()
        }
    }
    // The radio selects; the rest of the row opens the editor.
    Item {
        id: radioArea
        objectName: "profileRadio"
        visible: row.radio
        width: row.radio ? 46 : 0
        height: parent.height
        opacity: row.selectable ? 1 : 0.5
        Rectangle {
            x: 16
            anchors.verticalCenter: parent.verticalCenter
            width: 18; height: 18; radius: 9
            color: "transparent"
            border.width: 1.5
            border.color: row.selected ? Theme.primary : Theme.outline
            Rectangle {
                anchors.centerIn: parent
                anchors.alignWhenCentered: false
                width: row.selected ? 9 : 0
                height: width
                radius: width / 2
                color: Theme.primary
                Behavior on width { SpringAnimation { spring: 6; damping: 0.35; epsilon: 0.05 } }
            }
        }
        MouseArea {
            anchors.fill: parent
            enabled: row.selectable
            cursorShape: Qt.PointingHandCursor
            onClicked: row.selectRequested()
        }
    }
    LText {
        anchors.left: radioArea.right
        anchors.leftMargin: row.radio ? 0 : 16
        anchors.right: icons.left
        anchors.rightMargin: 8
        anchors.verticalCenter: parent.verticalCenter
        text: row.title
        font.pixelSize: 14
        opacity: !row.radio || row.selectable ? 1 : 0.5
    }
    Row {
        id: icons
        anchors.right: parent.right
        anchors.rightMargin: 16
        anchors.verticalCenter: parent.verticalCenter
        spacing: 8
        MorphIcon {
            visible: row.downloading
            width: 16; height: 16
            anchors.verticalCenter: parent.verticalCenter
            icon: "LoaderCircle"
            color: Theme.inkMuted
            RotationAnimation on rotation { running: row.downloading; loops: Animation.Infinite; from: 0; to: 360; duration: 900 }
        }
        MorphIcon {
            visible: row.failed && !row.downloading
            width: 16; height: 16
            anchors.verticalCenter: parent.verticalCenter
            icon: "Info"
            color: Theme.error
        }
        MorphIcon {
            width: 16; height: 16
            anchors.verticalCenter: parent.verticalCenter
            icon: "ChevronRight"
            color: Theme.inkMuted
        }
    }
    AppMenu {
        id: menu
        MenuEntry {
            text: Theme.tr("Удалить", "Delete")
            icon: "Trash"
            danger: true
            onTriggered: { menu.close(); row.deleteRequested() }
        }
    }
}
