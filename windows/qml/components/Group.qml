import QtQuick
import QtQuick.Effects
import LimCore

// A category's card: its rows (RowDivider between them), the corners rounded off by a mask so
// the rows' own backgrounds and hover tints follow them.
Item {
    id: group
    default property alias rows: column.data
    width: parent ? parent.width : 0
    implicitHeight: column.implicitHeight

    Column {
        id: column
        width: parent.width
    }

    // Shader masks cannot render on Qt Quick's software backend.
    clip: true
    layer.enabled: GraphicsInfo.api !== GraphicsInfo.Software
    layer.effect: MultiEffect {
        maskEnabled: true
        maskSource: shape
        maskThresholdMin: 0.5
        maskSpreadAtMin: 1.0
    }
    Rectangle {
        id: shape
        anchors.fill: parent
        visible: false
        layer.enabled: true
        layer.smooth: true
        radius: Theme.cardRadius
        color: "black"
    }
}
