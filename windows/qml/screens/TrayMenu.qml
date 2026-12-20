import QtQuick
import QtQuick.Window
import LimCore
import "../Format.js" as Format

// The tray menu: LimCore's own popup instead of the plain Windows one. First the state and the
// server, the subscriptions, then ping, open and exit; a subscription opens its servers with the
// mode and the connect button (for people with many subscriptions). It grows out of the corner
// nearest the tray and closes when it loses focus.
Window {
    id: menu
    signal openApp()
    // On X11 (and XWayland) the window manager leaves it alone: KWin placed a new window where it
    // liked (over the main window, its transient parent) whatever position was asked.
    flags: Qt.Tool | Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint | Qt.NoDropShadowWindowHint
        | (Qt.platform.pluginName === "xcb" ? Qt.X11BypassWindowManagerHint : 0)
    // Its own window, not a dialog of the main one (window managers put those over their parent).
    transientParent: null
    color: "transparent"
    width: 300 * Theme.uiScale
    height: 200

    readonly property var connection: App.connection
    readonly property bool locked: ["linux", "windows"].indexOf(Qt.platform.os) >= 0 && App.settings.kill_switch_active && state_ === 0
    readonly property int state_: connection.state
    readonly property bool connected: state_ === 2
    readonly property bool busy: state_ === 1 || state_ === 3
    readonly property string mode: App.settings.desktop_tunnel_mode
    readonly property bool usesTun: mode === "TUN" || mode === "MIXED"
    readonly property bool setsProxy: mode === "SYSTEM_PROXY" || mode === "MIXED"
    readonly property string providerName: App.settings.desktop_tun_provider === "SINGBOX" ? "Sing-box"
                                         : App.settings.desktop_tun_provider === "TUN2PROXY" ? "tun2proxy" : "Xray TUN"
    property var groups: []
    property var servers: []
    /** The subscription whose servers are shown; empty on the first level. */
    property string groupId
    property string groupTitle
    property real now: Date.now()

    function openGroup(id, title) {
        groupId = id
        groupTitle = title
        servers = App.serverEntries(id)
    }

    property point anchor
    /** The tray is in a panel at the top of the screen (GNOME, a top panel): the menu opens downwards. */
    property bool downwards: false
    // Above and to the left of the cursor (the tray is usually at the bottom right), always
    // inside the work area, so it never hangs over the taskbar or off the screen.
    // The window keeps one size while it's open and only the card inside changes: resizing a
    // translucent window shows a stale frame for a moment (the flicker on opening a subscription).
    // The card sits at its bottom; a click on the empty part above closes the menu.
    function place() {
        const area = Tray.workArea(anchor)
        const h = Math.min(640 * Theme.uiScale, area.height)
        const w = Math.min(300 * Theme.uiScale, area.width)
        downwards = anchor.y < area.y + area.height / 3
        const left = Math.max(area.x, Math.min(anchor.x - w + 8, area.x + area.width - w))
        const top = downwards ? Math.max(area.y, Math.min(anchor.y + 4, area.y + area.height - h))
                              : Math.max(area.y, Math.min(anchor.y - h - 4, area.y + area.height - h))
        Tray.setGeometry(menu, Qt.rect(left, top, w, h))
    }
    // Closing: the card is cleared first and the window hides a frame later, so the next opening
    // doesn't flash what was on screen when it closed.
    function dismiss() {
        if (!visible || hideLater.running) return
        appear.stop()
        card.opacity = 0
        hideLater.restart()
    }
    Timer { id: hideLater; interval: 40; onTriggered: menu.hide() }
    function openAt(at) {
        groups = App.serverGroups()
        groupId = ""
        servers = []
        anchor = at
        hideLater.stop()
        card.opacity = 0
        card.scale = 0.92
        place()
        show()
        raise()
        requestActivate()
        appear.restart()
        // KWin places a new window where it likes (the screen's middle) whatever was asked:
        // once it's shown, it's moved back over the tray.
        if (Qt.platform.os !== "windows") placeAgain.restart()
    }
    Timer { id: placeAgain; interval: 30; onTriggered: { menu.place(); if (++count < 4) restart(); else count = 0 } property int count: 0 }
    // Going into a subscription and back: the new page slides in from its side.
    onGroupIdChanged: {
        if (!visible) return
        const page = groupId.length ? groupPage : firstPage
        pageSlide.target = page
        pageFade.target = page
        pageSlide.from = groupId.length ? 28 : -28
        // Hidden before the first frame, or it shows for a moment in place and then jumps.
        page.opacity = 0
        page.x = pageSlide.from
        pageIn.restart()
    }
    ParallelAnimation {
        id: pageIn
        NumberAnimation { id: pageSlide; property: "x"; to: 0; duration: 260; easing.type: Easing.OutCubic }
        NumberAnimation { id: pageFade; property: "opacity"; from: 0; to: 1; duration: 200; easing.type: Easing.OutCubic }
    }
    onActiveChanged: if (!active) dismiss()

    ParallelAnimation {
        id: appear
        NumberAnimation { target: card; property: "opacity"; to: 1; duration: 140 }
        NumberAnimation { target: card; property: "scale"; to: 1; duration: 300; easing.type: Easing.OutBack; easing.overshoot: 1.05 }
    }
    Timer { running: menu.visible && menu.connected; repeat: true; interval: 1000; triggeredOnStart: true; onTriggered: menu.now = Date.now() }

    Connections {
        target: Theme
        function onUiScaleChanged() { if (menu.visible) menu.place() }
    }

    Item {
        width: menu.width / Theme.uiScale
        height: menu.height / Theme.uiScale
        scale: Theme.uiScale
        transformOrigin: Item.TopLeft

    MouseArea {
        anchors.fill: parent
        onClicked: menu.dismiss()
    }

    Rectangle {
        id: card
        x: 6
        // Sits at the bottom of the window (the menu grows up from the tray) and eases to its new
        // height; what doesn't fit yet is clipped.
        y: menu.downwards ? 6 : parent.height - height - 6
        width: parent.width - 12
        readonly property real wanted: column.implicitHeight + 20
        height: Math.min(wanted, parent.height - 12)
        clip: true
        Behavior on height {
            enabled: menu.visible
            NumberAnimation { duration: 240; easing.type: Easing.OutCubic }
        }
        radius: 12
        color: Qt.tint(Theme.surfaceContainerHigh, Theme.alpha(Theme.surfaceContainerLow, 0.5))
        border.color: Theme.outlineVariant
        transformOrigin: menu.downwards ? Item.TopRight : Item.BottomRight

        // At large scales the whole card can scroll, keeping its bottom actions reachable.
        Flickable {
            anchors.fill: parent
            contentWidth: width
            contentHeight: column.implicitHeight + 20
            interactive: contentHeight > height
            boundsBehavior: Flickable.StopAtBounds
            clip: true

        Column {
            id: column
            x: 10
            y: 10
            width: parent.width - 20
            spacing: 0

            // Status: a dot that turns green when connected, the time connected, the mode.
            Item {
                width: parent.width
                height: 28
                Rectangle {
                    id: dot
                    x: 6
                    anchors.verticalCenter: parent.verticalCenter
                    width: 8; height: 8; radius: 4
                    color: menu.connected ? Theme.pingGood : Theme.outline
                    Behavior on color { ColorAnimation { duration: 300 } }
                }
                LText {
                    anchors.left: dot.right
                    anchors.leftMargin: 8
                    anchors.right: modeLabel.left
                    anchors.verticalCenter: parent.verticalCenter
                    font.weight: Font.DemiBold
                    text: {
                        switch (menu.state_) {
                        case 2: return Theme.tr("Подключено", "Connected") + " · " + Format.duration(menu.now - menu.connection.since)
                        case 1: return Theme.tr("Подключение…", "Connecting…")
                        case 3: return Theme.tr("Отключение…", "Disconnecting…")
                        default: return menu.locked ? Theme.tr("Интернет заблокирован", "Internet blocked") : Theme.tr("Не подключено", "Not connected")
                        }
                    }
                }
                LText {
                    id: modeLabel
                    anchors.right: parent.right
                    anchors.rightMargin: 6
                    anchors.verticalCenter: parent.verticalCenter
                    font.pixelSize: 11
                    color: Theme.inkMuted
                    text: ({ TUN: "TUN - " + menu.providerName, MIXED: Theme.tr("Смешанный", "Mixed"), SYSTEM_PROXY: Theme.tr("Прокси", "Proxy") })[menu.mode]
                          || Theme.tr("Только локальный прокси", "Local proxy only")
                }
            }
            // The server in use; while disconnected, a prompt to pick one in a subscription below.
            Item {
                id: selRow
                readonly property bool inUse: (menu.connected || menu.busy) && App.selectedId.length > 0
                width: parent.width
                height: 32
                FlagBadge { id: selFlag; x: 6; visible: selRow.inUse; anchors.verticalCenter: parent.verticalCenter; code: App.selectedFlag; size: 20 }
                LText {
                    anchors.left: selRow.inUse ? selFlag.right : parent.left
                    anchors.leftMargin: selRow.inUse ? 10 : 6
                    anchors.right: selPing.left
                    anchors.rightMargin: 6
                    anchors.verticalCenter: parent.verticalCenter
                    text: selRow.inUse ? App.selectedName : Theme.tr("Выберите сервер", "Choose a server")
                    color: selRow.inUse ? Theme.ink : Theme.inkMuted
                }
                PingLabel {
                    id: selPing
                    profileId: App.selectedId
                    anchors.right: parent.right
                    anchors.verticalCenter: parent.verticalCenter
                    visible: selRow.inUse && (App.pingRevision, App.pingOf(App.selectedId)) !== undefined && (App.pingRevision, App.pingOf(App.selectedId)) !== -2
                    value: visible ? (App.pingRevision, App.pingOf(App.selectedId)) : -1
                }
            }
            // Connected: the same button as inside a subscription, right under the server, on the
            // first page only (inside a subscription that button is already there).
            Item {
                visible: menu.groupId.length === 0 && (menu.connected || menu.state_ === 3 || menu.locked)
                width: parent.width
                height: visible ? 44 : 0
                Rectangle {
                    anchors.fill: parent
                    anchors.topMargin: 4
                    radius: 8
                    color: Theme.surfaceContainerHighest
                    Row {
                        anchors.centerIn: parent
                        spacing: 8
                        MorphIcon {
                            anchors.verticalCenter: parent.verticalCenter
                            width: 22; height: 22
                            icon: "ShieldCheck"
                            iconFraction: 0.8
                            active: menu.busy
                            dots: 60
                            dotScale: 2.2
                            color: Theme.pingGood
                        }
                        LText {
                            anchors.verticalCenter: parent.verticalCenter
                            text: menu.locked ? Theme.tr("Снять блокировку", "Unblock") : Theme.tr("Отключить", "Disconnect")
                            font.pixelSize: 14
                        }
                    }
                    MouseArea {
                        anchors.fill: parent
                        enabled: !menu.busy
                        cursorShape: Qt.PointingHandCursor
                        onClicked: menu.locked ? menu.connection.disconnectNow() : menu.connection.toggle()
                    }
                }
            }
            // ---- First level: the subscriptions ----
            Column {
                id: firstPage
                width: parent.width
                visible: menu.groupId.length === 0
                LText {
                    visible: menu.groups.length > 0
                    leftPadding: 6
                    topPadding: 10
                    bottomPadding: 4
                    text: Theme.tr("Подписки", "Subscriptions")
                    font.pixelSize: 11
                    color: Theme.inkMuted
                }
                ListView {
                    id: groupList
                    width: parent.width
                    height: Math.min(menu.groups.length * 34, 238)
                    clip: true
                    boundsBehavior: Flickable.StopAtBounds
                    model: menu.groups
                    delegate: TrayRow {
                        required property var modelData
                        width: groupList.width
                        icon: "Layers"
                        text: modelData.title
                        trailingText: String(modelData.count)
                        opens: true
                        onClicked: menu.openGroup(modelData.id, modelData.title)
                    }
                }
            }

            // ---- A subscription: back, the mode, connect, its servers ----
            Column {
                id: groupPage
                width: parent.width
                visible: menu.groupId.length > 0
                TrayRow {
                    width: parent.width
                    icon: "ArrowLeft"
                    text: menu.groupTitle
                    bold: true
                    onClicked: { menu.groupId = ""; menu.servers = [] }
                }
                Item { width: 1; height: 6 }
                // Mode, as Happ's transport menu: the proxy and the TUN are switched independently.
                Rectangle {
                    width: parent.width
                    height: 36
                    radius: 8
                    color: Theme.surfaceContainerLow
                    Row {
                        anchors.fill: parent
                        anchors.margins: 3
                        spacing: 3
                        Repeater {
                            model: [[Theme.tr("Прокси", "Proxy"), "proxy"], [menu.providerName, "tun"]]
                            Rectangle {
                                required property var modelData
                                readonly property bool on: modelData[1] === "proxy" ? menu.setsProxy : menu.usesTun
                                width: (parent.width - 3) / 2
                                height: 30
                                radius: 6
                                color: on ? Theme.surfaceContainerHighest : "transparent"
                                Behavior on color { ColorAnimation { duration: 180 } }
                                LText {
                                    anchors.centerIn: parent
                                    text: parent.modelData[0]
                                    font.pixelSize: 12
                                    color: parent.on ? Theme.ink : Theme.inkMuted
                                }
                                MouseArea {
                                    anchors.fill: parent
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: parent.modelData[1] === "proxy" ? App.setTunnelMode(menu.usesTun, !menu.setsProxy)
                                                                              : App.setTunnelMode(!menu.usesTun, menu.setsProxy)
                                }
                            }
                        }
                    }
                }
                Item { width: 1; height: 8 }
                // The connect button: power ↔ shield, like the big one in the window.
                Rectangle {
                    width: parent.width
                    height: 40
                    radius: 8
                    color: menu.connected ? Theme.surfaceContainerHighest : Theme.primary
                    Row {
                        anchors.centerIn: parent
                        spacing: 8
                        MorphIcon {
                            anchors.verticalCenter: parent.verticalCenter
                            width: 22; height: 22
                            visible: !(menu.connected && Theme.memes && App.settings.meme_connected_face)
                            icon: menu.connected ? "ShieldCheck" : "Power"
                            iconFraction: 0.8
                            active: menu.busy
                            dots: 60
                            dotScale: 2.2
                            color: menu.connected ? Theme.pingGood : Theme.inkOnPrimary
                        }
                        MemeFace {
                            anchors.verticalCenter: parent.verticalCenter
                            width: 22; height: 22
                            cool: true
                            visible: menu.connected && Theme.memes && App.settings.meme_connected_face
                        }
                        LText {
                            anchors.verticalCenter: parent.verticalCenter
                            text: menu.connected || menu.busy ? Theme.tr("Отключить", "Disconnect") : Theme.tr("Подключить", "Connect")
                            font.pixelSize: 14
                            color: menu.connected ? Theme.ink : Theme.inkOnPrimary
                        }
                    }
                    MouseArea {
                        anchors.fill: parent
                        enabled: !menu.busy
                        cursorShape: Qt.PointingHandCursor
                        onClicked: menu.connection.toggle()
                    }
                }
                LText {
                    leftPadding: 6
                    topPadding: 10
                    bottomPadding: 4
                    text: Theme.tr("Серверы", "Servers")
                    font.pixelSize: 11
                    color: Theme.inkMuted
                }
                ListView {
                    id: serverList
                    width: parent.width
                    height: Math.min(menu.servers.length * 34, 238)
                    clip: true
                    boundsBehavior: Flickable.StopAtBounds
                    model: menu.servers
                    onModelChanged: {
                        const index = menu.servers.findIndex((s) => s.id === App.selectedId)
                        if (index > 2) positionViewAtIndex(index - 2, ListView.Beginning)
                    }
                    delegate: TrayRow {
                        required property var modelData
                        width: serverList.width
                        text: modelData.name
                        flag: modelData.flag
                        showFlag: true
                        chosen: modelData.id === App.selectedId
                        pingId: modelData.id
                        onClicked: App.select(modelData.id)
                    }
                }
            }
            Rectangle { width: parent.width; height: 17; color: "transparent"; Rectangle { anchors.centerIn: parent; width: parent.width; height: 1; color: Theme.outlineVariant } }
            TrayRow {
                width: parent.width
                icon: "Gauge"
                text: Theme.tr("Тест пинга", "Ping test")
                onClicked: menu.groupId.length ? App.pingGroup(menu.groupId) : App.pingAll()
            }
            TrayRow {
                width: parent.width
                icon: "Monitor"
                text: Theme.tr("Открыть LimCore", "Open LimCore")
                onClicked: { menu.dismiss(); menu.openApp() }
            }
            TrayRow { width: parent.width; icon: "X"; text: Theme.tr("Выход", "Exit"); danger: true; onClicked: App.quit() }
        }
        } // scrollable card content
    }

    } // scaled viewport

    component TrayRow: Rectangle {
        id: trayRow
        property string text
        property string icon
        property string flag
        property bool showFlag: false
        property bool chosen: false
        property bool danger: false
        property bool bold: false
        property bool opens: false
        property string trailingText
        property string pingId
        signal clicked()
        height: 34
        radius: 6
        // Hover follows the pointer at once: a fading trail lit up two or three rows at a time.
        color: chosen ? Theme.surfaceContainerHighest : rowMouse.containsMouse ? Theme.surfaceContainerHigh : "transparent"
        FlagBadge { id: rowFlag; visible: trayRow.showFlag; x: 8; anchors.verticalCenter: parent.verticalCenter; code: trayRow.flag; size: 18 }
        MorphIcon {
            id: rowIcon
            visible: !trayRow.showFlag
            x: 8
            anchors.verticalCenter: parent.verticalCenter
            width: 16; height: 16
            icon: trayRow.icon
            color: trayRow.danger ? Theme.error : Theme.inkMuted
        }
        LText {
            anchors.left: parent.left
            anchors.leftMargin: 36
            anchors.right: trailing.left
            anchors.rightMargin: 6
            anchors.verticalCenter: parent.verticalCenter
            text: trayRow.text
            font.weight: trayRow.bold ? Font.DemiBold : Font.Normal
            color: trayRow.danger ? Theme.error : Theme.ink
        }
        // A subscription's server count and the arrow into it.
        Row {
            id: trailing
            anchors.right: rowPing.left
            anchors.rightMargin: trayRow.opens ? 4 : 0
            anchors.verticalCenter: parent.verticalCenter
            spacing: 4
            LText { visible: trayRow.trailingText.length > 0; anchors.verticalCenter: parent.verticalCenter; text: trayRow.trailingText; font.pixelSize: 11; color: Theme.inkMuted }
            MorphIcon { visible: trayRow.opens; anchors.verticalCenter: parent.verticalCenter; width: 14; height: 14; icon: "ChevronRight"; color: Theme.inkMuted }
        }
        Item {
            id: rowPing
            anchors.right: parent.right
            anchors.rightMargin: 6
            anchors.verticalCenter: parent.verticalCenter
            readonly property bool measured: trayRow.pingId.length > 0 && (App.pingRevision, App.pingOf(trayRow.pingId)) !== undefined
            width: !measured ? 0 : pingPill.asIcon ? 18 : Math.max(18, Theme.pingSlot)
            height: 18
            PingIcon {
                anchors.centerIn: parent
                width: 18; height: 18
                dots: 48
                dotScale: 2.4
                active: rowPing.measured && (App.pingRevision, App.pingOf(trayRow.pingId)) === -2
                color: Theme.ink
            }
            PingLabel {
                id: pingPill
                profileId: trayRow.pingId
                anchors.centerIn: parent
                visible: rowPing.measured && (App.pingRevision, App.pingOf(trayRow.pingId)) !== -2
                value: visible ? (App.pingRevision, App.pingOf(trayRow.pingId)) : -1
            }
        }
        MouseArea {
            id: rowMouse
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            onClicked: trayRow.clicked()
        }
    }
}
