import QtQuick
import LimCore
import "../../Routing.js" as Routing

// A subscription's (or the server list's) routing (spec 2.8), from its menu on the servers screen:
// importing, creating, copying and exporting profiles, the routing switches, and choosing the
// profile its servers connect with. A JSON subscription keeps its own routing: only its
// provider's profile shows, and nothing can be switched.
Page {
    id: page
    property string ownerId
    readonly property var owner: { App.routingRevision; return App.routingOwner(ownerId) }
    readonly property bool json: owner.json === true
    title: owner.name || ""
    parentTitle: Theme.tr("Серверы", "Servers")
    signal navigate(string route)
    signal leave(string section)
    onParentClicked: leave("servers")

    ReconnectHint {}

    SectionLabel {
        text: Theme.tr("Общие", "General")
        IconButton {
            id: more
            visible: !page.json
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.toggle()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Импорт из буфера обмена", "Import from the clipboard")
                    icon: "RouteImport"
                    onTriggered: { menu.close(); App.importRouting(App.clipboardText(), page.ownerId) }
                }
                MenuEntry {
                    text: Theme.tr("Создать новый профиль", "Create a new profile")
                    icon: "RoutePlus"
                    onTriggered: { menu.close(); App.askRouting("name", { ownerId: page.ownerId }) }
                }
                MenuEntry {
                    text: Theme.tr("Скопировать из другой подписки", "Copy from another subscription")
                    icon: "Copy"
                    onTriggered: { menu.close(); App.askRouting("copy", { ownerId: page.ownerId }) }
                }
                MenuEntry {
                    text: Theme.tr("Экспортировать выбранный профиль", "Export the selected profile")
                    icon: "Link"
                    onTriggered: { menu.close(); App.exportSelectedRouting(page.ownerId) }
                }
            }
        }
    }
    Group {
        NavRow { title: Theme.tr("Имя подписки", "Subscription name"); value: page.owner.name || ""; clickable: false }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Включить маршрутизацию", "Enable routing")
            enabled: !page.json
            checked: page.owner.enabled === true
            onToggled: (v) => App.setRoutingEnabled(page.ownerId, v)
            onDisabledClicked: App.setRoutingEnabled(page.ownerId, !checked)
        }
        Column {
            width: parent.width
            visible: !page.json && page.owner.serverList !== true
            RowDivider {}
            SwitchRow {
                title: Theme.tr("Игнорировать импорт роутинга", "Ignore routing imports")
                checked: page.owner.ignoreProfile === true
                onToggled: (v) => App.setRoutingIgnore(page.ownerId, v)
            }
        }
    }
    Hint {
        visible: page.json || page.owner.serverList === true
        text: Theme.tr("Для конфигурации JSON маршрутизация HAPP не применяется. Используются лишь геофайлы из профиля и Tunnel DNS для настройки DNS в системном туннеле.",
                       "HAPP routing doesn't apply to JSON configurations. Only the profile's geo files and Tunnel DNS (the system tunnel's DNS) are used.")
              + (page.json ? Theme.tr(" Поэтому все опции заблокированы для редактирования.", " So every option here is locked.") : "")
    }

    SectionLabel {
        visible: (page.owner.profiles || []).length > 0
        text: Theme.tr("Выбор правила", "Choose a profile")
    }
    Group {
        visible: (page.owner.profiles || []).length > 0
        Repeater {
            model: page.owner.profiles || []
            Column {
                id: entry
                required property var modelData
                required property int index
                width: parent ? parent.width : 0
                RowDivider { visible: entry.index > 0 }
                RoutingProfileRow {
                    radio: true
                    title: entry.modelData.name
                    selected: entry.modelData.selected
                    selectable: !page.json && !entry.modelData.notAvailable
                    downloading: entry.modelData.downloading
                    failed: entry.modelData.error
                    deletable: !page.json && !entry.modelData.downloading
                    onSelectRequested: App.selectRoutingProfile(page.ownerId, entry.modelData.name)
                    onOpenRequested: page.navigate(Routing.route("routingProfile", ["owner", page.ownerId, entry.modelData.name]))
                    onDeleteRequested: App.deleteRoutingProfile(page.ownerId, entry.modelData.name)
                }
            }
        }
    }
}
