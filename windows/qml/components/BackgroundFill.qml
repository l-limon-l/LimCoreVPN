import QtQuick
import QtQuick.Shapes
import LimCore
import "../Palette.js" as Palette

// The palette's background gradient over a window or a panel of [base] colour: tinted by
// [start] where it begins and [end] where it ends, in the palette's direction (CSS degrees).
// Fills its parent's rounded rectangle; put it first among the parent's children.
Shape {
    id: fill
    property color base: Theme.panel
    property real radius: 0
    property int angle: Theme.backgroundAngle
    property color start: Theme.primary
    property color end: Theme.tertiary
    property real tint: Theme.backgroundTint
    readonly property var line: Palette.gradientLine(angle, width, height)

    anchors.fill: parent
    preferredRendererType: Shape.CurveRenderer
    ShapePath {
        strokeWidth: -1
        strokeColor: "transparent"
        fillGradient: LinearGradient {
            x1: fill.line.x1; y1: fill.line.y1
            x2: fill.line.x2; y2: fill.line.y2
            GradientStop { position: 0; color: Palette.lerp(String(fill.base), String(fill.start), fill.tint) }
            GradientStop { position: 0.45; color: fill.base }
            GradientStop { position: 1; color: Palette.lerp(String(fill.base), String(fill.end), fill.tint) }
        }
        PathRectangle {
            width: fill.width
            height: fill.height
            radius: fill.radius
        }
    }
}
