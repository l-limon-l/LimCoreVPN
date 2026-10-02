import QtQuick
import LimCore

// A thin line between rows of a group.
Rectangle {
    width: parent ? parent.width : 0
    height: 1
    color: Theme.alpha(Theme.outlineVariant, 0.7)
}
