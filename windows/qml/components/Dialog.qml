import QtQuick
import QtQuick.Controls.Basic
import LimCore

// A dialog card over the dimmed window: a title, [content] and [buttons] at the bottom right.
Popup {
    id: dialog
    property string title
    default property alias content: body.data
    property alias buttons: buttonsRow.data
    property int cardWidth: 460

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: cardWidth
    modal: true
    focus: true
    padding: 24
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside

    Overlay.modal: Rectangle { color: Qt.rgba(0, 0, 0, 0.55) }
    background: Rectangle {
        radius: 12
        color: Theme.surfaceContainer
        border.color: Theme.outlineVariant
        border.width: 1
    }
    contentItem: Column {
        spacing: 16
        LText {
            width: parent.width
            text: dialog.title
            font.pixelSize: 20
            font.weight: Font.DemiBold
            visible: text.length > 0
        }
        Column {
            id: body
            width: parent.width
            spacing: 8
        }
        Row {
            id: buttonsRow
            anchors.right: parent.right
            spacing: 8
        }
    }
    enter: Transition {
        NumberAnimation { property: "opacity"; from: 0; to: 1; duration: 180 }
        NumberAnimation { property: "scale"; from: 0.94; to: 1; duration: 320; easing.type: Easing.OutBack; easing.overshoot: 1.1 }
    }
    exit: Transition {
        NumberAnimation { property: "opacity"; from: 1; to: 0; duration: 140 }
        NumberAnimation { property: "scale"; from: 1; to: 0.96; duration: 160 }
    }
}
