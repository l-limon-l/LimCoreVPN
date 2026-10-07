import QtQuick
import QtQuick.Effects
import LimCore

// A line of text in [color], or filled with the palette's accent gradient (primary → tertiary).
Item {
    id: root
    property alias text: label.text
    property alias font: label.font
    property color color: Theme.ink
    property bool gradient: Theme.accentGradient
    property color from: Theme.primary
    property color to: Theme.tertiary
    implicitWidth: label.implicitWidth
    implicitHeight: label.implicitHeight

    LText {
        id: label
        width: Math.min(implicitWidth, root.width)
        color: root.gradient ? "black" : root.color
        visible: !root.gradient
        // The gradient's mask.
        layer.enabled: root.gradient
    }
    Rectangle {
        visible: root.gradient
        width: label.width
        height: label.height
        gradient: Gradient {
            orientation: Gradient.Horizontal
            GradientStop { position: 0; color: root.from }
            GradientStop { position: 1; color: root.to }
        }
        layer.enabled: visible
        layer.effect: MultiEffect {
            maskEnabled: true
            maskSource: label
        }
    }
}
