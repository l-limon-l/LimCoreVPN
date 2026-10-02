import QtQuick
import LimCore

// A small caption above a group of menu items.
LText {
    width: parent ? parent.width : 0
    leftPadding: 10
    topPadding: 6
    bottomPadding: 2
    font.pixelSize: 11
    color: Theme.inkMuted
}
