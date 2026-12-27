import QtQuick
import QtQuick.Controls.Basic
import LimCore
import "../../Routing.js" as Routing

// The tags of the profile's own geosite.dat / geoip.dat (spec 2.5), under their first letters,
// filtered by the search. Tags the outbound's rules already name are green; a click adds a tag as
// a new line or takes it out of the rules wherever it is.
Page {
    id: page
    property string from: "lib"
    property string ownerId
    property string profileName
    property string outbound: "proxy"
    property string kind: "geosite"
    readonly property string prefix: kind + ":"
    property var tags: []
    property string errorText: ""
    property double request: 0
    property bool loading: true
    // The Settings loader can construct a page before all route arguments have changed.
    // Coalesce those changes, including two tag pages that reuse the same Loader item.
    readonly property var tagSource: [ownerId, profileName, kind]
    property bool initialized: false
    function reload() {
        if (!initialized) return
        loading = true
        request = 0
        tags = []
        filter = ""
        search.input.clear()
        errorText = ""
        readTimer.restart()
    }
    onTagSourceChanged: reload()
    Component.onCompleted: {
        initialized = true
        reload()
    }
    Timer {
        id: readTimer
        interval: 0
        onTriggered: page.request = App.requestRoutingTags(page.ownerId, page.profileName, page.kind)
    }
    Connections {
        target: App
        function onRoutingTagsReady(request, tags, error) {
            if (request !== page.request) return
            page.tags = tags
            page.errorText = error
            page.loading = false
        }
    }
    // The rules' pieces, lower-cased: what's present.
    readonly property var present: {
        App.routingRevision
        const set = {}
        for (const line of App.routingRules(ownerId, profileName, outbound).split("\n"))
            for (const piece of line.split(",")) set[piece.trim().toLowerCase()] = true
        return set
    }
    property string filter: ""
    // Rows and letter headers for the list.
    readonly property var rows: {
        const result = []
        const needle = filter.trim().toLowerCase()
        let letter = ""
        for (const tag of tags) {
            const text = prefix + tag
            if (needle.length && text.toLowerCase().indexOf(needle) < 0) continue
            const first = tag.charAt(0).toUpperCase()
            if (first !== letter) {
                letter = first
                result.push({ header: true, text: first })
            }
            result.push({ header: false, text: text })
        }
        return result
    }
    title: kind === "geoip" ? "Geoip" : "Geosite"
    parentTitle: outbound === "proxy" ? Theme.tr("Прокси", "Proxy") : outbound === "direct" ? "Direct" : "Block"
    scroll: false
    signal navigate(string route)
    onParentClicked: navigate(Routing.route("routingList", [from, ownerId, profileName, outbound]))

    InlineField {
        id: search
        objectName: "tagSearch"
        width: parent.width
        placeholder: Theme.tr("Введите текст для поиска", "Type to search")
        onEdited: (v) => page.filter = v
    }
    Item { width: 1; height: 12 }
    Rectangle {
        width: parent.width
        height: Math.max(0, parent.height - search.height - 12 - 14)
        radius: Theme.cardRadius
        color: Theme.tile
        clip: true
        LText {
            width: Math.max(0, parent.width - 32)
            anchors.centerIn: parent
            visible: !page.rows.length
            text: page.loading ? Theme.tr("Чтение тегов…", "Reading tags…")
                  : page.errorText || Theme.tr("Подходящих тегов нет", "No matching tags")
            horizontalAlignment: Text.AlignHCenter
            color: Theme.inkMuted
            wrapMode: Text.Wrap
            elide: Text.ElideNone
        }
        ListView {
            id: list
            anchors.fill: parent
            anchors.margins: 6
            model: page.rows
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar {}
            delegate: Item {
                id: entry
                required property var modelData
                readonly property bool chosen: !modelData.header && page.present[modelData.text.toLowerCase()] === true
                width: ListView.view.width
                height: modelData.header ? 34 : 40
                // A letter: a rounded bar with it in muted text.
                Rectangle {
                    visible: entry.modelData.header
                    anchors.fill: parent
                    anchors.topMargin: 4
                    anchors.bottomMargin: 4
                    radius: Theme.controlRadius
                    color: Theme.alpha(Theme.ink, 0.06)
                    LText {
                        x: 12
                        anchors.verticalCenter: parent.verticalCenter
                        text: entry.modelData.text
                        color: Theme.inkMuted
                        font.weight: Font.DemiBold
                    }
                }
                ActionControl {
                    objectName: "tagRow"
                    accessibleLabel: entry.modelData.text
                    Accessible.role: Accessible.CheckBox
                    Accessible.checkable: true
                    Accessible.checked: entry.chosen
                    enabled: !entry.modelData.header
                    onClicked: App.toggleRoutingTag(page.ownerId, page.profileName, page.outbound, entry.modelData.text)
                    property string tag: entry.modelData.text
                    property bool chosen: entry.chosen
                    visible: !entry.modelData.header
                    anchors.fill: parent
                    radius: Theme.controlRadius
                    color: mouse.containsMouse ? Theme.tileHover : "transparent"
                    LText {
                        x: 12
                        width: parent.width - 24
                        anchors.verticalCenter: parent.verticalCenter
                        text: entry.modelData.text
                        font.pixelSize: 14
                        font.weight: entry.chosen ? Font.Bold : Font.Normal
                        color: entry.chosen ? Theme.pingGood : Theme.ink
                    }
                    MouseArea {
                        id: mouse
                        anchors.fill: parent
                        hoverEnabled: true
                        enabled: !entry.modelData.header
                        cursorShape: Qt.PointingHandCursor
                        onClicked: parent.clicked()
                    }
                }
            }
        }
    }
}
