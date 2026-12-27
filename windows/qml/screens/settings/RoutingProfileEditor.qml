import QtQuick
import LimCore
import "../../Routing.js" as Routing

// A routing profile in Happ's layout (spec 2.2): its title, its own geoip/geosite files, the
// rules, domain settings and the remote / local DNS. Every change is saved at once. A JSON
// subscription's profile is the provider's: only its geo files and Tunnel DNS show, read-only.
Page {
    id: page
    property string from: "lib"
    property string ownerId
    property string profileName
    readonly property var info: { App.routingRevision; return App.routingProfileInfo(ownerId, profileName) }
    readonly property bool restricted: info.restricted === true
    title: profileName
    parentTitle: from === "owner" ? (info.ownerName || "") : Theme.tr("Правила маршрутизации", "Routing rules")
    signal navigate(string route)

    function set(key, value) {
        const error = App.setRoutingField(ownerId, profileName, key, value)
        if (error.length) App.showMessage(error)
        return error
    }
    function back() { navigate(from === "owner" ? Routing.route("routingOwner", [ownerId]) : "routing") }
    onParentClicked: back()

    actions: [
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.toggle()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Экспортировать профиль в буфер обмена", "Export the profile to the clipboard")
                    icon: "Link"
                    onTriggered: {
                        menu.close()
                        App.copyText(App.exportRoutingProfile(page.ownerId, page.profileName, true))
                        App.showMessage(Theme.tr("Скопировано в буфер обмена", "Copied to the clipboard"))
                    }
                }
                MenuEntry {
                    text: Theme.tr("Экспортировать в JSON", "Export as JSON")
                    icon: "Braces"
                    onTriggered: {
                        menu.close()
                        App.copyText(App.exportRoutingProfile(page.ownerId, page.profileName, false))
                        App.showMessage(Theme.tr("Скопировано в буфер обмена", "Copied to the clipboard"))
                    }
                }
            }
        }
    ]

    Item { width: 1; height: 8 }
    Group {
        NavRow { title: Theme.tr("Заголовок", "Title"); value: page.profileName; clickable: false }
    }
    // The geo files failed: a red strip until a download works.
    Unfold {
        shown: page.info.error === true && page.info.downloading !== true
        Item { width: 1; height: 10 }
        Rectangle {
            width: parent.width
            height: strip.implicitHeight + 20
            radius: Theme.cardRadius
            color: Theme.alpha(Theme.error, 0.14)
            MorphIcon {
                id: stripIcon
                x: 16
                anchors.verticalCenter: parent.verticalCenter
                width: 18; height: 18
                icon: "Info"
                color: Theme.error
            }
            LText {
                id: strip
                anchors.left: stripIcon.right
                anchors.leftMargin: 10
                anchors.right: parent.right
                anchors.rightMargin: 16
                anchors.verticalCenter: parent.verticalCenter
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                text: page.info.notAvailable
                    ? Theme.tr("Не удалось загрузить геобазы для этого профиля. Повторите загрузку.", "Couldn’t load the location data for this profile. Try downloading it again.")
                    : Theme.tr("Не удалось обновить геобазы. Прежние правила сохранены. Повторите загрузку.", "Couldn’t update the location data. The previous rules were kept. Try again.")
            }
        }
    }

    SectionLabel { text: "geoip" }
    GeoFileCard { kind: "geoip" }
    SectionLabel { text: "geosite" }
    GeoFileCard { kind: "geosite" }

    Column {
        width: parent.width
        visible: !page.restricted
        SectionLabel { text: Theme.tr("Пользовательские", "Custom") }
        Group {
            NavRow {
                title: Theme.tr("Редактировать правила", "Edit rules")
                onClicked: page.navigate(Routing.route("routingRules", [page.from, page.ownerId, page.profileName]))
            }
        }
        SectionLabel { text: Theme.tr("Настройки домена", "Domain settings") }
        Group {
            SwitchRow {
                title: Theme.tr("Включить Fake DNS", "Enable Fake DNS")
                checked: page.info.fakeDns === true
                onToggled: (v) => page.set("fakeDns", v)
            }
            RowDivider {}
            DropdownRow {
                title: Theme.tr("Стратегия доменов", "Domain strategy")
                options: App.domainStrategies()
                current: page.info.domainStrategy
                onPicked: (v) => page.set("domainStrategy", v)
            }
        }
    }

    // The remote DNS; a JSON subscription's profile names it Tunnel DNS (it feeds the TUN's DNS), read-only.
    SectionLabel { text: page.restricted ? "Tunnel DNS" : Theme.tr("Удалённый DNS", "Remote DNS") }
    DnsGroup { prefix: "remote" }
    Column {
        width: parent.width
        visible: !page.restricted
        SectionLabel { text: Theme.tr("Локальный DNS", "Local DNS") }
        DnsGroup { prefix: "domestic" }
        Item { width: 1; height: 16 }
        Group {
            SettingRow {
                title: Theme.tr("Удалить конфигурацию", "Delete the configuration")
                danger: true
                clickable: true
                onClicked: {
                    App.deleteRoutingProfile(page.ownerId, page.profileName)
                    page.back()
                }
            }
        }
    }

    // One geo file: its URL (edited in place), the last download and a refresh button.
    component GeoFileCard: Group {
        id: card
        property string kind
        readonly property string url: page.info[kind + "Url"] || ""
        readonly property real time: page.info[kind + "Time"] || 0
        property bool editing: false
        Rectangle {
            width: parent.width
            height: Math.max(64, texts.implicitHeight + 20)
            color: Theme.tile
            Column {
                id: texts
                anchors.left: parent.left
                anchors.leftMargin: 16
                anchors.right: refresh.left
                anchors.rightMargin: 8
                anchors.verticalCenter: parent.verticalCenter
                spacing: 4
                Item {
                    width: parent.width
                    height: card.editing ? Theme.controlHeight : urlText.implicitHeight
                    LText {
                        id: urlText
                        visible: !card.editing
                        width: parent.width
                        text: card.url.length ? card.url : Theme.tr("Встроенный файл LimCore", "LimCore's bundled file")
                        color: page.restricted ? Theme.inkMuted : Theme.ink
                        font.pixelSize: 13
                        MouseArea {
                            objectName: "geoUrl"
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: {
                                if (page.restricted) {
                                    App.showMessage(Theme.tr("Запрещено изменение геофайлов в JSON подписке, так как это может привести к конфликтам с геотэгами в роутинг секции json конфигурации",
                                                             "Geo files of a JSON subscription can't be changed: that could conflict with the geo tags in the JSON config's routing section"), 3000)
                                    return
                                }
                                field.text = card.url
                                card.editing = true
                                field.input.forceActiveFocus()
                            }
                        }
                    }
                    Row {
                        visible: card.editing
                        width: parent.width
                        spacing: 4
                        InlineField {
                            id: field
                            objectName: "geoUrlField"
                            width: parent.width - 2 * (Theme.iconButton + 4)
                            mono: true
                            onAccepted: save.clicked()
                        }
                        IconButton {
                            icon: "X"
                            tooltip: Theme.tr("Отмена", "Cancel")
                            onClicked: card.editing = false
                        }
                        IconButton {
                            id: save
                            icon: "Check"
                            tooltip: Theme.tr("Сохранить", "Save")
                            onClicked: {
                                if (page.set(card.kind + "Url", field.input.text).length === 0) card.editing = false
                            }
                        }
                    }
                }
                LText {
                    width: parent.width
                    font.pixelSize: 12
                    color: Theme.inkMuted
                    text: page.info.downloading === true
                          ? Theme.tr("Загрузка: ", "Downloading: ") + (page.info.progress || 0) + "%"
                          : Theme.tr("Последнее обновление: ", "Last updated: ") + (card.time > 0 ? Routing.fileState(card.time, page.info[card.kind + "Size"] || 0, Theme.ru) : Theme.tr("Никогда", "Never"))
                }
            }
            IconButton {
                id: refresh
                anchors.right: parent.right
                anchors.rightMargin: 8
                anchors.verticalCenter: parent.verticalCenter
                enabled: page.info.downloading !== true
                tooltip: Theme.tr("Обновить", "Update")
                onClicked: App.refreshRoutingGeo(page.ownerId, page.profileName)
                MorphIcon {
                    anchors.centerIn: parent
                    width: 17; height: 17
                    icon: page.info.downloading === true ? "LoaderCircle" : "Refresh"
                    color: Theme.inkMuted
                    RotationAnimation on rotation { running: page.info.downloading === true; loops: Animation.Infinite; from: 0; to: 360; duration: 900 }
                }
            }
        }
    }

    // A DNS server: its type, the DoH URL (folded away for DoU) and its IP.
    component DnsGroup: Group {
        id: dns
        property string prefix
        readonly property bool remote: prefix === "remote"
        readonly property bool doh: page.info[prefix + "DnsType"] === "DoH"
        DropdownRow {
            title: page.restricted ? "Tunnel DNS Type" : dns.remote ? Theme.tr("Тип удалённого DNS", "Remote DNS type") : Theme.tr("Тип локального DNS", "Local DNS type")
            enabled: !page.restricted
            options: ["DoH", "DoU"]
            current: page.info[dns.prefix + "DnsType"]
            onPicked: (v) => page.set(dns.prefix + "DnsType", v)
        }
        Unfold {
            shown: dns.doh
            RowDivider {}
            TextRow {
                title: page.restricted ? "Tunnel Domain" : "URL"
                enabled: !page.restricted
                fieldWidth: 320
                value: page.info[dns.prefix + "DnsDomain"] || ""
                placeholder: dns.remote ? "https://cloudflare-dns.com/dns-query" : "https://dns.google/dns-query"
                onEdited: (v) => page.set(dns.prefix + "DnsDomain", v)
            }
        }
        RowDivider {}
        TextRow {
            title: page.restricted ? "Tunnel IP" : "IP"
            enabled: !page.restricted
            fieldWidth: 180
            value: page.info[dns.prefix + "DnsIp"] || ""
            placeholder: dns.remote ? "1.1.1.1" : "8.8.8.8"
            onEdited: (v) => page.set(dns.prefix + "DnsIp", v)
        }
    }
}
