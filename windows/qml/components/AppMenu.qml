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

    function move(step) {
        const choices = []
        let index = -1
        let current = -1
        for (const child of column.children) {
            if (!(child instanceof MenuEntry) || !child.visible || !child.enabled) continue
            if (child.activeFocus) index = choices.length
            if (child.selected === true) current = choices.length
            choices.push(child)
        }
        if (!choices.length) return
        const next = index < 0 ? Math.max(0, current) : (index + step + choices.length) % choices.length
        const entry = choices[next]
        entry.forceActiveFocus(Qt.TabFocusReason)
        entriesFlick.contentY = Math.max(0, Math.min(entry.y, Math.max(entriesFlick.contentY, entry.y + entry.height - entriesFlick.height)))
    }
    onOpened: move(0)

    background: Rectangle {
        radius: 14
        color: Theme.surfaceContainerHigh
        border.color: Theme.outlineVariant
        border.width: 1
    }
    contentItem: Flickable {
        id: entriesFlick
        Keys.onDownPressed: menu.move(1)
        Keys.onUpPressed: menu.move(-1)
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
        NumberAnimation { property: "scale"; from: Theme.reduceMotion ? 1 : 0.97; to: 1; duration: 160; easing.type: Easing.OutCubic }
    }
    exit: Transition {
        NumberAnimation { property: "opacity"; from: 1; to: 0; duration: 100 }
    }
}
