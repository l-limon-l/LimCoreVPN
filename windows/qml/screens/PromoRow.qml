import QtQuick
import LimCore

// The promo cards above the servers (promo.json in LimCore-Promo, shared with Android): one card
// spans the list, several share it two at a time and scroll sideways (the wheel scrolls them too).
Flickable {
    id: row
    readonly property var cards: App.promo.cards
    readonly property real cardWidth: cards.length <= 1 ? width : Math.max(240, (width - strip.spacing) / 2)

    height: strip.implicitHeight
    visible: cards.length > 0
    contentWidth: strip.implicitWidth
    contentHeight: height
    flickableDirection: Flickable.HorizontalFlick
    clip: true
    boundsBehavior: Flickable.StopAtBounds

    /** The text in the app's language, else any, else English, else the first there is. */
    function textOf(map) {
        if (!map) return ""
        const language = Theme.ru ? "ru" : "en"
        if (map[language]) return map[language]
        if (map[""]) return map[""]
        if (map.en) return map.en
        for (const k in map) return map[k]
        return ""
    }
    function defaultTitle(mark) {
        switch (mark) {
        case "telegram": return Theme.tr("Подпишитесь на канал", "Subscribe to the channel")
        case "instagram": return Theme.tr("Подпишитесь в Instagram", "Follow on Instagram")
        case "whatsapp": return Theme.tr("Присоединяйтесь в WhatsApp", "Join on WhatsApp")
        case "vk": return Theme.tr("Вступайте в группу ВКонтакте", "Join on VK")
        case "youtube": return Theme.tr("Подпишитесь на YouTube-канал", "Subscribe on YouTube")
        default: return Theme.tr("Посетите сайт", "Visit the website")
        }
    }

    Row {
        id: strip
        spacing: 10
        Repeater {
            model: row.cards
            delegate: Rectangle {
                id: card
                required property var modelData
                readonly property string mark: modelData.mark || badge.markOf(modelData.url)
                width: row.cardWidth
                height: Math.max(64, copy.implicitHeight + 20)
                // Rounded like the subscription cards.
                radius: Theme.cardRadius
                color: mouse.containsMouse ? Theme.tileHover : Theme.tile
                Behavior on color { ColorAnimation { duration: 120 } }

                PromoBadge {
                    id: badge
                    x: 14
                    anchors.verticalCenter: parent.verticalCenter
                    width: 40; height: 40
                    visible: picture.status !== Image.Ready
                    mark: card.mark
                    colors: card.modelData.colors || []
                }
                Image {
                    id: picture
                    anchors.fill: badge
                    source: card.modelData.image || ""
                    sourceSize: Qt.size(80, 80)
                    fillMode: Image.PreserveAspectFit
                    asynchronous: true
                }
                Column {
                    id: copy
                    anchors.left: badge.right
                    anchors.leftMargin: 12
                    anchors.right: chevron.left
                    anchors.rightMargin: 8
                    anchors.verticalCenter: parent.verticalCenter
                    spacing: 2
                    LText {
                        width: parent.width
                        text: row.textOf(card.modelData.title) || row.defaultTitle(card.mark)
                        font.pixelSize: 14
                        font.weight: Font.DemiBold
                        elide: Text.ElideNone
                        wrapMode: Text.Wrap
                    }
                    LText {
                        width: parent.width
                        text: row.textOf(card.modelData.subtitle) || String(card.modelData.url).replace(/^https:\/\//, "").replace(/\/$/, "")
                        font.pixelSize: 12
                        color: Theme.inkMuted
                        elide: Text.ElideNone
                        wrapMode: Text.Wrap
                    }
                }
                MorphIcon {
                    id: chevron
                    anchors.right: parent.right
                    anchors.rightMargin: 14
                    anchors.verticalCenter: parent.verticalCenter
                    width: 18; height: 18
                    icon: "ChevronRight"
                    color: Theme.inkMuted
                }
                MouseArea {
                    id: mouse
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: Qt.openUrlExternally(card.modelData.url)
                }
            }
        }
    }
}
