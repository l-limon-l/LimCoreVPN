import QtQuick
import LimCore
import "../Palette.js" as Palette

// The palette's background gradient over a window or a panel of [base] colour: tinted by
// [start] where it begins and [end] where it ends, in the palette's direction (CSS degrees).
// Fills its parent's rounded rectangle; put it first among the parent's children.
// Keep the gradient in one cached image. Qt 6.8's curve material can crash in
// QSGGradientCache::get on the render thread when the scene changes.
Canvas {
    id: fill
    property color base: Theme.panel
    property real radius: 0
    property int angle: Theme.backgroundAngle
    property color start: Theme.primary
    property color end: Theme.tertiary
    property real tint: Theme.backgroundTint
    readonly property var line: Palette.gradientLine(angle, width, height)

    anchors.fill: parent
    renderTarget: Canvas.Image
    onVisibleChanged: if (visible) requestPaint()
    onLineChanged: requestPaint()
    onBaseChanged: requestPaint()
    onStartChanged: requestPaint()
    onEndChanged: requestPaint()
    onRadiusChanged: requestPaint()
    onTintChanged: requestPaint()
    onPaint: {
        if (!visible || width <= 0 || height <= 0) return
        const ctx = getContext("2d")
        ctx.clearRect(0, 0, width, height)
        const gradient = ctx.createLinearGradient(line.x1, line.y1, line.x2, line.y2)
        gradient.addColorStop(0, Palette.lerp(String(base), String(start), tint))
        gradient.addColorStop(0.45, String(base))
        gradient.addColorStop(1, Palette.lerp(String(base), String(end), tint))
        ctx.fillStyle = gradient
        ctx.beginPath()
        const r = Math.min(radius, width / 2, height / 2)
        ctx.roundedRect(0, 0, width, height, r, r)
        ctx.fill()
    }
}
