import QtQuick
import LimCore

// Happ's "Excluded routes": a list of IPv4 and IPv6 networks that bypass the tunnel, with an add field
// that checks what's typed.
Page {
    id: page
    title: Theme.tr("Исключённые маршруты", "Excluded routes")
    parentTitle: Theme.tr("Дополнительные настройки", "Advanced settings")
    readonly property var routes: App.settings.excluded_routes.split("\n").map((l) => l.trim()).filter((l) => l.length > 0)
    property string error

    function store(list) {
        App.settings.excluded_routes = list.join("\n")
    }
    function add() {
        const value = field.input.text.trim()
        if (!App.validCidr(value)) { error = Theme.tr("Неверный CIDR (ожидается 10.0.0.0/8 или 2001:db8::/32)", "Invalid CIDR (expected 10.0.0.0/8 or 2001:db8::/32)"); return }
        if (routes.indexOf(value) >= 0) { error = Theme.tr("Уже в списке", "Already in the list"); return }
        store(routes.concat([value]))
        field.input.text = ""
        error = ""
    }

    SectionLabel { text: Theme.tr("Список CIDR", "CIDR list") }
    Group {
        Repeater {
            model: page.routes
            Column {
                required property string modelData
                width: parent ? parent.width : 0
                SettingRow {
                    title: modelData
                    IconButton {
                        icon: "Trash"
                        tooltip: Theme.tr("Убрать", "Remove")
                        onClicked: page.store(page.routes.filter((r) => r !== modelData))
                    }
                }
                RowDivider {}
            }
        }
        SettingRow {
            title: Theme.tr("Добавить CIDR…", "Add CIDR…")
            InlineField {
                id: field
                width: 200
                placeholder: "10.0.0.0/8"
                onAccepted: page.add()
                onEdited: page.error = ""
            }
            IconButton { icon: "Plus"; tooltip: Theme.tr("Добавить", "Add"); onClicked: page.add() }
        }
    }
    LText { visible: page.error.length > 0; topPadding: 6; text: page.error; color: Theme.error }
    Hint {
        text: Theme.tr("Перечисленные сети идут в обход туннеля, а в режиме прокси — напрямую.",
                       "These networks bypass the tunnel, and go direct in proxy mode.")
    }
}
