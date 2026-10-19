import QtQuick
import LimCore

// Painted icons need a texture matching the live zoom, on top of Qt's system display DPI.
PaintedMorphIcon {
    textureSize: Qt.size(Math.ceil(width * Theme.uiScale), Math.ceil(height * Theme.uiScale))
}
