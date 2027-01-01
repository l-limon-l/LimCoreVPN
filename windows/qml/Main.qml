import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Window
import LimCore
import "Routing.js" as Routing

// The main window, laid out as Happ's: the rail on the left, the chosen section beside it;
// the add window, the server editor and toasts float above.
ApplicationWindow {
    id: window
    width: 1120
    height: 740
    minimumWidth: 900
    minimumHeight: 600
    visible: !startHidden
    title: "LimCore"
    // The title bar is the app's own (TitleBar, WindowChrome), unless the system's is chosen.
    flags: Chrome.systemFrame ? Qt.Window : Qt.Window | Qt.FramelessWindowHint
    color: Theme.window
    background: Rectangle {
        color: Theme.window
        BackgroundFill {
            visible: Theme.backgroundGradient
            base: Theme.window
        }
    }
    font.family: Theme.font

    readonly property var sections: ["servers", "settings", "statistics", "about"]
    property string section: "servers"
    // Under the app's own title strip, or a panel gap below the system's caption.
    readonly property real topInset: Chrome.systemFrame ? Theme.panelGap : Chrome.titleHeight / Theme.uiScale
    property string settingsRoute: "main"
    property int direction: 1
    // The full-window paste card greets only the very first launch.
    property bool onboarding: !App.settings.desktop_onboarded && !App.hasData

    function go(next) {
        if (next === section) {
            if (next === "settings") settingsRoute = "main"
            return
        }
        direction = sections.indexOf(next) > sections.indexOf(section) ? 1 : -1
        section = next
    }
    function openSettings(route) {
        go("settings")
        settingsRoute = route
    }
    function showWindow() {
        if (window.visibility === Window.Minimized) window.showNormal()
        else window.show()
        window.raise()
        window.requestActivate()
    }

    Component.onCompleted: {
        if (onboarding) App.settings.desktop_onboarded = true
        App.setDarkTitleBar(window, Theme.dark)
        // Steam's Game Mode shows one window on the whole screen.
        if (App.gameMode) window.showFullScreen()
    }
    // Game Mode has no keyboard but Steam's: it comes up for a field that takes the focus.
    onActiveFocusItemChanged: {
        const item = activeFocusItem
        if (App.gameMode && item && item.cursorPosition !== undefined && !item.readOnly && item.visible) App.showKeyboard()
        // Advancing with Tab can reach a control outside the clipped portion
        // of a page or dialog. Reveal it in each enclosing scrolling viewport.
        if (!item || !item.visible) return
        for (let parent = item.parent; parent; parent = parent.parent) {
            if (!(parent instanceof Flickable) || parent.contentHeight <= parent.height || parent.moving) continue
            const top = item.mapToItem(parent, 0, 0).y
            const bottom = top + item.height
            const delta = top < 0 ? top - 8 : bottom > parent.height ? bottom - parent.height + 8 : 0
            if (delta) parent.contentY = Math.max(parent.originY, Math.min(parent.originY + parent.contentHeight - parent.height, parent.contentY + delta))
        }
    }
    Connections {
        target: Theme
        function onDarkChanged() { App.setDarkTitleBar(window, Theme.dark) }
    }
    // The system theme can change while the app runs.
    onActiveChanged: if (active) {
        Theme.systemDark = App.systemDark()
        Theme.systemAccent = App.systemAccent()
    }

    Connections {
        target: App
        function onShowRequested() { window.showWindow() }
        function onShowServersRequested() {
            window.go("servers")
            window.showWindow()
        }
    }
    // The edit menu of text fields, in whichever window the field is.
    Component { id: textEditMenu; TextEditMenu {} }
    Connections {
        target: TextMenu
        function onRequested(item, x, y) {
            const menu = textEditMenu.createObject(item, { parent: item, target: item, x: x, y: y })
            menu.open()
        }
    }
    Connections {
        target: Tray
        function onMenuRequested(at) { trayMenu.openAt(at) }
    }
    Binding {
        target: Tray
        property: "tooltip"
        value: App.connection.state === 2 /* Connected */ ? "LimCore — " + App.connection.profileName : "LimCore"
    }
    Binding { target: Tray; property: "memeFace"; value: Theme.memes && App.settings.meme_tile_face }
    // The tray's shield turns green while connected.
    Binding {
        target: Tray
        property: "connected"
        value: App.connection.state === 2 /* Connected */
    }

    onClosing: (close) => {
        // Closing hides the window to the tray unless that's turned off. Game Mode has no
        // tray: LimCore quits there (the service keeps the tunnel).
        if (App.settings.desktop_close_to_tray && !App.gameMode) {
            close.accepted = false
            window.hide()
        } else {
            App.quit()
        }
    }

    Shortcut {
        enabled: !App.telemetryEnabled
        sequence: "Ctrl+R"
        onActivated: App.createReport()
    }

    // Keep layout coordinates logical while Qt continues to handle the system's display DPI.
    // Popups live in a separate overlay, so give it the same transform and logical bounds.
    Overlay.overlay.transform: Scale { xScale: Theme.uiScale; yScale: Theme.uiScale }
    Binding { target: window.Overlay.overlay; property: "width"; value: window.width / Theme.uiScale }
    Binding { target: window.Overlay.overlay; property: "height"; value: window.height / Theme.uiScale }
    // Qt resets the overlay to the physical window size when it is first shown or resized.
    // Keep its logical bounds in sync as well as its transform.
    Connections {
        id: overlayGeometry
        target: window.Overlay.overlay
        function onWidthChanged() {
            const wanted = window.width / Theme.uiScale
            if (Math.abs(target.width - wanted) > 0.01) target.width = wanted
        }
        function onHeightChanged() {
            const wanted = window.height / Theme.uiScale
            if (Math.abs(target.height - wanted) > 0.01) target.height = wanted
        }
    }

    Item {
        id: uiViewport
        objectName: "uiViewport"
        width: window.width / Theme.uiScale
        height: window.height / Theme.uiScale
        scale: Theme.uiScale
        transformOrigin: Item.TopLeft

    Item {
        id: appLayer
        anchors.fill: parent
        opacity: window.onboarding ? 0 : 1
        scale: window.onboarding ? 0.97 : 1
        visible: opacity > 0
        Behavior on opacity { NumberAnimation { duration: 420; easing.type: Easing.OutCubic } }
        Behavior on scale { NumberAnimation { duration: 520; easing.type: Easing.OutQuint } }

        // Panels on the window: the rail, then the section (the servers screen brings two).
        NavigationRail {
            id: rail
            x: Theme.panelGap
            anchors.top: parent.top
            anchors.topMargin: window.topInset
            anchors.bottom: parent.bottom
            anchors.bottomMargin: Theme.panelGap
            current: window.section
            onSelected: (s) => window.go(s)
            onAddClicked: addDialog.openAdd()
        }
        Item {
            id: content
            anchors.left: rail.right
            anchors.leftMargin: Theme.panelGap
            anchors.right: parent.right
            anchors.rightMargin: Theme.panelGap
            anchors.top: parent.top
            anchors.topMargin: window.topInset
            anchors.bottom: parent.bottom
            anchors.bottomMargin: Theme.panelGap
            clip: true

            // Switching sections follows the rail: going down it, the old page drifts up and fades
            // while the new one rises from below; going up, the other way round. Two slots take
            // turns, so the old page is still there to leave.
            readonly property var slots: [slotA, slotB]
            property int current: 0
            function componentFor(section) {
                switch (section) {
                case "settings": return settingsComponent
                case "statistics": return statisticsComponent
                case "about": return aboutComponent
                default: return serversComponent
                }
            }
            function show(section) {
                const leaving = slots[current]
                current = 1 - current
                const coming = slots[current]
                leaving.leave(window.direction)
                coming.enter(componentFor(section), section, window.direction)
            }
            Component.onCompleted: slotA.enter(componentFor(window.section), window.section, 0)
            Connections {
                target: window
                function onSectionChanged() { content.show(window.section) }
            }
            SectionSlot { id: slotA }
            SectionSlot { id: slotB }
        }
    }

    // One section page with its panel (the servers screen brings its own two).
    component SectionSlot: Item {
        id: slot
        property string section
        anchors.fill: parent
        visible: loader.status === Loader.Ready && opacity > 0
        transform: Translate { id: shift }

        function enter(page, next, direction) {
            leaving.stop()
            section = next
            loader.sourceComponent = page
            z = 1
            shift.y = Theme.reduceMotion ? 0 : 20 * direction
            opacity = direction === 0 || Theme.reduceMotion ? 1 : 0
            enabled = true
            if (direction !== 0 && !Theme.reduceMotion) entering.restart()
        }
        function leave(direction) {
            entering.stop()
            enabled = false
            z = 0
            if (Theme.reduceMotion) {
                opacity = 0
                loader.sourceComponent = undefined
                return
            }
            leaveDirection = direction
            leaving.restart()
        }
        property int leaveDirection: 1

        Rectangle {
            anchors.fill: parent
            visible: slot.section !== "servers"
            radius: Theme.panelRadius
            color: Theme.panelOnWindow
        }
        Loader {
            id: loader
            anchors.fill: parent
        }
        ParallelAnimation {
            id: entering
            NumberAnimation { target: slot; property: "opacity"; to: 1; duration: 260; easing.type: Easing.OutCubic }
            NumberAnimation { target: shift; property: "y"; to: 0; duration: Theme.pageIn; easing.type: Easing.OutQuint }
        }
        SequentialAnimation {
            id: leaving
            ParallelAnimation {
                NumberAnimation { target: slot; property: "opacity"; to: 0; duration: 180; easing.type: Easing.OutCubic }
                NumberAnimation { target: shift; property: "y"; to: -20 * slot.leaveDirection; duration: 240; easing.type: Easing.OutCubic }
            }
            ScriptAction { script: loader.sourceComponent = undefined }
        }
    }

    Component { id: serversComponent; ServersScreen { onAddClicked: addDialog.openAdd() } }
    Component {
        id: settingsComponent
        SettingsScreen {
            route: window.settingsRoute
            onNavigate: (r) => window.settingsRoute = r
            onLeave: (s) => window.go(s)
        }
    }
    Component { id: statisticsComponent; StatisticsScreen {} }
    Component { id: aboutComponent; AboutScreen {} }

    AddScreen {
        anchors.fill: parent
        objectName: "welcome"
        enabled: window.onboarding
        visible: opacity > 0
        opacity: window.onboarding ? 1 : 0
        scale: window.onboarding || Theme.reduceMotion ? 1 : 0.97
        Behavior on opacity { NumberAnimation { duration: 220 } }
        Behavior on scale { NumberAnimation { duration: 260; easing.type: Easing.InCubic } }
        onSubmitted: (text) => {
            App.importText(text)
            window.onboarding = false
        }
        onSkipped: window.onboarding = false
    }

    // A new version found on start: its changelog and Update / Later / Skip.
    UpdateDialog {}
    UpdateGateDialog {}
    // B4: a subscription link with reset-app=1. Cancel: nothing is added.
    ConfirmDialog {
        id: resetDemandDialog
        property var request: ({})
        title: Theme.tr("Подписка требует сброса", "The subscription asks for a reset")
        text: Theme.tr("Эта подписка требует полного сброса LimCore: все подписки, серверы, профили маршрутизации и настройки будут удалены, затем подписка добавится заново. Продолжить?",
                       "This subscription asks for a full reset of LimCore: all subscriptions, servers, routing profiles and settings will be deleted, then the subscription is added again. Continue?")
        confirmText: Theme.tr("Сбросить и добавить", "Reset and add")
        onConfirmed: App.resetAndAddSubscription(request.url, request.name, request.hideSettings, request.allowInsecure)
    }
    Connections {
        target: App
        function onSubscriptionResetRequested(url, name, hideSettings, allowInsecure) {
            resetDemandDialog.request = { url: url, name: name, hideSettings: hideSettings, allowInsecure: allowInsecure }
            resetDemandDialog.open()
        }
    }

    // zapret or GoodbyeDPI found on opening or connecting: unload them.
    ConflictDialog {}
    ClockDialog {}
    ServerDeadDialog {}
    PortBusyDialog {}
    ImportErrorDialog {}
    InterceptionDialog {}
    ShareQrDialog {
        id: shareQr
        Connections {
            target: App
            function onShareQrRequested(profileId, name) { shareQr.openFor(profileId, name) }
        }
    }
    CrashReportDialog {}
    CpuReportDialog {}

    AddConfigDialog {
        id: addDialog
        objectName: "addConfigDialog"
        onAddSubscription: (url, name, hide, insecure) => {
            window.go("servers")
            App.addSubscription(url, name, hide, insecure)
        }
        onAddConfig: (text) => {
            window.go("servers")
            App.importText(text)
        }
    }

    ServerEditorDialog { id: editor }
    RoutingDialogs {}
    SubscriptionOptionsDialog { id: subscriptionOptions }
    Connections {
        target: App
        function onEditRequested(profileId) { editor.openFor(profileId) }
        function onSubscriptionRequested(id, what) {
            if (what === "edit") addDialog.openEdit(id)
            else if (what === "routing") window.openSettings(Routing.route("routingOwner", [id === "manual" ? "0" : id]))
            else subscriptionOptions.openFor(id, what)
        }
        // A profile the user just created or imported: its editor, from its owner's page if that's open.
        function onRoutingOpened(ownerId, name) {
            const from = window.section === "settings" && window.settingsRoute.indexOf("routingOwner:") === 0 ? "owner" : "lib"
            window.openSettings(Routing.route("routingProfile", [from, ownerId, name]))
        }
    }

    Toast {
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 24
    }

    // Ctrl+wheel: the interface scale.
    ZoomOverlay {}

    // LIMCORE_GRAB: a picture of every screen, one after another.
    Timer {
        id: grabTour
        property var steps: [
            ["servers", "main"], ["settings", "main"], ["settings", "advanced"], ["settings", "inbounds"], ["settings", "subscriptions"],
            ["settings", "interface"], ["settings", "urlSchemes"], ["settings", "reset"],
            ["settings", "excludedRoutes"], ["settings", "ping"], ["settings", "perApp"], ["settings", "routing"], ["routing", "owner"], ["routing", "profile"], ["routing", "rules"], ["routing", "list"], ["routing", "tags"],
            ["statistics", "main"], ["about", "main"],
            ["settings", "colors"], ["mix", "main"], ["mix", "colors"],
            ["add", "main"], ["tray", "main"], ["light", "main"]
        ]
        property int step: -1
        property string theme0: ""
        running: grabDir.length > 0
        interval: 2500
        repeat: true
        onTriggered: {
            if (step >= 0) {
                const name = String(step).padStart(2, "0") + "-" + steps[step][0] + "-" + steps[step][1]
                App.grabWindow(window, grabDir + "/" + name + ".png")
            }
            step++
            if (step >= steps.length) {
                stop()
                if (theme0.length) App.settings.theme = theme0
                // App.quit is deliberately inert in test mode. End the
                // screenshot run after the final frame has been saved.
                Qt.callLater(Qt.quit)
                return
            }
            const [section, route] = steps[step]
            if (section === "add") { addDialog.openAdd(); return }
            if (section === "tray") {
                addDialog.close()
                const r = Tray.workArea(Qt.point(0, 0))
                trayMenu.openAt(Qt.point(r.x + r.width - 60, r.y + r.height + 20))
                // Where it landed against the work area, once its list has laid out.
                Qt.callLater(() => console.log("tray menu", trayMenu.x, trayMenu.y, trayMenu.width, trayMenu.height, "work area", r.x, r.y, r.width, r.height))
                return
            }
            // A two-colour mix with both gradients (the grab runs on a copy of the data).
            if (section === "mix") {
                App.settings.theme_colors = '{"dark":{"base":"TINTED","seed":-488170,"seed2":-1291108,"gradientAccent":true,"gradientBackground":true},"light":{"base":"TINTED","seed":-488170,"seed2":-1291108,"gradientAccent":true,"gradientBackground":true}}'
                window.go(route === "main" ? "servers" : "settings")
                window.settingsRoute = route
                return
            }
            // The routing pages with a profile of their own (the grab runs on a copy of the data).
            if (section === "routing") {
                if (route === "owner") {
                    App.createRoutingProfile("0", "Grab")
                    App.saveRoutingRules("0", "Grab", "proxy", "geosite:youtube\ngeosite:telegram\ngeoip:telegram")
                    App.saveRoutingRules("0", "Grab", "direct", "geosite:category-ru\ngeoip:ru\n10.0.0.0/8")
                    window.openSettings(Routing.route("routingOwner", ["0"]))
                }
                else if (route === "profile") window.openSettings(Routing.route("routingProfile", ["owner", "0", "Grab"]))
                else if (route === "rules") window.openSettings(Routing.route("routingRules", ["owner", "0", "Grab"]))
                else if (route === "list") window.openSettings(Routing.route("routingList", ["owner", "0", "Grab", "direct"]))
                else window.openSettings(Routing.route("routingTags", ["owner", "0", "Grab", "direct", "geosite"]))
                return
            }
            if (section === "light") { addDialog.close(); theme0 = App.settings.theme; App.settings.theme = Theme.dark ? "LIGHT" : "DARK"; window.go("servers"); return }
            window.go(section)
            window.settingsRoute = route
        }
    }

    } // uiViewport

    // Above everything in the window, the onboarding card included.
    TitleBar {
        visible: !Chrome.systemFrame
        anchors.left: parent.left
        anchors.right: parent.right
        z: 100
    }

    TrayMenu {
        id: trayMenu
        objectName: "trayMenu"
        onOpenApp: window.showWindow()
    }

    // Linux: the window has no frame of its own to resize by (Windows keeps it, WindowChrome);
    // its edges hand resizing to the window manager.
    Repeater {
        model: Qt.platform.os !== "windows" && !App.gameMode && !Chrome.systemFrame ? [
            { edges: Qt.LeftEdge, x: 0, y: 8, w: 6, h: -16, cursor: Qt.SizeHorCursor },
            { edges: Qt.RightEdge, x: -6, y: 8, w: 6, h: -16, cursor: Qt.SizeHorCursor },
            { edges: Qt.BottomEdge, x: 8, y: -6, w: -16, h: 6, cursor: Qt.SizeVerCursor },
            { edges: Qt.TopEdge, x: 8, y: 0, w: -16, h: 4, cursor: Qt.SizeVerCursor },
            { edges: Qt.LeftEdge | Qt.TopEdge, x: 0, y: 0, w: 8, h: 8, cursor: Qt.SizeFDiagCursor },
            { edges: Qt.RightEdge | Qt.TopEdge, x: -8, y: 0, w: 8, h: 8, cursor: Qt.SizeBDiagCursor },
            { edges: Qt.LeftEdge | Qt.BottomEdge, x: 0, y: -8, w: 8, h: 8, cursor: Qt.SizeBDiagCursor },
            { edges: Qt.RightEdge | Qt.BottomEdge, x: -8, y: -8, w: 8, h: 8, cursor: Qt.SizeFDiagCursor }
        ] : []
        MouseArea {
            required property var modelData
            z: 200
            visible: window.visibility === Window.Windowed
            x: modelData.x < 0 ? window.width + modelData.x : modelData.x
            y: modelData.y < 0 ? window.height + modelData.y : modelData.y
            width: modelData.w <= 0 ? window.width + modelData.w : modelData.w
            height: modelData.h <= 0 ? window.height + modelData.h : modelData.h
            cursorShape: modelData.cursor
            acceptedButtons: Qt.LeftButton
            onPressed: window.startSystemResize(modelData.edges)
        }
    }
}
