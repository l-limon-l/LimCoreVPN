import QtQuick
import LimCore

// Routing profiles in Happ's format (happ://routing/add/…, JSON or base64).
Page {
    id: page
    title: Theme.tr("Правила маршрутизации", "Routing rules")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings

    SectionLabel {
        text: Theme.tr("Правила маршрутизации", "Routing rules")
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.open()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Импортировать профиль из буфера обмена", "Import a profile from the clipboard")
                    icon: "RouteImport"
                    onTriggered: { menu.close(); App.importRouting(App.clipboardText()) }
                }
            }
        }
    }
    Group {
        RadioRow {
            visible: App.routingProfiles.length > 0
            title: Theme.tr("Выключено", "Off")
            selected: App.activeRoutingId.length === 0
            onClicked: App.setActiveRouting("")
        }
        Repeater {
            model: App.routingProfiles
            Column {
                required property var modelData
                width: parent ? parent.width : 0
                RowDivider {}
                RadioRow {
                    title: modelData.name
                    selected: App.activeRoutingId === modelData.id
                    onClicked: App.setActiveRouting(modelData.id)
                    IconButton {
                        icon: "Trash"
                        tooltip: Theme.tr("Удалить", "Delete")
                        onClicked: App.deleteRouting(modelData.id)
                    }
                }
            }
        }
        RowDivider { visible: App.routingProfiles.length > 0 }
        DropdownRow {
            title: "User Agent"
            options: ["chrome-win", "chrome-android", "safari-mac", "safari-ios", "firefox", "limcore"]
            current: page.s.geo_user_agent
            labelOf: (v) => ({ "chrome-android": "Chrome (Android)", "chrome-win": "Chrome (Windows)", "safari-mac": "Safari (macOS)",
                               "safari-ios": "Safari (iOS)", "firefox": "Firefox", "limcore": "LimCore" })[v] || v
            onPicked: (v) => page.s.geo_user_agent = v
        }
    }
    Hint {
        text: Theme.tr("Правила маршрутизации обеспечивают гибкое управление трафиком с использованием настроек Proxy, Direct и Block. Профиль добавляется ссылкой limcore://routing/add/… (или happ://), либо из буфера обмена.",
                       "Routing rules steer traffic with Proxy, Direct and Block. Add a profile with a limcore://routing/add/… (or happ://) link or from the clipboard.")
    }
}
