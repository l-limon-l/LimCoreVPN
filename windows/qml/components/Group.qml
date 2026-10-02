import QtQuick
import LimCore

// Rows in one card, separated by thin lines.
Rectangle {
    default property alias rows: column.data
    width: parent ? parent.width : 0
    implicitHeight: column.implicitHeight
    radius: Theme.cardRadius
    color: Theme.surfaceContainer
    border.color: Theme.alpha(Theme.outlineVariant, 0.6)
    border.width: 1
    clip: true

    Column {
        id: column
        width: parent.width
    }
}
