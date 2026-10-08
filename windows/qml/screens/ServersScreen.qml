import QtQuick
import LimCore

// Happ's main screen: the server list on the left, the connection panel on the right.
Item {
    id: screen
    signal addClicked()

    Rectangle {
        anchors.fill: list
        radius: Theme.panelRadius
        color: Theme.panel
        BackgroundFill {
            visible: Theme.backgroundGradient
            radius: Theme.panelRadius
        }
    }
    ServerList {
        id: list
        anchors.left: parent.left
        anchors.top: parent.top
        anchors.bottom: parent.bottom
        width: (parent.width - Theme.panelGap) * 1 / 1.9
        onAddClicked: screen.addClicked()
    }
    ConnectionPanel {
        anchors.left: list.right
        anchors.leftMargin: Theme.panelGap
        anchors.right: parent.right
        anchors.top: parent.top
        anchors.bottom: parent.bottom
    }
}
