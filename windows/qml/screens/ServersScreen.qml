import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Keep both panels usable when zoom or a small window leaves too little space side by side.
Flickable {
    id: screen
    signal addClicked()
    readonly property bool compact: width < 760 || height < 540
    readonly property bool showConnection: !App.servers.empty || App.connection.state !== 0 || App.settings.kill_switch_active
    function reveal(y) {
        scroll.stop()
        cancelFlick()
        const target = Math.max(0, Math.min(y, contentHeight - height))
        if (Theme.reduceMotion) contentY = target
        else {
            scroll.to = target
            scroll.start()
        }
    }
    onDraggingChanged: if (dragging) scroll.stop()
    onCompactChanged: if (!compact) { scroll.stop(); contentY = 0 }
    onShowConnectionChanged: if (!showConnection) { scroll.stop(); contentY = 0 }
    NumberAnimation {
        id: scroll
        target: screen
        property: "contentY"
        duration: 200
        easing.type: Easing.OutCubic
    }
    contentWidth: width
    contentHeight: list.y + list.height
    interactive: compact
    boundsBehavior: Flickable.StopAtBounds
    clip: true
    ScrollBar.vertical: ScrollBar { policy: screen.compact ? ScrollBar.AsNeeded : ScrollBar.AlwaysOff }

    Rectangle {
        anchors.fill: list
        radius: Theme.panelRadius
        color: Theme.panelOnWindow
    }
    ServerList {
        id: list
        x: 0
        y: screen.compact && screen.showConnection ? panel.height + Theme.panelGap : 0
        width: screen.compact || !screen.showConnection ? screen.width : (screen.width - Theme.panelGap) / 1.9
        height: screen.compact ? Math.max(320, screen.height) : screen.height
        connectionAbove: screen.compact && screen.showConnection
        onShowConnection: screen.reveal(0)
        onAddClicked: screen.addClicked()
    }
    ConnectionPanel {
        id: panel
        visible: screen.showConnection
        compact: screen.compact
        onShowServers: screen.reveal(list.y)
        x: screen.compact ? 0 : list.width + Theme.panelGap
        y: 0
        width: screen.compact ? screen.width : screen.width - x
        height: screen.compact ? Math.max(244, Math.min(400, screen.height * 0.56), neededHeight) : screen.height
    }
}
