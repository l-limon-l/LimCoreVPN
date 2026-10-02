import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Happ's side panel: icons only, or icons with labels once the arrow at the top unfolds it
// (the arrow then turns to point back). One highlight glides between the items; its edge bar
// stretches toward where it's going and pulls its tail after it.
Rectangle {
    id: rail
    property string current
    readonly property bool expanded: App.settings.desktop_rail_expanded
    readonly property int itemHeight: 46
    signal selected(string section)
    signal addClicked()

    width: expanded ? 190 : 64
    color: Theme.surfaceContainerLow
    Behavior on width { SpringAnimation { spring: 4; damping: 0.5; epsilon: 0.3 } }

    // Where each section's item sits inside the rail.
    function itemTop(section) {
        const item = { servers: serversItem, settings: settingsItem, statistics: statisticsItem, logs: logsItem, about: aboutItem }[section]
        return item ? item.mapToItem(rail, 0, 0).y : -100
    }
    property real targetTop: itemTop(current)
    onCurrentChanged: targetTop = itemTop(current)
    onHeightChanged: targetTop = itemTop(current)
    Component.onCompleted: {
        targetTop = itemTop(current)
        tile.y = targetTop + 3
        barTop.value = targetTop + itemHeight / 2 - 9
        barBottom.value = targetTop + itemHeight / 2 + 9
    }

    // The selection: a dark tile gliding to the chosen item on a spring.
    Rectangle {
        id: tile
        x: 8
        width: rail.width - 16
        height: rail.itemHeight - 6
        radius: 8
        color: Theme.surfaceContainerLowest
        y: rail.targetTop + 3
        Behavior on y { SpringAnimation { spring: 4.2; damping: 0.42; epsilon: 0.2 } }
    }
    // The accent bar: its leading end runs ahead and its trailing end catches up.
    QtObject {
        id: barTop
        property real value: 0
        property real target: rail.targetTop + rail.itemHeight / 2 - 9
        readonly property bool down: target > value
        Behavior on value { SpringAnimation { spring: barTop.down ? 2.4 : 7; damping: barTop.down ? 0.55 : 0.4; epsilon: 0.2 } }
        onTargetChanged: value = target
    }
    QtObject {
        id: barBottom
        property real value: 0
        property real target: rail.targetTop + rail.itemHeight / 2 + 9
        readonly property bool down: target > value
        Behavior on value { SpringAnimation { spring: barBottom.down ? 7 : 2.4; damping: barBottom.down ? 0.4 : 0.55; epsilon: 0.2 } }
        onTargetChanged: value = target
    }
    Rectangle {
        x: 8
        y: barTop.value
        width: 3
        height: Math.max(0, barBottom.value - barTop.value)
        radius: 2
        color: Theme.primary
    }

    Column {
        anchors.fill: parent
        anchors.topMargin: 12
        anchors.bottomMargin: 12
        anchors.leftMargin: 8
        anchors.rightMargin: 8

        RailItem {
            icon: "ArrowRight"
            label: rail.expanded ? Theme.tr("Свернуть панель", "Collapse") : Theme.tr("Развернуть панель", "Expand")
            showLabel: false
            iconRotation: rail.expanded ? 180 : 0
            onClicked: App.settings.desktop_rail_expanded = !rail.expanded
        }
        Item { width: 1; height: 6 }
        // The plus opens the add window over the current page, as in Happ.
        RailItem { icon: "SquarePlus"; label: Theme.tr("Добавить", "Add"); onClicked: rail.addClicked() }
        RailItem { id: serversItem; icon: "Globe"; label: Theme.tr("Серверы", "Servers"); active: rail.current === "servers"; onClicked: rail.selected("servers") }
        RailItem { id: settingsItem; icon: "Settings"; label: Theme.tr("Настройки", "Settings"); active: rail.current === "settings"; onClicked: rail.selected("settings") }
        RailItem { id: statisticsItem; icon: "Activity"; label: Theme.tr("Статистика", "Statistics"); active: rail.current === "statistics"; onClicked: rail.selected("statistics") }
        RailItem { id: logsItem; icon: "SquareTerminal"; label: Theme.tr("Логи", "Logs"); active: rail.current === "logs"; onClicked: rail.selected("logs") }
    }
    RailItem {
        id: aboutItem
        x: 8
        width: rail.width - 16
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 12
        icon: "Info"
        label: Theme.tr("О программе", "About")
        active: rail.current === "about"
        onClicked: rail.selected("about")
    }

    component RailItem: Item {
        id: item
        property string icon
        property string label
        property bool active: false
        property bool showLabel: true
        property real iconRotation: 0
        signal clicked()

        width: parent ? parent.width : 0
        height: rail.itemHeight
        readonly property color tint: active || mouse.containsMouse ? Theme.ink : Theme.inkMuted

        Rectangle {
            anchors.fill: parent
            anchors.topMargin: 3
            anchors.bottomMargin: 3
            radius: 8
            color: mouse.containsMouse && !item.active ? Theme.alpha(Theme.ink, 0.06) : "transparent"
            Behavior on color { ColorAnimation { duration: 160 } }
        }
        MorphIcon {
            id: glyph
            x: 14
            anchors.verticalCenter: parent.verticalCenter
            width: 20; height: 20
            icon: item.icon
            color: item.tint
            rotation: item.iconRotation
            Behavior on rotation { SpringAnimation { spring: 4; damping: 0.35; epsilon: 0.5 } }
            Behavior on color { ColorAnimation { duration: 180 } }
        }
        // Labels slide out of the icons as the panel unfolds.
        LText {
            x: glyph.x + 34 + (rail.expanded ? 0 : -16)
            anchors.verticalCenter: parent.verticalCenter
            width: parent.width - 48
            visible: item.showLabel
            opacity: rail.expanded ? 1 : 0
            text: item.label
            font.pixelSize: 14
            color: item.tint
            Behavior on opacity { NumberAnimation { duration: rail.expanded ? 220 : 100 } }
            Behavior on x { NumberAnimation { duration: 320; easing.type: Easing.OutQuint } }
        }
        MouseArea {
            id: mouse
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            onClicked: item.clicked()
        }
        ToolTip.visible: (!rail.expanded || !item.showLabel) && mouse.containsMouse
        ToolTip.text: item.label
        ToolTip.delay: 500
    }
}
