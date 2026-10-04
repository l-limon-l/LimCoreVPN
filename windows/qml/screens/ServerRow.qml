import QtQuick
import LimCore

// One server in a subscription card: its flag, name and protocol, the delay and the arrow that
// opens its config. Click selects it; right click opens its menu where the pointer is.
Item {
    id: row
    required property var entry
    readonly property string profileId: entry.profileId
    readonly property bool selected: App.selectedId === profileId
    readonly property var pingValue: (App.pingRevision, App.pingOf(profileId))
    readonly property bool measured: pingValue !== undefined
    readonly property int ping: measured ? pingValue : -1

    width: parent ? parent.width : 0
    // Opening and closing the subscription: the rows unfold from and fold into its header.
    // Folded, the last row keeps the gap after the card (the header has it once the rows leave).
    height: entry.folded ? (entry.last ? 15 : 0) : 54 + (entry.last ? 16 : 1)
    // Closing waits for the chosen server's highlight to fade first.
    Behavior on height {
        SequentialAnimation {
            id: fold
            PauseAnimation { duration: row.entry.folded ? 160 : 0 }
            NumberAnimation { target: row; property: "height"; duration: 300; easing.type: Easing.InOutCubic }
            onRunningChanged: if (!running && row.entry.folded) Qt.callLater(App.servers.foldFinished, row.entry.groupId)
        }
    }
    // Unfolded and done moving: only then the row shows its own tile and highlight.
    readonly property bool settled: !entry.folded && !fold.running
    opacity: entry.folded ? 0 : 1
    // Opening, the content shows as the card stretches; closing, it stays while the chosen
    // server's highlight fades and goes with the shrinking card.
    Behavior on opacity {
        SequentialAnimation {
            PauseAnimation { duration: row.entry.folded ? 160 : 150 }
            NumberAnimation { target: row; property: "opacity"; duration: row.entry.folded ? 300 : 180; easing.type: Easing.InOutQuad }
        }
    }
    clip: true

    // A row of the subscription's card under its header: the last one rounds it off, a line between rows.
    Rectangle {
        id: body
        width: parent.width
        height: 54
        color: !row.settled ? Theme.alpha(Theme.tile, 0) : row.selected ? Theme.tileSelected : mouse.containsMouse ? Theme.tileHover : Theme.tile
        bottomLeftRadius: row.entry.last ? Theme.cardRadius : 0
        bottomRightRadius: bottomLeftRadius
        Behavior on color { ColorAnimation { duration: row.settled && row.selected ? 260 : 160 } }

        MouseArea {
            id: mouse
            anchors.fill: parent
            hoverEnabled: true
            acceptedButtons: Qt.LeftButton | Qt.RightButton
            cursorShape: Qt.PointingHandCursor
            onClicked: (event) => {
                if (event.button === Qt.RightButton) {
                    menu.x = event.x
                    menu.y = event.y
                    menu.open()
                } else {
                    App.select(row.profileId)
                }
            }
        }
        FlagBadge {
            id: flag
            x: 16
            anchors.verticalCenter: parent.verticalCenter
            code: row.entry.flag
            size: 22
        }
        Column {
            anchors.left: flag.right
            anchors.leftMargin: 12
            anchors.right: pingBox.left
            anchors.rightMargin: 8
            anchors.verticalCenter: parent.verticalCenter
            LText {
                width: parent.width
                text: row.entry.name
                font.pixelSize: 13
            }
            LText {
                width: parent.width
                visible: text.length > 0
                text: row.entry.summary
                font.pixelSize: 10
                color: Theme.inkMuted
            }
        }
        // The orb grows from a point while measuring, shrinks back, then the result pops in.
        Item {
            id: pingBox
            // Without the arrow (hidden server settings) the delay moves to the edge.
            anchors.right: edit.visible ? edit.left : parent.right
            anchors.rightMargin: edit.visible ? 4 : 14
            anchors.verticalCenter: parent.verticalCenter
            width: Math.max(28, label.width)
            height: 24
            MorphIcon {
                anchors.centerIn: parent
                width: 22; height: 22
                dots: 60
                dotScale: 2.4
                active: row.measured && row.ping === -2
                color: Theme.ink
            }
            PingLabel {
                id: label
                anchors.centerIn: parent
                value: row.ping
                readonly property bool shown: row.measured && row.ping !== -2
                opacity: shown ? 1 : 0
                scale: shown ? 1 : 0.7
                Behavior on opacity { SequentialAnimation { PauseAnimation { duration: label.shown ? 380 : 0 } NumberAnimation { duration: label.shown ? 220 : 120 } } }
                Behavior on scale { SequentialAnimation { PauseAnimation { duration: label.shown ? 380 : 0 } NumberAnimation { duration: 260; easing.type: Easing.OutBack } } }
            }
        }
        // Happ's arrow opens the server's config for editing.
        IconButton {
            id: edit
            anchors.right: parent.right
            anchors.rightMargin: 8
            anchors.verticalCenter: parent.verticalCenter
            iconSize: 16
            icon: "ChevronRight"
            visible: row.entry.editable
            tooltip: Theme.tr("Редактировать", "Edit")
            onClicked: App.editProfile(row.profileId)
        }

        AppMenu {
            id: menu
            minWidth: 220
            // The server itself on top: picking it connects.
            Rectangle {
                width: parent.width
                height: 40
                color: "transparent"
                Rectangle {
                    anchors.fill: parent
                    anchors.bottomMargin: 4
                    radius: Theme.controlRadius
                    color: top.containsMouse ? Theme.alpha(Theme.ink, 0.06) : "transparent"
                    border.color: Theme.outlineVariant
                    Row {
                        anchors.verticalCenter: parent.verticalCenter
                        x: 10
                        spacing: 10
                        FlagBadge { code: row.entry.flag; size: 18; anchors.verticalCenter: parent.verticalCenter }
                        LText { text: row.entry.name; width: menu.width - 60; anchors.verticalCenter: parent.verticalCenter }
                    }
                    MouseArea {
                        id: top
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        onClicked: { menu.close(); App.connectTo(row.profileId) }
                    }
                }
            }
            MenuEntry {
                text: Theme.tr("Тест пинга", "Ping test")
                icon: "Gauge"
                onTriggered: { menu.close(); App.pingProfiles([row.profileId]) }
            }
            MenuEntry {
                visible: row.entry.editable
                text: Theme.tr("Копировать", "Copy")
                icon: "Link"
                onTriggered: { menu.close(); App.copyText(App.shareText(row.profileId)) }
            }
            MenuEntry {
                visible: row.entry.editable
                text: Theme.tr("Редактировать", "Edit")
                icon: "Sliders"
                onTriggered: { menu.close(); App.editProfile(row.profileId) }
            }
            MenuDivider {}
            MenuEntry {
                text: Theme.tr("Удалить", "Delete")
                icon: "Trash"
                danger: true
                onTriggered: { menu.close(); App.deleteProfile(row.profileId) }
            }
        }
    }
    RowDivider {
        visible: !row.entry.last
        anchors.top: body.bottom
    }
}
