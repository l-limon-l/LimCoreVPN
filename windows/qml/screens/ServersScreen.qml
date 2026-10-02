import QtQuick
import LimCore

// Happ's main screen: the server list on the left, the connection panel on the right.
Item {
    id: screen
    signal addClicked()

    ServerList {
        id: list
        anchors.left: parent.left
        anchors.top: parent.top
        anchors.bottom: parent.bottom
        width: parent.width * 1 / 1.9
        onAddClicked: screen.addClicked()
    }
    ConnectionPanel {
        anchors.left: list.right
        anchors.right: parent.right
        anchors.top: parent.top
        anchors.bottom: parent.bottom
    }
}
