import QtQuick
import LimCore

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
    // Deeper pages: routing profile editor (routingEdit:<id>) and excluded routes.
    readonly property string page: route.split(":")[0]
    readonly property string argument: route.indexOf(":") >= 0 ? route.substring(route.indexOf(":") + 1) : ""
    readonly property var depth: ({ main: 0, routingEdit: 2, excludedRoutes: 2 })
    function depthOf(p) { return depth[p] === undefined ? 1 : depth[p] }

    Loader {
        id: loader
        anchors.fill: parent
        sourceComponent: {
            switch (screen.page) {
            case "routingEdit": return routingEditPage
            case "excludedRoutes": return excludedRoutesPage
            case "interface": return interfacePage
            case "colors": return colorsPage
            case "routing": return routingPage
            case "perApp": return perAppPage
            case "inbounds": return inboundsPage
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
            NumberAnimation { target: slide; property: "x"; from: (screen.forward ? 1 : -1) * screen.width / 10; to: 0; duration: Theme.pageIn; easing.type: Easing.OutQuint }
        }
    }

    Component { id: mainPage; MainSettings { onNavigate: (r) => screen.navigate(r); onLeave: (s) => screen.leave(s) } }
    Component { id: colorsPage; ColorsSettings { onParentClicked: screen.navigate("main") } }
    Component { id: interfacePage; InterfaceSettings { onParentClicked: screen.navigate("main") } }
    Component { id: routingPage; RoutingSettings { onParentClicked: screen.navigate("main"); onEdit: (id) => screen.navigate("routingEdit:" + id) } }
    Component { id: routingEditPage; RoutingEditor { profileId: screen.argument; onParentClicked: screen.navigate("routing"); onDone: screen.navigate("routing") } }
    Component { id: excludedRoutesPage; ExcludedRoutes { onParentClicked: screen.navigate("advanced") } }
    Component { id: perAppPage; PerAppSettings { onParentClicked: screen.navigate("main") } }
    Component { id: inboundsPage; InboundsSettings { onParentClicked: screen.navigate("main") } }
    Component { id: advancedPage; AdvancedSettings { onParentClicked: screen.navigate("main"); onNavigate: (r) => screen.navigate(r) } }
    Component { id: subscriptionsPage; SubscriptionSettings { onParentClicked: screen.navigate("main") } }
    Component { id: memePage; MemeSettings { onParentClicked: screen.navigate("main") } }
    Component { id: pingPage; PingSettings { onParentClicked: screen.navigate("main") } }
    Component { id: resetPage; ResetSettings { onParentClicked: screen.navigate("main") } }
    Component { id: urlSchemesPage; UrlSchemesSettings { onParentClicked: screen.navigate("main") } }
}
