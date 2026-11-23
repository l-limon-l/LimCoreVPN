import QtQuick
import QtQuick.Window
import LimCore

// The animated emoji of the meme settings, drawn as vectors for every display frame: 🤔, or 😎 when
// cool. Stops while its window is hidden.
PaintedMemeFace {
    id: face
    textureSize: Qt.size(Math.ceil(width * Theme.uiScale), Math.ceil(height * Theme.uiScale))
    colors: Theme.memeColors
    FrameAnimation {
        running: face.visible && (!face.Window.window || face.Window.window.visible)
        onTriggered: face.time += frameTime * 1000
    }
}
