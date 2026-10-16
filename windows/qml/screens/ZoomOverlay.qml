import QtQuick
import LimCore

// Ctrl+wheel steps the interface scale (Settings → Interface's choices). The scale is Qt's, fixed when the app starts,
// so the new value shows in a chip and, once the wheel rests, the app offers to restart with it.
Item {
    id: zoom
    anchors.fill: parent

    readonly property var steps: [75, 90, 100, 110, 125, 150, 175, 200]
    property int pending: App.settings.desktop_ui_scale

    function step(direction) {
        let i = steps.indexOf(pending)
        if (i < 0) i = steps.indexOf(100)
        pending = steps[Math.max(0, Math.min(steps.length - 1, i + direction))]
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
        onTriggered: {
            chip.opacity = 0
            if (zoom.pending === App.settings.desktop_ui_scale) return
            confirm.chosen = zoom.pending
            confirm.open()
        }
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
            text: zoom.pending + "%"
            color: Theme.inverseInk
            font.pixelSize: 22
            font.weight: Font.DemiBold
        }
    }

    ConfirmDialog {
        id: confirm
        property int chosen: 100
        title: Theme.tr("Масштаб %1%", "Scale %1%").arg(confirm.chosen)
        text: Theme.tr("Новый масштаб применится после перезапуска LimCore. Подключение восстановится само.",
                       "The new scale applies once LimCore restarts. The connection comes back by itself.")
        confirmText: Theme.tr("Перезапустить", "Restart")
        onConfirmed: {
            App.settings.desktop_ui_scale = confirm.chosen
            App.restart()
        }
        // Cancelled: the wheel starts again from the scale in use.
        onClosed: zoom.pending = App.settings.desktop_ui_scale
    }
}
