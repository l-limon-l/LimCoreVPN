import QtQuick
import QtQuick.Shapes
import LimCore

// The promo cards above the servers (promo.json in LimCore-Promo, shared with Android): one card
// spans the list, several share it two at a time and scroll sideways (the wheel scrolls them too).
ListView {
    id: row
    readonly property var cards: App.promo.cards
    readonly property real cardWidth: cards.length <= 1 ? width : Math.max(240, (width - spacing) / 2)

    height: cards.length > 0 ? 64 : 0
    visible: cards.length > 0
    orientation: ListView.Horizontal
    spacing: 10
    clip: true
    boundsBehavior: Flickable.StopAtBounds
    model: cards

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

    delegate: Rectangle {
        id: card
        required property var modelData
        readonly property string mark: modelData.mark || badge.markOf(modelData.url)
        width: row.cardWidth
        height: row.height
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
        // The card's own picture, cut to a circle like the badge.
        Image {
            id: picture
            width: badge.width; height: badge.height
            source: card.modelData.image || ""
            sourceSize: Qt.size(80, 80)
            fillMode: Image.PreserveAspectCrop
            asynchronous: true
        }
        ShaderEffectSource {
            id: pictureTexture
            sourceItem: picture
            hideSource: true
            visible: false
        }
        Shape {
            anchors.fill: badge
            visible: picture.status === Image.Ready
            preferredRendererType: Shape.CurveRenderer
            ShapePath {
                strokeWidth: -1
                fillItem: pictureTexture
                PathAngleArc { centerX: badge.width / 2; centerY: badge.height / 2; radiusX: badge.width / 2; radiusY: badge.height / 2; startAngle: 0; sweepAngle: 360 }
            }
        }
        Column {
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
                elide: Text.ElideRight
            }
            LText {
                width: parent.width
                text: row.textOf(card.modelData.subtitle) || String(card.modelData.url).replace(/^https:\/\//, "").replace(/\/$/, "")
                font.pixelSize: 12
                color: Theme.inkMuted
                elide: Text.ElideRight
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
