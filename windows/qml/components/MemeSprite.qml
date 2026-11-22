import QtQuick
import QtQuick.Window

// Android's sprite sheets at 60 fps (72 frames, 1.2 s; 30 frames, 0.5 s). Stop when the containing window is hidden.
AnimatedSprite {
    property bool connectedFace: false
    source: connectedFace ? "qrc:/qt/qml/LimCore/resources/memes/connected.png" : "qrc:/qt/qml/LimCore/resources/memes/think.png"
    frameWidth: connectedFace ? 100 : 192
    frameHeight: frameWidth
    frameCount: connectedFace ? 30 : 72
    frameRate: 60
    interpolate: false
    running: visible && (!Window.window || Window.window.visible)
}
