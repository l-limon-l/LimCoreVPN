import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Keep both panels usable when zoom or a small window leaves too little space side by side.
Flickable {
    id: screen
    signal addClicked()
    readonly property bool compact: width < 760 || height < 540
    contentWidth: width
    contentHeight: compact ? panel.height + Theme.panelGap + list.height : height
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
        y: screen.compact ? panel.height + Theme.panelGap : 0
        width: screen.compact ? screen.width : (screen.width - Theme.panelGap) / 1.9
        height: screen.compact ? Math.max(320, screen.height) : screen.height
        onAddClicked: screen.addClicked()
    }
    ConnectionPanel {
        id: panel
        x: screen.compact ? 0 : list.width + Theme.panelGap
        y: 0
        width: screen.compact ? screen.width : screen.width - x
        height: screen.compact ? 540 : screen.height
    }
}
