import QtQuick
import LimCore
import "../Format.js" as Format

// The top of a subscription's card, its servers following below, as in Happ: the arrow that
// collapses it, the title, when it was updated, update / ping / menu buttons, the traffic band
// and the provider's note.
Item {
    id: header
    required property var entry
    readonly property bool isSubscription: entry.isSubscription
    readonly property string groupId: entry.groupId
    readonly property bool refreshing: App.refreshing.indexOf(groupId) >= 0
    readonly property bool pinging: { App.pingRevision; return App.groupPinging(groupId) }
    readonly property bool hasBand: isSubscription && (entry.used > 0 || entry.total > 0 || entry.expire > 0 || entry.supportUrl.length > 0)
    // C13: the countdown to the subscription's end, refreshed each minute while it's shown.
    property real now: Date.now()
    readonly property string expiresIn: Format.expiresIn(entry.expire, now, Theme.ru)
    Timer {
        running: header.isSubscription && header.entry.expire > 0 && header.visible
        interval: 60000
        repeat: true
        onTriggered: header.now = Date.now()
    }

    width: parent ? parent.width : 0
    // The gap after the card is the last server's while it has servers (folded ones keep it),
    // so nothing opens up between the header and its servers as they unfold or fold.
    height: card.height + (entry.hasRows ? 1 : 16)

    // "Just updated": the refresh arrows become a tick for a moment.
    Connections {
        target: App
        function onSubscriptionUpdated(id) { if (id === header.groupId) updatedTick.restart() }
    }
    onRefreshingChanged: if (refreshing) updatedTick.stop()
    Timer { id: updatedTick; interval: 1500 }

    // The subscription's card: one rounded block from the header down past its servers (the
    // rows only draw their content on it while they move). Opening and closing, it stretches
    // and shrinks with them, its round bottom travelling along: the header and its rows all
    // size themselves from the group's one progress value (ServerListModel).
    Rectangle {
        width: parent.width
        height: card.height + header.entry.progress * header.entry.shown * 55
        radius: Theme.cardRadius
        color: Theme.tile
    }
    Item {
        id: card
        width: parent.width
        // Whole pixels, so the line under it stays crisp.
        height: Math.round(column.implicitHeight)
        clip: true

        Column {
            id: column
            width: parent.width

            Item {
                id: heading
                width: parent.width
                readonly property bool compact: width < 410 && header.isSubscription
                height: compact ? Math.max(chevron.height, titleLine.implicitHeight) + Math.max(buttons.height, updateLine.implicitHeight) + 14
                                : Math.max(52, titles.implicitHeight + 12)

                // Only the arrow collapses the group, as in Happ.
                IconButton {
                    id: chevron
                    visible: App.settings.subscriptions_collapse && !App.servers.filter.trim().length && header.entry.count > 0
                    x: 8
                    y: heading.compact ? 6 + Math.max(0, (titleLine.height - height) / 2) : (parent.height - height) / 2
                    iconSize: 16
                    icon: header.entry.folded ? "ChevronRight" : "ChevronDown"
                    tooltip: header.entry.folded ? Theme.tr("Развернуть", "Expand") : Theme.tr("Свернуть", "Collapse")
                    onClicked: App.servers.toggleGroup(header.groupId)
                }
                Column {
                    id: titles
                    anchors.left: parent.left
                    anchors.leftMargin: chevron.visible ? chevron.width + 12 : 16
                    anchors.right: parent.right
                    anchors.rightMargin: heading.compact ? 16 : buttons.width + 12
                    y: heading.compact ? 6 : (parent.height - height) / 2
                    spacing: 2
                    Row {
                        id: titleLine
                        width: parent.width
                        height: heading.compact ? Math.max(implicitHeight, chevron.height) : implicitHeight
                        spacing: 8
                        MorphIcon {
                            visible: header.entry.pinned
                            anchors.verticalCenter: parent.verticalCenter
                            width: 12; height: 12
                            icon: "Pin"
                            color: Theme.inkMuted
                        }
                        LText {
                            anchors.verticalCenter: parent.verticalCenter
                            width: Math.max(0, Math.min(implicitWidth, parent.width - countLabel.implicitWidth - (header.entry.pinned ? 28 : 8)))
                            maximumLineCount: 2
                            wrapMode: Text.Wrap
                            elide: Text.ElideRight
                            text: header.isSubscription ? header.entry.title : Theme.tr("Мои серверы", "My servers")
                            font.pixelSize: 15
                            font.weight: Font.DemiBold
                        }
                        LText {
                            id: countLabel
                            anchors.verticalCenter: parent.verticalCenter
                            text: header.entry.shown < header.entry.count ? header.entry.shown + "/" + header.entry.count : String(header.entry.count)
                            font.pixelSize: 12
                            color: Theme.inkMuted
                        }
                    }
                    LText {
                        id: updateLine
                        width: Math.max(0, parent.width - (heading.compact ? buttons.width : 0))
                        visible: header.isSubscription && header.entry.updatedAt > 0
                        verticalAlignment: Text.AlignVCenter
                        height: heading.compact ? Math.max(implicitHeight, buttons.height) : implicitHeight
                        text: visible ? Format.dateTime(header.entry.updatedAt)
                              + (header.entry.autoUpdateHours > 0
                                 ? (heading.compact ? "\n" : " · ") + Theme.tr("Интервал %1\u00a0ч", "Every %1\u00a0h").arg(header.entry.autoUpdateHours)
                                 : "") : ""
                        maximumLineCount: 2
                        wrapMode: Text.Wrap
                        font.pixelSize: 12
                        color: Theme.inkMuted
                    }
                }
                Row {
                    id: buttons
                    anchors.right: parent.right
                    anchors.rightMargin: 8
                    y: heading.compact ? parent.height - height - 6 : (parent.height - height) / 2

                    // Refresh arrows that turn into a spinning ring while downloading, then a tick.
                    IconButton {
                        visible: header.isSubscription
                        enabled: !header.refreshing
                        tooltip: Theme.tr("Обновить", "Update")
                        onClicked: App.refresh(header.groupId)
                        MorphIcon {
                            id: refreshIcon
                            anchors.centerIn: parent
                            width: 17; height: 17
                            icon: header.refreshing ? "LoaderCircle" : updatedTick.running ? "Check" : "Refresh"
                            // Updated: the tick is green, success in the traffic-light colours.
                            color: updatedTick.running ? Theme.pingGood : Theme.inkMuted
                            Behavior on color { ColorAnimation { duration: 200 } }
                            RotationAnimation on rotation {
                                running: header.refreshing && !Theme.reduceMotion
                                loops: Animation.Infinite
                                from: 0; to: 360
                                duration: 900
                            }
                            Behavior on rotation {
                                enabled: !header.refreshing
                                RotationAnimation { duration: 350; direction: RotationAnimation.Clockwise; easing.type: Easing.OutCubic }
                            }
                        }
                        Connections {
                            target: header
                            function onRefreshingChanged() { if (!header.refreshing) refreshIcon.rotation = 0 }
                        }
                    }
                    IconButton {
                        enabled: header.entry.count > 0
                        tooltip: header.pinging ? Theme.tr("Остановить проверку", "Stop test") : Theme.tr("Проверить пинг", "Test latency")
                        onClicked: header.pinging ? App.cancelPings(header.groupId) : App.pingGroup(header.groupId)
                        PingIcon {
                            anchors.centerIn: parent
                            width: 20; height: 20
                            icon: "Gauge"
                            iconFraction: 0.85
                            active: header.pinging
                            color: Theme.inkMuted
                        }
                    }
                    IconButton {
                        id: moreButton
                        icon: "MoreHorizontal"
                        tooltip: Theme.tr("Ещё", "More")
                        onClicked: menu.toggle()
                        AppMenu {
                            id: menu
                            x: moreButton.width - width
                            // Happ's order: update, ping, routing, settings, edit, pin, copy, delete.
                            MenuEntry {
                                visible: header.isSubscription
                                text: Theme.tr("Обновить", "Update")
                                icon: "Refresh"
                                onTriggered: { menu.close(); App.refresh(header.groupId) }
                            }
                            MenuEntry {
                                text: header.pinging ? Theme.tr("Остановить проверку", "Stop test") : Theme.tr("Проверить пинг", "Test latency")
                                icon: header.pinging ? "X" : "Gauge"
                                enabled: header.entry.count > 0
                                onTriggered: {
                                    menu.close()
                                    if (header.pinging) App.cancelPings(header.groupId)
                                    else App.pingGroup(header.groupId)
                                }
                            }
                            MenuEntry {
                                text: Theme.tr("Маршрутизация", "Routing")
                                icon: "Route"
                                onTriggered: { menu.close(); App.openSubscription(header.groupId, "routing") }
                            }
                            MenuEntry {
                                visible: header.isSubscription
                                text: Theme.tr("Настройки", "Settings")
                                icon: "Sliders"
                                onTriggered: { menu.close(); App.openSubscription(header.groupId, "settings") }
                            }
                            MenuEntry {
                                visible: header.isSubscription && App.settings.advanced_settings
                                text: Theme.tr("Устройство", "Device")
                                icon: "Monitor"
                                onTriggered: { menu.close(); subscriptionDevice.open() }
                            }
                            MenuEntry {
                                visible: header.isSubscription
                                text: Theme.tr("Редактировать", "Edit")
                                icon: "Pencil"
                                onTriggered: { menu.close(); App.openSubscription(header.groupId, "edit") }
                            }
                            MenuEntry {
                                visible: header.isSubscription
                                text: header.entry.pinned ? Theme.tr("Открепить", "Unpin") : Theme.tr("Закрепить", "Pin")
                                icon: header.entry.pinned ? "PinOff" : "Pin"
                                onTriggered: { menu.close(); App.togglePin(header.groupId) }
                            }
                            MenuEntry {
                                visible: header.isSubscription && !header.entry.urlHidden
                                text: Theme.tr("Копировать ссылку", "Copy URL")
                                icon: "Copy"
                                onTriggered: { menu.close(); App.copyText(App.subscriptionUrl(header.groupId)) }
                            }
                            MenuDivider {}
                            MenuEntry {
                                text: header.isSubscription ? Theme.tr("Удалить", "Delete") : Theme.tr("Удалить все", "Delete all")
                                icon: "Trash"
                                danger: true
                                onTriggered: { menu.close(); confirmDelete.open() }
                            }
                        }
                    }
                }
            }

            // Happ's band: used / total in an outlined bar, the expiry date and the support link.
            Rectangle {
                visible: header.hasBand
                width: parent.width
                height: 30
                color: "transparent"

                Rectangle {
                    id: bar
                    x: 12
                    anchors.verticalCenter: parent.verticalCenter
                    width: (parent.width - 44) * 0.53
                    height: 18
                    radius: 9
                    color: Theme.alpha(Theme.ink, 0.07)
                    clip: true
                    Rectangle {
                        x: 1; y: 1
                        height: parent.height - 2
                        radius: 8
                        width: header.entry.total > 0 ? Math.min(1, header.entry.used / header.entry.total) * (parent.width - 2) : 0
                        color: Theme.alpha(Theme.ink, 0.2)
                    }
                    LText {
                        anchors.centerIn: parent
                        text: Format.gb(header.entry.used) + " / " + (header.entry.total > 0 ? Format.gb(header.entry.total) : "∞")
                        font.pixelSize: 11
                    }
                }
                LText {
                    anchors.left: bar.right
                    anchors.right: support.left
                    anchors.verticalCenter: parent.verticalCenter
                    horizontalAlignment: Text.AlignHCenter
                    // C13: "Истекает через 5 дн."; the date itself in the hover tip.
                    text: header.entry.expire <= 0 ? ""
                          : header.expiresIn.length ? Theme.tr("Истекает ", "Expires ") + header.expiresIn
                          : Theme.tr("Истекла", "Expired")
                    font.pixelSize: 11
                    HoverHandler { id: expireHover }
                    Tip {
                        text: header.entry.expire > 0 ? Theme.tr("Истекает: ", "Expires: ") + Format.date(header.entry.expire) : ""
                        visible: text.length > 0 && expireHover.hovered
                    }
                }
                IconButton {
                    id: support
                    anchors.right: parent.right
                    // Centred under the header's buttons.
                    anchors.rightMargin: 12
                    anchors.verticalCenter: parent.verticalCenter
                    width: 24; height: 24
                    iconSize: 14
                    visible: header.entry.supportUrl.length > 0
                    icon: "Send"
                    iconColor: Theme.ink
                    tooltip: Theme.tr("Поддержка", "Support")
                    onClicked: App.openUrl(header.entry.supportUrl)
                }
            }
            // The expiry warning (Happ: "Your subscription expires in N days" + "Renew"), shown in the
            // last 4 days when the provider asks for it.
            Notice {
                readonly property real remaining: header.entry.expire * 1000 - header.now
                visible: header.isSubscription && header.entry.expireAlert && remaining < 4 * 86400000
                tone: Theme.pingBad
                text: remaining <= 0 ? Theme.tr("Срок действия подписки истёк.", "Your subscription has expired.")
                      : Theme.tr("Подписка истекает ", "Your subscription expires ") + header.expiresIn + (Theme.ru ? "" : ".")
                button: header.entry.renewUrl.length ? Theme.tr("Продлить", "Renew") : ""
                url: header.entry.renewUrl
            }
            // The provider's info block, in its colour.
            Notice {
                visible: header.isSubscription && header.entry.infoText.length > 0
                tone: header.entry.infoColor === "red" ? Theme.pingBad : header.entry.infoColor === "green" ? Theme.pingGood : Theme.primary
                text: header.entry.infoText
                button: header.entry.infoButtonUrl.length ? header.entry.infoButtonText : ""
                url: header.entry.infoButtonUrl
            }
            // The provider's note: its own darker band under the traffic one, as in Happ.
            Rectangle {
                visible: header.isSubscription && header.entry.announce.length > 0
                width: parent.width
                height: visible ? announce.implicitHeight + 8 : 0
                color: "transparent"
                LText {
                    id: announce
                    anchors.centerIn: parent
                    width: parent.width - 24
                    horizontalAlignment: Text.AlignHCenter
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    text: header.entry.announce
                    font.pixelSize: 11
                }
            }
            Item { width: 1; height: header.hasBand ? 6 : 0 }
        }
    }

    // The line between the header and its servers: it appears once they have fully unfolded
    // and goes as soon as they start folding.
    Rectangle {
        anchors.top: card.bottom
        x: 16
        width: parent.width - 32
        height: 1
        color: Qt.tint(Theme.tile, Theme.alpha(Theme.outlineVariant, 0.6))
        opacity: header.entry.hasRows && header.entry.settled ? 1 : 0
        Behavior on opacity { NumberAnimation { duration: 160 } }
    }

    component Notice: Item {
        id: notice
        property color tone
        property string text
        property string button
        property string url
        width: parent ? parent.width : 0
        height: visible ? Math.max(34, noticeText.implicitHeight + 14) : 0
        Rectangle {
            anchors.fill: parent
            anchors.leftMargin: 8
            anchors.rightMargin: 8
            anchors.topMargin: 3
            anchors.bottomMargin: 3
            radius: 8
            color: Theme.alpha(notice.tone, 0.14)
            LText {
                id: noticeText
                anchors.left: parent.left
                anchors.leftMargin: 12
                anchors.right: noticeButton.left
                anchors.rightMargin: 8
                anchors.verticalCenter: parent.verticalCenter
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                font.pixelSize: 12
                text: notice.text
            }
            TextAction {
                id: noticeButton
                visible: notice.button.length > 0
                width: visible ? implicitWidth : 0
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                text: notice.button
                onClicked: App.openUrl(notice.url)
            }
        }
    }

    // The subscription's own device data (advanced settings).
    DeviceDialog { id: subscriptionDevice; subscriptionId: header.groupId }
    ConfirmDialog {
        id: confirmDelete
        title: header.isSubscription ? Theme.tr("Удалить подписку?", "Delete subscription?")
                                     : Theme.tr("Удалить все свои серверы?", "Delete all your servers?")
        text: header.isSubscription ? header.entry.title
                                    : Theme.tr("Серверы, добавленные ссылкой, JSON или вручную. Подписки останутся.",
                                               "Servers added by link, JSON or by hand. Subscriptions stay.")
        onConfirmed: header.isSubscription ? App.deleteSubscription(header.groupId) : App.deleteManualServers()
    }
}
