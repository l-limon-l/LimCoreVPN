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
    readonly property bool masked: gradient && GraphicsInfo.api !== GraphicsInfo.Software
    property color from: Theme.primary
    property color to: Theme.tertiary
    implicitWidth: label.implicitWidth
    implicitHeight: label.implicitHeight

    LText {
        id: label
        width: Math.min(implicitWidth, root.width)
        color: root.masked ? "black" : root.gradient ? root.from : root.color
        visible: !root.masked
        // The gradient's mask, drawn at twice the size so the letters' edges stay smooth.
        layer.enabled: root.masked
        layer.smooth: true
        layer.mipmap: true
        layer.textureSize: Qt.size(Math.ceil(width * 2 * Theme.uiScale * Screen.devicePixelRatio), Math.ceil(height * 2 * Theme.uiScale * Screen.devicePixelRatio))
    }
    Rectangle {
        visible: root.masked
        width: label.width
        height: label.height
        gradient: Gradient {
            orientation: Gradient.Horizontal
            GradientStop { position: 0; color: root.from }
            GradientStop { position: 1; color: root.to }
        }
        layer.enabled: visible
        layer.textureSize: Qt.size(Math.ceil(width * Theme.uiScale * Screen.devicePixelRatio), Math.ceil(height * Theme.uiScale * Screen.devicePixelRatio))
        layer.effect: MultiEffect {
            maskEnabled: true
            maskSource: label
            // Smoothstep over the whole 0..1 alpha: the letters keep their antialiased edges.
            maskThresholdMin: 0.5
            maskSpreadAtMin: 1
        }
    }
}
