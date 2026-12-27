import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Effects
import LimCore

// The server list in Happ's layout: one card per subscription, rows with flags; a search box,
// "ping all" and a menu above it.
Page {
    id: page
    title: Theme.tr("Серверы", "Servers")
    scroll: false
    signal addClicked()
    property bool connectionAbove: false
    signal showConnection()
    actions: IconButton {
        objectName: "compactBackToConnection"
        visible: page.connectionAbove
        icon: "ChevronUp"
        tooltip: Theme.tr("К подключению", "Back to connection")
        onClicked: page.showConnection()
    }

    readonly property bool anyPinging: App.anyPinging
    readonly property bool searching: App.servers.filter.trim().length > 0
    function clearSearch() {
        search.input.text = ""
        App.servers.filter = ""
        search.input.forceActiveFocus()
    }
    function togglePings() {
        if (anyPinging) App.cancelPings()
        else App.pingAll()
    }

    Row {
        id: tools
        visible: !App.servers.empty
        // Its last button lines up with the buttons inside the cards.
        width: parent.width - 8
        height: Theme.controlHeight
        spacing: 6

        Item {
            width: parent.width - pingAll.width - more.width - 12
            height: parent.height
            InlineField {
                id: search
                trailingInset: 34
                anchors.fill: parent
                placeholder: Theme.tr("Сервер, страна или адрес", "Server, country or address")
                input.objectName: "serverSearch"
                Keys.onEscapePressed: page.clearSearch()
                text: App.servers.filter
                onEdited: (v) => App.servers.filter = v
            }
            // The magnifier turns into a cross once something is typed.
            IconButton {
                anchors.right: parent.right
                anchors.rightMargin: 4
                anchors.verticalCenter: parent.verticalCenter
                width: 24; height: 24
                iconSize: 16
                icon: search.input.text.length === 0 ? "Search" : "X"
                enabled: search.input.text.length > 0
                tooltip: enabled ? Theme.tr("Очистить поиск", "Clear search") : ""
                onClicked: page.clearSearch()
            }
        }
        IconButton {
            id: pingAll
            tooltip: page.anyPinging ? Theme.tr("Остановить все проверки", "Stop all tests") : Theme.tr("Проверить все серверы", "Test all servers")
            onClicked: page.togglePings()
            PingIcon {
                anchors.centerIn: parent
                width: 22; height: 22
                icon: "Gauge"
                iconFraction: 0.82
                active: page.anyPinging
                color: Theme.inkMuted
            }
        }
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: moreMenu.toggle()
            AppMenu {
                id: moreMenu
                x: more.width - width
                // Happ's set: add a URL, ping everything, collapse all.
                MenuEntry {
                    text: Theme.tr("Добавить URL", "Add URL")
                    icon: "SquarePlus"
                    onTriggered: { moreMenu.close(); page.addClicked() }
                }
                MenuEntry {
                    text: Theme.tr("Вставить из буфера", "Paste from clipboard")
                    icon: "Clipboard"
                    onTriggered: { moreMenu.close(); App.importText(App.clipboardText().trim()) }
                }
                MenuEntry {
                    text: page.anyPinging ? Theme.tr("Остановить все проверки", "Stop all tests") : Theme.tr("Проверить все серверы", "Test all servers")
                    icon: page.anyPinging ? "X" : "Gauge"
                    onTriggered: { moreMenu.close(); page.togglePings() }
                }
                MenuDivider { visible: App.settings.subscriptions_collapse && !page.searching }
                MenuEntry {
                    visible: App.settings.subscriptions_collapse && !page.searching
                    text: App.servers.anyCollapsed ? Theme.tr("Развернуть все", "Expand all") : Theme.tr("Свернуть все", "Collapse all")
                    icon: "ChevronsDownUp"
                    onTriggered: { moreMenu.close(); App.servers.toggleAll() }
                }
            }
        }
    }
    Item { width: 1; height: 12 }
    // As wide as the subscription cards below it.
    PromoRow {
        id: promo
        width: parent.width
    }
    Item { width: 1; height: promo.visible ? 12 : 0 }
    GeoBanner {
        id: geoBanner
        width: parent.width
        onClicked: geoDownloads.open()
    }
    Item { width: 1; height: geoBanner.visible ? 12 : 0 }
    GeoDownloadsDialog { id: geoDownloads }

    Item {
        width: parent.width
        // Ends short of the panel's edge, so the cards scroll out above its rounded bottom.
        height: parent.height - (tools.visible ? tools.height : 0) - 12 - 14 - (promo.visible ? promo.height + 12 : 0) - (geoBanner.visible ? geoBanner.height + 12 : 0)

        // The list's edges are rounded like the cards, so a card scrolling out of view is
        // cut along a curve, not a straight line.
        Item {
            id: listClip
            anchors.fill: parent
            visible: !App.servers.empty
            clip: true
            layer.enabled: GraphicsInfo.api !== GraphicsInfo.Software
            layer.textureSize: Qt.size(Math.ceil(width * Theme.uiScale * Screen.devicePixelRatio), Math.ceil(height * Theme.uiScale * Screen.devicePixelRatio))
            layer.effect: MultiEffect {
                maskEnabled: true
                maskSource: listShape
                maskThresholdMin: 0.5
                maskSpreadAtMin: 1.0
            }
            Rectangle {
                id: listShape
                anchors.fill: parent
                visible: false
                layer.enabled: true
                radius: Theme.cardRadius
                color: "black"
            }

            ListView {
                id: listView
                anchors.fill: parent
                visible: !App.servers.empty
                model: App.servers
                clip: true
                // A rebuilt list (new data, a new order by delay) stays where the user scrolled it.
                property real keptY: 0
                property real beforeSearch: 0
                property string query: ""
                Connections {
                    target: App.servers
                    function onModelAboutToBeReset() {
                        const current = App.servers.filter.trim()
                        if (current === listView.query) listView.keptY = listView.contentY
                        else {
                            if (!listView.query) listView.beforeSearch = listView.contentY
                            listView.keptY = current ? 0 : listView.beforeSearch
                            listView.query = current
                        }
                    }
                    function onModelReset() { Qt.callLater(() => listView.contentY = Math.min(listView.keptY, Math.max(0, listView.contentHeight - listView.height))) }
                }
                boundsBehavior: Flickable.StopAtBounds
                SmoothWheel { flickable: listView }
                cacheBuffer: 600
                // Opening and closing a subscription is its rows' height (ServerRow): they arrive and
                // leave folded, so the list itself only moves what other changes displace.
                displaced: Transition {
                    NumberAnimation { property: "y"; duration: Theme.reduceMotion ? 0 : 220; easing.type: Easing.OutCubic }
                }
                // In the gutter at the panel's edge, beside the cards (outside listClip, which would cut it
                // off): a thin pill whenever the list runs past the window, wider and brighter under the
                // pointer or while dragged, over a faint track.
                ScrollBar.vertical: ScrollBar {
                    id: listBar
                    parent: listClip.parent
                    anchors.right: parent.right
                    anchors.rightMargin: -page.gutter + 3
                    anchors.top: parent.top
                    anchors.bottom: parent.bottom
                    width: 14
                    padding: 2
                    minimumSize: 0.08
                    policy: listView.contentHeight > listView.height + 1 ? ScrollBar.AlwaysOn : ScrollBar.AlwaysOff
                    readonly property bool lit: hovered || pressed
                    contentItem: Item {
                        implicitWidth: 10
                        Rectangle {
                            anchors.horizontalCenter: parent.horizontalCenter
                            width: listBar.lit ? 6 : 3
                            height: parent.height
                            radius: width / 2
                            color: Theme.alpha(Theme.ink, listBar.pressed ? 0.55 : listBar.hovered ? 0.4 : listView.moving ? 0.3 : 0.16)
                            Behavior on width { NumberAnimation { duration: 180; easing.type: Easing.OutCubic } }
                            Behavior on color { ColorAnimation { duration: 180 } }
                        }
                    }
                    background: Item {
                        Rectangle {
                            anchors.horizontalCenter: parent.horizontalCenter
                            width: 6
                            height: parent.height
                            radius: 3
                            color: Theme.alpha(Theme.ink, 0.06)
                            opacity: listBar.lit ? 1 : 0
                            Behavior on opacity { NumberAnimation { duration: 200 } }
                        }
                    }
                }
                delegate: Loader {
                    id: rowLoader
                    required property var model
                    required property int index
                    width: listView.width
                    // A header's card reaches down under its servers.
                    z: model.kind === "header" ? 0 : 1
                    sourceComponent: model.kind === "header" ? headerComponent : serverComponent

                    Component {
                        id: headerComponent
                        GroupHeader { entry: rowLoader.model }
                    }
                    Component {
                        id: serverComponent
                        ServerRow { entry: rowLoader.model }
                    }
                }
            }
        }

        Column {
            visible: !App.servers.empty && page.searching && listView.count === 0
            width: parent.width
            y: Math.max(0, (parent.height - height) / 3)
            spacing: 10
            LText {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                font.pixelSize: 16
                font.weight: Font.DemiBold
                text: Theme.tr("Серверы не найдены", "No servers found")
            }
            TextAction {
                anchors.horizontalCenter: parent.horizontalCenter
                text: Theme.tr("Очистить поиск", "Clear search")
                onClicked: page.clearSearch()
            }
        }

        // Keep adding a first server possible in a compact or zoomed window.
        Column {
            visible: App.servers.empty
            y: Math.max(0, (parent.height - height) / 2)
            width: Math.min(390, parent.width)
            anchors.horizontalCenter: parent.horizontalCenter
            spacing: 14
            LText {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                font.pixelSize: 19
                font.weight: Font.DemiBold
                text: Theme.tr("Добавьте первый сервер", "Add your first server")
            }
            LText {
                width: parent.width - 16
                anchors.horizontalCenter: parent.horizontalCenter
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                text: Theme.tr("Используйте ссылку на подписку, QR-код или файл конфигурации.",
                               "Use a subscription URL, QR code or configuration file.")
                color: Theme.inkMuted
            }
            Row {
                width: parent.width
                spacing: 10
                PrimaryButton {
                    width: (parent.width - parent.spacing) / 2
                    text: Theme.tr("Добавить", "Add")
                    icon: "Plus"
                    onClicked: page.addClicked()
                }
                SecondaryButton {
                    width: (parent.width - parent.spacing) / 2
                    text: Theme.tr("Из буфера", "Paste")
                    icon: "Clipboard"
                    onClicked: App.importText(App.clipboardText().trim())
                }
            }
            Row {
                anchors.horizontalCenter: parent.horizontalCenter
                spacing: 2
                LText {
                    anchors.verticalCenter: parent.verticalCenter
                    text: Theme.tr("Скопировать HWID", "Copy HWID")
                    color: Theme.inkMuted
                }
                CopyButton { text: App.device.hwid }
            }
        }
    }

    // A copy button whose icon turns into a tick for a moment after copying.
    component CopyButton: IconButton {
        property string text
        iconSize: 16
        tooltip: Theme.tr("Копировать", "Copy")
        icon: copied.running ? "Check" : "Copy"
        iconColor: copied.running ? Theme.pingGood : Theme.inkMuted
        onClicked: {
            App.copyText(text)
            copied.restart()
        }
        Timer { id: copied; interval: 1500 }
    }
}
