import QtQuick
import LimCore

// A thin line between rows of a category's card, inset from its left edge.
Rectangle {
    width: parent ? parent.width : 0
    height: 1
    color: Theme.tile
    Rectangle {
        x: 16
        width: parent.width - 16
        height: 1
        color: Theme.alpha(Theme.outlineVariant, 0.6)
    }
}
