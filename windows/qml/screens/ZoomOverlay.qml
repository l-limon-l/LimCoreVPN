import QtQuick
import LimCore

// Ctrl+wheel applies the same live scale as Settings → Interface.
Item {
    id: zoom
    anchors.fill: parent

    readonly property var steps: [75, 90, 100, 110, 125, 150, 175, 200]
    readonly property int current: App.settings.desktop_ui_scale

    function step(direction) {
        let i = steps.indexOf(current)
        if (i < 0) i = steps.indexOf(100)
        App.settings.desktop_ui_scale = steps[Math.max(0, Math.min(steps.length - 1, i + direction))]
        chip.opacity = 1
        rest.restart()
    }

    Connections {
        target: App
        function onZoomRequested(direction) { zoom.step(direction) }
    }

    Timer {
        id: rest
        interval: 1200
        onTriggered: chip.opacity = 0
    }

    Rectangle {
        id: chip
        anchors.centerIn: parent
        width: label.implicitWidth + 40
        height: label.implicitHeight + 24
        radius: height / 2
        color: Theme.inverseSurface
        opacity: 0
        visible: opacity > 0
        Behavior on opacity { NumberAnimation { duration: 160 } }
        LText {
            id: label
            anchors.centerIn: parent
            text: zoom.current + "%"
            color: Theme.inverseInk
            font.pixelSize: 22
            font.weight: Font.DemiBold
        }
    }

}
