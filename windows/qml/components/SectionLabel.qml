import QtQuick
import QtQuick.Layouts
import LimCore

// A category's title above its card (in the accent gradient when the palette has one); [trailing] sits at its right end.
Item {
    id: root
    property string text
    default property alias trailing: trailingRow.data
    width: parent ? parent.width : 0
    implicitHeight: 50

    AccentText {
        anchors.left: parent.left
        anchors.leftMargin: 4
        anchors.right: trailingRow.left
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 8
        text: root.text
        font.pixelSize: 14
        font.weight: Font.DemiBold
    }
    Row {
        id: trailingRow
        anchors.right: parent.right
        anchors.verticalCenter: parent.verticalCenter
        anchors.verticalCenterOffset: 6
    }
}
