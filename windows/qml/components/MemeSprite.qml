import QtQuick
import QtQuick.Window

// Android's original sprite sheets, at 25 fps. Stop when the containing window is hidden.
AnimatedSprite {
    property bool connectedFace: false
    source: connectedFace ? "qrc:/qt/qml/LimCore/resources/memes/connected.png" : "qrc:/qt/qml/LimCore/resources/memes/think.png"
    frameWidth: connectedFace ? 100 : 192
    frameHeight: frameWidth
    frameCount: connectedFace ? 13 : 30
    frameDuration: 40
    interpolate: false
    running: visible && (!Window.window || Window.window.visible)
}
