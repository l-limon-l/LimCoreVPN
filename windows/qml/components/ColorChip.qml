import QtQuick
import LimCore

// A colour in a rounded square, over a checkerboard so transparency shows.
Item {
    id: chip
    property color color
    property real radius: 8
    implicitWidth: 28
    implicitHeight: 28

    Rectangle {
        anchors.fill: parent
        radius: chip.radius
        color: "white"
        visible: chip.color.a < 1
        layer.enabled: visible
        layer.textureSize: Qt.size(Math.ceil(width * Theme.uiScale * Screen.devicePixelRatio), Math.ceil(height * Theme.uiScale * Screen.devicePixelRatio))
        Canvas {
            anchors.fill: parent
            onPaint: {
                const ctx = getContext("2d")
                ctx.fillStyle = "#CCCCCC"
                const cell = 6
                for (let y = 0; y * cell < height; y++)
                    for (let x = y % 2; x * cell < width; x += 2)
                        ctx.fillRect(x * cell, y * cell, cell, cell)
            }
        }
    }
    Rectangle {
        anchors.fill: parent
        radius: chip.radius
        color: chip.color
        border.width: 1
        border.color: Theme.outlineVariant
    }
}
