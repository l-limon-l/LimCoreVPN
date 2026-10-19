import QtQuick
import QtQuick.Controls.Basic
import LimCore

// The app's context menus: a compact card with 32 px rows, a hover tint and destructive items
// in red. Opens under its parent (or at x, y when set before open()).
Popup {
    id: menu
    default property alias entries: column.data
    property int minWidth: 180
    padding: 4
    implicitWidth: Math.min(Math.max(minWidth, column.implicitWidth + 8), Overlay.overlay ? Overlay.overlay.width - 16 : 10000)
    implicitHeight: column.implicitHeight + topPadding + bottomPadding
    height: Math.min(implicitHeight, Overlay.overlay ? Overlay.overlay.height - 16 : implicitHeight)
    y: parent ? parent.height + 4 : 0
    modal: false
    // Kept inside the window: near the bottom edge the menu moves up instead of being cut off.
    margins: 8
    focus: true
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside
    // A press on the button that opened it closes the menu before the button's click arrives;
    // toggle() then mustn't open it again.
    property real closedAt: 0
    onAboutToHide: closedAt = Date.now()
    function toggle() {
        if (opened) close()
        else if (Date.now() - closedAt > 300) open()
    }

    background: Rectangle {
        radius: 14
        color: Theme.surfaceContainerHigh
        border.color: Theme.outlineVariant
        border.width: 1
    }
    contentItem: Flickable {
        contentWidth: width
        contentHeight: column.implicitHeight
        boundsBehavior: Flickable.StopAtBounds
        interactive: contentHeight > height
        clip: true
        ScrollBar.vertical: ScrollBar {}
        Column {
            id: column
            width: menu.availableWidth
        }
    }
    enter: Transition {
        NumberAnimation { property: "opacity"; from: 0; to: 1; duration: 120 }
        NumberAnimation { property: "scale"; from: 0.94; to: 1; duration: 160; easing.type: Easing.OutCubic }
    }
    exit: Transition {
        NumberAnimation { property: "opacity"; from: 1; to: 0; duration: 100 }
    }
}
