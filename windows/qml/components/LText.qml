import QtQuick
import LimCore

// The app's text: its font and the theme's colour unless told otherwise.
Text {
    color: Theme.ink
    font.family: Theme.font
    font.pixelSize: 13
    textFormat: Text.PlainText
    elide: Text.ElideRight
}
