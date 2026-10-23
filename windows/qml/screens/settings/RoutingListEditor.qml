import QtQuick
import QtQuick.Controls.Basic
import LimCore
import "../../Routing.js" as Routing

// One outbound's rules (spec 2.4): sites and IPs in one text, one per line (or comma-separated),
// saved a second after typing stops and when leaving; LimCore sorts each piece into the site or
// IP list. Below, the tags of the profile's own geo files.
Page {
    id: page
    property string from: "lib"
    property string ownerId
    property string profileName
    property string outbound: "proxy"
    readonly property string outboundTitle: outbound === "proxy" ? Theme.tr("Прокси", "Proxy") : outbound === "direct" ? "Direct" : "Block"
    property bool loaded: false
    property string reading: ""
    title: outboundTitle
    parentTitle: Theme.tr("Редактировать правила", "Edit rules")
    signal navigate(string route)

    function save() {
        if (!loaded) return
        saveTimer.stop()
        App.saveRoutingRules(ownerId, profileName, outbound, area.text)
    }
    onParentClicked: {
        save()
        navigate(Routing.route("routingRules", [from, ownerId, profileName]))
    }
    Component.onCompleted: {
        area.text = App.routingRules(ownerId, profileName, outbound)
        loaded = true
    }
    Component.onDestruction: save()
    Timer {
        id: saveTimer
        interval: 1000
        onTriggered: page.save()
    }

    function openTags(kind) {
        save()
        reading = kind
        // Read after the spinner has shown: a large geosite.dat takes a moment.
        Qt.callLater(() => {
            const result = App.routingTags(ownerId, profileName, kind)
            reading = ""
            if (result.error && result.error.length) return App.showMessage(result.error)
            navigate(Routing.route("routingTags", [from, ownerId, profileName, outbound, kind]))
        })
    }

    SectionLabel {
        text: page.outboundTitle + Theme.tr(" URL или IP", " URL or IP")
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.toggle()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Очистить", "Clear")
                    icon: "Trash"
                    onTriggered: {
                        menu.close()
                        area.text = ""
                        page.save()
                    }
                }
                MenuEntry {
                    text: Theme.tr("Добавить адреса локальной сети", "Add local network addresses")
                    icon: "Plus"
                    onTriggered: {
                        menu.close()
                        const lan = "10.0.0.0/8\n172.16.0.0/12\n192.168.0.0/16\n169.254.0.0/16\n224.0.0.0/4\n255.255.255.255"
                        area.text = area.text + (area.text.length && !area.text.endsWith("\n") ? "\n" : "") + lan
                        page.save()
                    }
                }
                MenuEntry {
                    // LimCore: back to the list as the profile was last imported.
                    text: Theme.tr("Установить правила по умолчанию", "Set default rules")
                    icon: "Refresh"
                    enabled: { App.routingRevision; return App.hasRoutingDefaults(page.ownerId, page.profileName) }
                    onTriggered: {
                        menu.close()
                        area.text = App.routingDefaultRules(page.ownerId, page.profileName, page.outbound)
                        page.save()
                    }
                }
            }
        }
    }
    Rectangle {
        width: parent.width
        height: 300
        radius: Theme.cardRadius
        color: Theme.tile
        border.color: area.activeFocus ? Theme.alpha(Theme.primary, 0.6) : "transparent"
        ScrollView {
            anchors.fill: parent
            anchors.margins: 8
            TextArea {
                id: area
                objectName: "rulesArea"
                wrapMode: TextArea.NoWrap
                color: Theme.ink
                selectionColor: Theme.alpha(Theme.primary, 0.35)
                selectByMouse: true
                font.family: Theme.mono
                font.pixelSize: 13
                background: null
                placeholderText: "# Available sections\n\ngeosite:ru\ngeosite:roscomnadzor\n\ngeoip:ru"
                placeholderTextColor: Theme.alpha(Theme.inkMuted, 0.7)
                onTextChanged: if (page.loaded && activeFocus) saveTimer.restart()
            }
        }
    }
    Item { width: 1; height: 12 }
    Group {
        TagsRow { kind: "geosite"; title: Theme.tr("Показывать теги в geosite", "Show tags in geosite") }
        RowDivider {}
        TagsRow { kind: "geoip"; title: Theme.tr("Показывать теги в geoip", "Show tags in geoip") }
    }

    component TagsRow: NavRow {
        id: tagsRow
        property string kind
        opens: false
        onClicked: page.openTags(kind)
        MorphIcon {
            anchors.verticalCenter: parent ? parent.verticalCenter : undefined
            width: 16; height: 16
            icon: "Info"
            color: Theme.inkMuted
            RotationAnimation on rotation { running: page.reading === tagsRow.kind; loops: Animation.Infinite; from: 0; to: 360; duration: 900 }
        }
    }
}
