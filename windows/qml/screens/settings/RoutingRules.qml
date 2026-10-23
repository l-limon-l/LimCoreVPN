import QtQuick
import LimCore
import "../../Routing.js" as Routing

// «Редактировать правила» (spec 2.3): global proxy, the order of the rule lists, and the Proxy,
// Direct and Block lists.
Page {
    id: page
    property string from: "lib"
    property string ownerId
    property string profileName
    readonly property var info: { App.routingRevision; return App.routingProfileInfo(ownerId, profileName) }
    title: Theme.tr("Редактировать правила", "Edit rules")
    parentTitle: profileName
    signal navigate(string route)
    onParentClicked: navigate(Routing.route("routingProfile", [from, ownerId, profileName]))

    function set(key, value) {
        const error = App.setRoutingField(ownerId, profileName, key, value)
        if (error.length) App.showMessage(error)
    }
    function openList(outbound) { navigate(Routing.route("routingList", [from, ownerId, profileName, outbound])) }

    SectionLabel { text: Theme.tr("Настройки прокси", "Proxy settings") }
    Group {
        SwitchRow {
            title: Theme.tr("Глобальный прокси", "Global proxy")
            checked: page.info.globalProxy === true
            onToggled: (v) => page.set("globalProxy", v)
        }
    }
    Hint {
        text: Theme.tr("Если опция глобального прокси отключена, весь трафик будет обходить прокси, за исключением указанных вами настроек маршрутизации.",
                       "With global proxy off, all traffic bypasses the proxy except what your routing settings send through it.")
    }

    SectionLabel { text: Theme.tr("Порядок маршрутизации", "Routing order") }
    Group {
        DropdownRow {
            title: Theme.tr("Порядок правил", "Rule order")
            options: App.routeOrders()
            current: page.info.routeOrder
            labelOf: (v) => v ? Routing.orderLabel(v) : ""
            boxWidth: 240
            onPicked: (v) => page.set("routeOrder", v)
        }
    }

    SectionLabel { text: Theme.tr("Правила маршрутизации", "Routing rules") }
    Group {
        NavRow { title: "Proxy"; onClicked: page.openList("proxy") }
        RowDivider {}
        NavRow { title: "Direct"; onClicked: page.openList("direct") }
        RowDivider {}
        NavRow { title: "Block"; onClicked: page.openList("block") }
    }
}
