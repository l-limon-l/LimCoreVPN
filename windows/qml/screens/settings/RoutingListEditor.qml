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
    property string savedText: ""
    property var draftSource: null
    readonly property var destination: [ownerId, profileName, outbound]
    onDestinationChanged: if (loaded) loadTimer.restart()
    title: outboundTitle
    parentTitle: Theme.tr("Редактировать правила", "Edit rules")
    signal navigate(string route)

    function save() {
        if (!loaded) return
        saveTimer.stop()
        if (savedText === area.text) return
        App.saveRoutingRules(draftSource[0], draftSource[1], draftSource[2], area.text)
        savedText = area.text
    }
    onParentClicked: {
        save()
        navigate(Routing.route("routingRules", [from, ownerId, profileName]))
    }
    Timer {
        id: loadTimer
        interval: 0
        running: true
        onTriggered: {
            page.save()
            page.loaded = false
            page.draftSource = page.destination
            page.savedText = App.routingRules(page.ownerId, page.profileName, page.outbound)
            area.text = page.savedText
            page.loaded = true
        }
    }
    Component.onDestruction: save()
    Timer {
        id: saveTimer
        interval: 1000
        onTriggered: page.save()
    }

    function openTags(kind) {
        save()
        navigate(Routing.route("routingTags", [from, ownerId, profileName, outbound, kind]))
    }

    ConfirmDialog {
        id: replaceList
        objectName: "replaceRuleList"
        property bool clearList: true
        title: clearList ? Theme.tr("Очистить список правил?", "Clear this rule list?")
                         : Theme.tr("Восстановить исходные правила?", "Restore the original rules?")
        text: Theme.tr("Текущие правила в разделе «%1» будут заменены. Другие разделы сохранятся.",
                       "This replaces the current rules in %1. Other sections stay unchanged.").arg(page.outboundTitle)
        confirmText: clearList ? Theme.tr("Очистить", "Clear") : Theme.tr("Заменить", "Replace")
        onConfirmed: {
            if (!clearList && !App.hasRoutingDefaults(page.ownerId, page.profileName)) return
            area.text = clearList ? "" : App.routingDefaultRules(page.ownerId, page.profileName, page.outbound)
            page.save()
        }
    }

    SectionLabel {
        text: page.outboundTitle + Theme.tr(" URL или IP", " URL or IP")
        IconButton {
            id: more
            objectName: "rulesMore"
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.toggle()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Очистить", "Clear")
                    icon: "Trash"
                    enabled: area.text.length > 0
                    onTriggered: {
                        menu.close()
                        replaceList.clearList = true
                        replaceList.open()
                    }
                }
                MenuEntry {
                    text: Theme.tr("Добавить адреса локальной сети", "Add local network addresses")
                    icon: "Plus"
                    onTriggered: {
                        menu.close()
                        area.text = App.addLocalNetworks(area.text)
                        page.save()
                    }
                }
                MenuEntry {
                    // LimCore: back to the list as the profile was last imported.
                    text: Theme.tr("Установить правила по умолчанию", "Set default rules")
                    icon: "Refresh"
                    enabled: {
                        App.routingRevision
                        return App.hasRoutingDefaults(page.ownerId, page.profileName)
                            && area.text !== App.routingDefaultRules(page.ownerId, page.profileName, page.outbound)
                    }
                    onTriggered: {
                        menu.close()
                        replaceList.clearList = false
                        replaceList.open()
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
                placeholderText: Theme.tr("Примеры правил", "Example rules") + "\n\ngeosite:ru\ndomain:example.com\ngeoip:ru"
                placeholderTextColor: Theme.inkMuted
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
        }
    }
}
