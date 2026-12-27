import QtQuick
import LimCore
import "../Routing.js" as Routing

// Settings pages, laid out as Happ's. Going deeper slides the page in from the right over a
// fading parent; coming back, the parent returns from the left.
Item {
    id: screen
    property string route: "main"
    signal navigate(string route)
    signal leave(string section)

    property bool forward: true
    property bool firstLoad: true
    property string lastRoute: "main"
    // Deeper pages: the routing pages (Routing.js routes) and excluded routes.
    readonly property string page: route.split(":")[0]
    readonly property string argument: route.indexOf(":") >= 0 ? route.substring(route.indexOf(":") + 1) : ""
    readonly property var parts: Routing.parts(argument)
    readonly property var depth: ({ main: 0, excludedRoutes: 2, routingOwner: 1, routingProfile: 2, routingRules: 3, routingList: 4, routingTags: 5 })
    function depthOf(p) { return depth[p] === undefined ? 1 : depth[p] }

    Loader {
        id: loader
        anchors.fill: parent
        sourceComponent: {
            switch (screen.page) {
            case "routingProfile": return routingProfilePage
            case "routingRules": return routingRulesPage
            case "routingList": return routingListPage
            case "routingTags": return routingTagsPage
            case "routingOwner": return routingOwnerPage
            case "excludedRoutes": return excludedRoutesPage
            case "interface": return interfacePage
            case "colors": return colorsPage
            case "routing": return routingPage
            case "perApp": return perAppPage
            case "inbounds": return inboundsPage
            case "presets": return presetsPage
            case "advanced": return advancedPage
            case "subscriptions": return subscriptionsPage
            case "meme": return memePage
            case "ping": return pingPage
            case "reset": return resetPage
            case "urlSchemes": return urlSchemesPage
            default: return mainPage
            }
        }
        transform: Translate { id: slide }
        // The direction is decided here, when the new page is in: a handler on route could run after
        // the loader had already switched and slid the way back in as if going deeper.
        onLoaded: {
            // The first page comes in with the section itself (Main.qml), not from the side.
            if (screen.firstLoad) {
                screen.firstLoad = false
                screen.lastRoute = screen.page
                return
            }
            screen.forward = screen.depthOf(screen.page) >= screen.depthOf(screen.lastRoute)
            screen.lastRoute = screen.page
            drill.restart()
        }
        ParallelAnimation {
            id: drill
            NumberAnimation { target: loader; property: "opacity"; from: 0; to: 1; duration: 260; easing.type: Easing.OutCubic }
            NumberAnimation { target: slide; property: "x"; from: Theme.reduceMotion ? 0 : (screen.forward ? 1 : -1) * Math.min(40, screen.width / 10); to: 0; duration: Theme.pageIn; easing.type: Easing.OutQuint }
        }
    }

    Component { id: mainPage; MainSettings { onNavigate: (r) => screen.navigate(r); onLeave: (s) => screen.leave(s) } }
    Component { id: colorsPage; ColorsSettings { onParentClicked: screen.navigate("main") } }
    Component { id: interfacePage; InterfaceSettings { onParentClicked: screen.navigate("main") } }
    Component { id: routingPage; RoutingSettings { onParentClicked: screen.navigate("main"); onNavigate: (r) => screen.navigate(r) } }
    Component {
        id: routingProfilePage
        RoutingProfileEditor { from: screen.parts[0] || "lib"; ownerId: screen.parts[1] || ""; profileName: screen.parts[2] || ""; onNavigate: (r) => screen.navigate(r) }
    }
    Component {
        id: routingRulesPage
        RoutingRules { from: screen.parts[0] || "lib"; ownerId: screen.parts[1] || ""; profileName: screen.parts[2] || ""; onNavigate: (r) => screen.navigate(r) }
    }
    Component {
        id: routingListPage
        RoutingListEditor {
            from: screen.parts[0] || "lib"; ownerId: screen.parts[1] || ""; profileName: screen.parts[2] || ""; outbound: screen.parts[3] || "proxy"
            onNavigate: (r) => screen.navigate(r)
        }
    }
    Component {
        id: routingTagsPage
        RoutingTagPicker {
            from: screen.parts[0] || "lib"; ownerId: screen.parts[1] || ""; profileName: screen.parts[2] || ""; outbound: screen.parts[3] || "proxy"
            kind: screen.parts[4] || "geosite"
            onNavigate: (r) => screen.navigate(r)
        }
    }
    Component { id: routingOwnerPage; RoutingOwnerPage { ownerId: screen.parts[0] || "0"; onNavigate: (r) => screen.navigate(r); onLeave: (s) => screen.leave(s) } }
    Component { id: excludedRoutesPage; ExcludedRoutes { onParentClicked: screen.navigate("advanced") } }
    Component { id: perAppPage; PerAppSettings { onParentClicked: screen.navigate("main") } }
    Component { id: inboundsPage; InboundsSettings { onParentClicked: screen.navigate("main") } }
    Component { id: presetsPage; ConnectionPresets { onParentClicked: screen.navigate("main") } }
    Component { id: advancedPage; AdvancedSettings { onParentClicked: screen.navigate("main"); onNavigate: (r) => screen.navigate(r) } }
    Component { id: subscriptionsPage; SubscriptionSettings { onParentClicked: screen.navigate("main") } }
    Component { id: memePage; MemeSettings { onParentClicked: screen.navigate("main") } }
    Component { id: pingPage; PingSettings { onParentClicked: screen.navigate("main") } }
    Component { id: resetPage; ResetSettings { onParentClicked: screen.navigate("main") } }
    Component { id: urlSchemesPage; UrlSchemesSettings { onParentClicked: screen.navigate("main") } }
}
