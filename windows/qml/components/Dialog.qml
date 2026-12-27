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
    readonly property real maxCardHeight: parent ? Math.max(0, parent.height - 32) : 600

    // Keep a focused field and its inline validation message together on short windows.
    function scrollToTop() { dialogFlick.contentY = 0 }
    function revealItem(item) {
        if (!visible || !item || dialogFlick.height <= 0) return
        const top = item.mapToItem(body, 0, 0).y
        const bottom = top + item.height
        if (top < dialogFlick.contentY) dialogFlick.contentY = Math.max(0, top)
        else if (bottom > dialogFlick.contentY + dialogFlick.height)
            dialogFlick.contentY = Math.max(0, Math.min(top, bottom - dialogFlick.height))
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: Math.min(cardWidth, parent ? Math.max(0, parent.width - 32) : cardWidth)
    height: Math.min(maxCardHeight, contentColumn.implicitHeight + topPadding + bottomPadding)
    modal: true
    focus: true
    padding: 24
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside

    Overlay.modal: Rectangle { color: Qt.rgba(0, 0, 0, 0.55) }
    background: Rectangle {
        radius: 28
        color: Theme.panel
        border.color: Theme.outlineVariant
        border.width: 1
    }
    contentItem: Column {
        id: contentColumn
        spacing: 16
        LText {
            id: heading
            width: parent.width
            text: dialog.title
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            font.pixelSize: 20
            font.weight: Font.DemiBold
            visible: text.length > 0
        }
        Flickable {
            id: dialogFlick
            width: parent.width
            height: Math.min(body.implicitHeight, Math.max(0, dialog.maxCardHeight - dialog.topPadding - dialog.bottomPadding
                             - (heading.visible ? heading.implicitHeight + contentColumn.spacing : 0)
                             - (buttonsRow.visible ? buttonsRow.implicitHeight + contentColumn.spacing : 0)))
            contentWidth: width
            contentHeight: body.implicitHeight
            clip: true
            interactive: contentHeight > height
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar {}
            SmoothWheel { flickable: dialogFlick }
            Column {
                id: body
                width: parent.width
                spacing: 8
            }
        }
        Row {
            id: buttonsRow
            visible: children.length > 0
            anchors.right: parent.right
            spacing: 8
        }
    }
    enter: Transition {
        NumberAnimation { property: "opacity"; from: 0; to: 1; duration: 180 }
        NumberAnimation { property: "scale"; from: Theme.reduceMotion ? 1 : 0.97; to: 1; duration: 200; easing.type: Easing.OutCubic }
    }
    exit: Transition {
        NumberAnimation { property: "opacity"; from: 1; to: 0; duration: 140 }
        NumberAnimation { property: "scale"; from: 1; to: Theme.reduceMotion ? 1 : 0.98; duration: 160 }
    }
}
