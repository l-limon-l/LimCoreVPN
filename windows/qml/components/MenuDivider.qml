import QtQuick
import LimCore

Item {
    width: parent ? parent.width : 0
    height: 9
    Rectangle {
        anchors.centerIn: parent
        width: parent.width - 12
        height: 1
        color: Theme.outlineVariant
    }
}
