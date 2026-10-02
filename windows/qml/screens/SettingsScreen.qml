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
    onRouteChanged: forward = route !== "main"

    Loader {
        id: loader
        anchors.fill: parent
        sourceComponent: {
            switch (screen.route) {
            case "interface": return interfacePage
            case "routing": return routingPage
            case "perApp": return perAppPage
            case "inbounds": return inboundsPage
            case "advanced": return advancedPage
            case "subscriptions": return subscriptionsPage
            case "ping": return pingPage
            case "reset": return resetPage
            case "urlSchemes": return urlSchemesPage
            default: return mainPage
            }
        }
        transform: Translate { id: slide }
        onLoaded: drill.restart()
        ParallelAnimation {
            id: drill
            NumberAnimation { target: loader; property: "opacity"; from: 0; to: 1; duration: 260; easing.type: Easing.OutCubic }
            NumberAnimation { target: slide; property: "x"; from: (screen.forward ? 1 : -1) * screen.width / 10; to: 0; duration: Theme.pageIn; easing.type: Easing.OutQuint }
        }
    }

    Component { id: mainPage; MainSettings { onNavigate: (r) => screen.navigate(r); onLeave: (s) => screen.leave(s) } }
    Component { id: interfacePage; InterfaceSettings { onParentClicked: screen.navigate("main") } }
    Component { id: routingPage; RoutingSettings { onParentClicked: screen.navigate("main") } }
    Component { id: perAppPage; PerAppSettings { onParentClicked: screen.navigate("main") } }
    Component { id: inboundsPage; InboundsSettings { onParentClicked: screen.navigate("main") } }
    Component { id: advancedPage; AdvancedSettings { onParentClicked: screen.navigate("main") } }
    Component { id: subscriptionsPage; SubscriptionSettings { onParentClicked: screen.navigate("main") } }
    Component { id: pingPage; PingSettings { onParentClicked: screen.navigate("main") } }
    Component { id: resetPage; ResetSettings { onParentClicked: screen.navigate("main") } }
    Component { id: urlSchemesPage; UrlSchemesSettings { onParentClicked: screen.navigate("main") } }
}
