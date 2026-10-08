import QtQuick
import QtQuick.Shapes
import LimCore
import "../Palette.js" as Palette

// A promo card's round badge, as on Android (ui/PromoBadge.kt): the service's logo
// (resources/promo, from the official logos: Telegram, Instagram, WhatsApp, VK, YouTube), a globe
// in the accent for other sites; [colors] from promo.json go under the logo's white mark.
Item {
    id: badge
    // telegram, instagram, whatsapp, vk, youtube or globe.
    property string mark: "globe"
    property var colors: []
    readonly property bool brand: mark !== "globe"
    readonly property var fill: colors.length > 0 ? colors
        : Theme.accentGradient ? [String(Theme.primary), String(Theme.tertiary)] : [String(Theme.primary), String(Theme.primary)]
    readonly property color ink: mark === "globe" && colors.length === 0 ? Theme.inkOnPrimary : "white"
    implicitWidth: 40
    implicitHeight: 40

    /** The background's colour [t] of the way along [fill]. */
    function colorAt(t) {
        const n = fill.length
        if (n === 1) return fill[0]
        const at = t * (n - 1), i = Math.min(n - 2, Math.floor(at))
        return Palette.lerp(String(fill[i]), String(fill[i + 1]), at - i)
    }

    /** The mark for a link, told by its host. */
    function markOf(url) {
        const m = String(url).match(/^[a-z]+:\/\/([^\/?#:]+)/i)
        const host = (m ? m[1] : "").toLowerCase().replace(/^www\./, "")
        const on = (domains) => domains.some(d => host === d || host.endsWith("." + d))
        if (on(["t.me", "telegram.me", "telegram.org", "telegram.dog"]) || String(url).startsWith("tg://")) return "telegram"
        if (on(["instagram.com", "instagr.am"])) return "instagram"
        if (on(["wa.me", "whatsapp.com"])) return "whatsapp"
        if (on(["vk.com", "vk.ru", "vk.me"])) return "vk"
        if (on(["youtube.com", "youtu.be"])) return "youtube"
        return "globe"
    }

    // The logo in the service's own colours.
    Image {
        anchors.fill: parent
        visible: badge.brand && badge.colors.length === 0
        source: visible ? "qrc:/qt/qml/LimCore/resources/promo/" + badge.mark + ".svg" : ""
        sourceSize: Qt.size(width * 2, height * 2)
        smooth: true
    }

    Rectangle {
        anchors.fill: parent
        visible: !badge.brand || badge.colors.length > 0
        radius: width / 2
        gradient: Gradient {
            // Five stops sampled along the colours, however many there are.
            GradientStop { position: 0; color: badge.colorAt(0) }
            GradientStop { position: 0.25; color: badge.colorAt(0.25) }
            GradientStop { position: 0.5; color: badge.colorAt(0.5) }
            GradientStop { position: 0.75; color: badge.colorAt(0.75) }
            GradientStop { position: 1; color: badge.colorAt(1) }
        }
    }

    // The white logo alone over the colours from promo.json.
    Image {
        anchors.fill: parent
        visible: badge.brand && badge.colors.length > 0
        source: visible ? "qrc:/qt/qml/LimCore/resources/promo/" + badge.mark + "_mark.svg" : ""
        sourceSize: Qt.size(width * 2, height * 2)
        smooth: true
    }

    // Lucide's globe for any other site, drawn in a 24 × 24 box 5 units in from each side.
    Shape {
        visible: !badge.brand
        readonly property real unit: badge.width / 24
        transformOrigin: Item.TopLeft
        x: 5 * unit
        y: 5 * unit
        width: 24
        height: 24
        scale: unit * 14 / 24
        preferredRendererType: Shape.CurveRenderer
        ShapePath {
            fillColor: "transparent"
            strokeColor: badge.ink
            strokeWidth: 2
            capStyle: ShapePath.RoundCap
            joinStyle: ShapePath.RoundJoin
            PathSvg { path: "M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0zM12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20M2 12h20" }
        }
    }
}
