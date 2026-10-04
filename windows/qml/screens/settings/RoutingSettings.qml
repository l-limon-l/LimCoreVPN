import QtQuick
import LimCore

// Routing profiles in Happ's format (happ://routing/add/…, JSON or base64): the active one, and
// in the menu adding, importing, editing and exporting them.
Page {
    id: page
    title: Theme.tr("Правила маршрутизации", "Routing rules")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    signal edit(string profileId)
    // Re-reads the geo states when a download starts or ends.
    QtObject {
        id: geoTick
        property int value: 0
    }
    Connections {
        target: App
        function onGeoChanged() { geoTick.value++ }
    }

    SectionLabel {
        text: Theme.tr("Правила маршрутизации", "Routing rules")
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.toggle()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Добавить профиль маршрутизации", "Add a routing profile")
                    icon: "RoutePlus"
                    onTriggered: { menu.close(); page.edit("") }
                }
                MenuEntry {
                    text: Theme.tr("Импортировать профиль из буфера обмена", "Import a profile from the clipboard")
                    icon: "RouteImport"
                    onTriggered: { menu.close(); App.importRouting(App.clipboardText()) }
                }
            }
        }
    }
    Group {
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
        text: Theme.tr("Правила маршрутизации обеспечивают гибкое управление трафиком с использованием настроек Proxy, Direct и Block. Профиль добавляется в меню справа, ссылкой limcore://routing/add/… (или happ://) либо из буфера обмена.",
                       "Routing rules steer traffic with Proxy, Direct and Block. Add a profile from the menu on the right, with a limcore://routing/add/… (or happ://) link or from the clipboard.")
    }

    SectionLabel { visible: App.routingProfiles.length > 0; text: Theme.tr("Профиль маршрутизации", "Routing profile") }
    Group {
        visible: App.routingProfiles.length > 0
        RadioRow {
            title: Theme.tr("Выключено", "Off")
            subtitle: Theme.tr("Только маршрутизация из конфигурации сервера", "Only the server config's own routing")
            selected: App.activeRoutingId.length === 0
            onClicked: App.setActiveRouting("")
        }
        Repeater {
            model: App.routingProfiles
            Column {
                id: profileRow
                required property var modelData
                width: parent ? parent.width : 0
                RowDivider {}
                RadioRow {
                    // What its own geo files are doing, as Happ marks them.
                    readonly property string geo: { App.routingProfiles; geoTick.value; return App.geoState(profileRow.modelData.id) }
                    title: profileRow.modelData.name
                    subtitle: geo === "none" ? "" : geo === "ready" ? Theme.tr("Geo-файлы: загружены", "Geo files: downloaded")
                              : geo === "downloading" ? Theme.tr("Geo-файлы: загрузка…", "Geo files: downloading…")
                              : Theme.tr("Geo-файлы: не загружены", "Geo files: not downloaded")
                    selected: App.activeRoutingId === profileRow.modelData.id
                    onClicked: App.setActiveRouting(profileRow.modelData.id)
                    IconButton {
                        id: rowMore
                        icon: "MoreHorizontal"
                        tooltip: Theme.tr("Ещё", "More")
                        onClicked: rowMenu.toggle()
                        AppMenu {
                            id: rowMenu
                            x: rowMore.width - width
                            MenuEntry { text: Theme.tr("Изменить", "Edit"); icon: "Pencil"; onTriggered: { rowMenu.close(); page.edit(profileRow.modelData.id) } }
                            MenuEntry {
                                visible: App.geoState(profileRow.modelData.id) !== "none"
                                text: Theme.tr("Скачать geo-файлы", "Download geo files")
                                icon: "Download"
                                onTriggered: { rowMenu.close(); App.downloadGeo(profileRow.modelData.id) }
                            }
                            MenuEntry {
                                text: Theme.tr("Экспорт ссылкой", "Export as a link")
                                icon: "Link"
                                onTriggered: { rowMenu.close(); App.copyText(App.exportRouting(profileRow.modelData.id, true)); App.showMessage(Theme.tr("Скопировано", "Copied")) }
                            }
                            MenuEntry {
                                text: Theme.tr("Экспорт в JSON", "Export as JSON")
                                icon: "Braces"
                                onTriggered: { rowMenu.close(); App.copyText(App.exportRouting(profileRow.modelData.id, false)); App.showMessage(Theme.tr("Скопировано", "Copied")) }
                            }
                            MenuDivider {}
                            MenuEntry { text: Theme.tr("Удалить", "Delete"); icon: "Trash"; danger: true; onTriggered: { rowMenu.close(); confirm.profile = profileRow.modelData; confirm.open() } }
                        }
                    }
                }
            }
        }
    }

    ConfirmDialog {
        id: confirm
        property var profile: ({})
        title: Theme.tr("Удалить профиль?", "Delete the profile?")
        text: profile.name || ""
        onConfirmed: App.deleteRouting(profile.id)
    }
}
