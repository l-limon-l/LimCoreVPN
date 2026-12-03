import QtQuick
import LimCore

// The edit menu of text fields (happ-desktop.md B10), opened by TextMenuFilter on a right click.
// Read-only fields get Copy and Select all only; items are dimmed when there is nothing to act on.
AppMenu {
    id: menu
    // A TextInput or TextEdit (TextArea and TextField are TextEdit and TextInput).
    property Item target
    readonly property bool editable: !!target && !target.readOnly
    readonly property bool hidden: !!target && target.echoMode !== undefined && target.echoMode !== TextInput.Normal
    readonly property bool hasSelection: !!target && target.selectedText.length > 0
    minWidth: 200
    onClosed: destroy()

    function act(f) {
        if (!menu.target) return
        menu.target.forceActiveFocus()
        f(menu.target)
        menu.close()
    }

    MenuEntry {
        visible: menu.editable
        height: visible ? 32 : 0
        text: Theme.tr("Вырезать", "Cut")
        enabled: menu.hasSelection && !menu.hidden
        onTriggered: menu.act((t) => t.cut())
    }
    MenuEntry {
        text: Theme.tr("Копировать", "Copy")
        enabled: menu.hasSelection && !menu.hidden
        onTriggered: menu.act((t) => t.copy())
    }
    MenuEntry {
        visible: menu.editable
        height: visible ? 32 : 0
        text: Theme.tr("Вставить", "Paste")
        enabled: !!menu.target && menu.target.canPaste
        onTriggered: menu.act((t) => t.paste())
    }
    MenuDivider {}
    MenuEntry {
        text: Theme.tr("Выделить всё", "Select all")
        enabled: !!menu.target && menu.target.length > 0
        onTriggered: menu.act((t) => t.selectAll())
    }
}
