import QtQuick
import LimCore

// Happ's side panel, a rounded panel: icons only, or icons with labels once the arrow at the top
// unfolds it (the arrow then turns to point back). One highlight tile glides between the items:
// it stretches toward where it's going and pulls its tail after it.
Rectangle {
    id: rail
    property string current
    readonly property bool canExpand: parent && parent.width >= 680
    readonly property bool expanded: canExpand && App.settings.desktop_rail_expanded
    readonly property int itemHeight: Math.max(34, Math.min(46, Math.floor((height - 30) / (canExpand ? 6 : 5))))
    signal selected(string section)
    signal addClicked()

    width: expanded ? 190 : 64
    radius: Theme.panelRadius
    color: Theme.panelOnWindow
    Behavior on width { enabled: !Theme.reduceMotion && rail.canExpand; NumberAnimation { duration: 210; easing.type: Easing.OutCubic } }

    // Where each section's item sits inside the rail.
    function itemTop(section) {
        const item = { servers: serversItem, settings: settingsItem, statistics: statisticsItem, about: aboutItem }[section]
        return item ? item.mapToItem(rail, 0, 0).y : -100
    }
    // The highlight moves only when the section changes; a click on the open section or a resize
    // of the window (the About item sits at the bottom) puts it in place without replaying.
    property real targetTop: -100
    function place(animated) {
        const top = itemTop(current)
        if (Math.abs(top - targetTop) < 0.5 && (animated || Math.abs(bottomTo - topTo - itemHeight + 6) < 0.5)) return
        targetTop = top
        if (!animated || Theme.reduceMotion) {
            move.stop()
            progress = 1
            topFrom = topTo = top + 3
            bottomFrom = bottomTo = top + itemHeight - 3
            return
        }
        // Start from wherever the highlight is now, even halfway through a move.
        topFrom = barTop
        bottomFrom = barBottom
        topTo = top + 3
        bottomTo = top + itemHeight - 3
        down = topTo > topFrom
        progress = 0
        move.restart()
    }
    onCurrentChanged: place(true)
    onHeightChanged: place(false)
    // The column lays its items out after this, so place once more when it has.
    Component.onCompleted: { place(false); Qt.callLater(place, false) }

    // One clock for the whole move, so the tile and both ends of the bar always agree.
    property real progress: 1
    property bool down: true
    property real topFrom: 0
    property real topTo: 0
    property real bottomFrom: 0
    property real bottomTo: 0
    NumberAnimation { id: move; target: rail; property: "progress"; from: 0; to: 1; duration: 380 }
    function ease(t) { return 1 - Math.pow(1 - Math.min(1, Math.max(0, t)), 3) }
    // The leading end gets there in half the time, the trailing one catches up.
    readonly property real leadEase: ease(progress / 0.5)
    readonly property real trailEase: ease(progress)
    readonly property real barTop: topFrom + (topTo - topFrom) * (down ? trailEase : leadEase)
    readonly property real barBottom: bottomFrom + (bottomTo - bottomFrom) * (down ? leadEase : trailEase)

    // The selection: a filled tile that stretches toward the chosen item.
    Rectangle {
        x: 8
        objectName: "railSelection"
        y: rail.barTop
        width: rail.width - 16
        height: Math.max(0, rail.barBottom - rail.barTop)
        radius: 14
        color: Theme.tileSelected
    }

    Column {
        anchors.fill: parent
        anchors.topMargin: 12
        anchors.bottomMargin: 12
        anchors.leftMargin: 8
        anchors.rightMargin: 8

        RailItem {
            visible: rail.canExpand
            icon: "ArrowRight"
            label: rail.expanded ? Theme.tr("Свернуть панель", "Collapse") : Theme.tr("Развернуть панель", "Expand")
            showLabel: false
            iconRotation: rail.expanded ? 180 : 0
            onClicked: App.settings.desktop_rail_expanded = !rail.expanded
        }
        Item { visible: rail.canExpand; width: 1; height: 6 }
        // The plus opens the add window over the current page, as in Happ.
        RailItem { icon: "SquarePlus"; label: Theme.tr("Добавить", "Add"); onClicked: rail.addClicked() }
        RailItem { id: serversItem; icon: "Globe"; label: Theme.tr("Серверы", "Servers"); active: rail.current === "servers"; onClicked: rail.selected("servers") }
        RailItem { id: settingsItem; icon: "Settings"; label: Theme.tr("Настройки", "Settings"); active: rail.current === "settings"; onClicked: rail.selected("settings") }
        RailItem { id: statisticsItem; icon: "Activity"; label: Theme.tr("Статистика", "Statistics"); active: rail.current === "statistics"; onClicked: rail.selected("statistics") }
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
        // Column positions are finalized after a compact rail loses its
        // expand button, later than the window's width/height change.
        onYChanged: if (active) Qt.callLater(rail.place, false)
        onHeightChanged: if (active) Qt.callLater(rail.place, false)
        property bool showLabel: true
        property real iconRotation: 0
        signal clicked()
        activeFocusOnTab: true
        Accessible.role: Accessible.Button
        Accessible.name: label
        Accessible.selected: active
        Accessible.onPressAction: item.clicked()
        Keys.onSpacePressed: item.clicked()
        Keys.onReturnPressed: item.clicked()
        Keys.onEnterPressed: item.clicked()

        width: parent ? parent.width : 0
        height: rail.itemHeight
        readonly property color tint: active || mouse.containsMouse ? Theme.ink : Theme.inkMuted

        Rectangle {
            anchors.fill: parent
            anchors.topMargin: 3
            anchors.bottomMargin: 3
            radius: 14
            border.width: item.activeFocus ? 1 : 0
            border.color: Theme.primary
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
        Tip {
            side: "right"
            text: item.label
            visible: (!rail.expanded || !item.showLabel) && mouse.containsMouse
        }
    }
}
