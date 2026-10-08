import QtQuick
import QtQuick.Shapes
import LimCore
import "../Palette.js" as Palette

// A promo card's round badge, as on Android (ui/PromoBadge.kt): the service's own colours with
// its white mark (Telegram, Instagram, WhatsApp, VK, YouTube), a globe in the accent for other
// sites; [colors] from promo.json replace the background. Marks are drawn in a 24 × 24 box.
Item {
    id: badge
    // telegram, instagram, whatsapp, vk, youtube or globe.
    property string mark: "globe"
    property var colors: []
    readonly property var fill: colors.length > 0 ? colors
        : mark === "telegram" ? ["#2AABEE", "#229ED9"]
        : mark === "instagram" ? ["#FEDA77", "#F58529", "#DD2A7B", "#8134AF", "#515BD4"]
        : mark === "whatsapp" ? ["#5FFC7B", "#28D146"]
        : mark === "vk" ? ["#0077FF", "#0077FF"]
        : mark === "youtube" ? ["#FF0033", "#E00000"]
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

    Rectangle {
        anchors.fill: parent
        radius: width / 2
        // Instagram's runs from the bottom left corner, the others from the top.
        rotation: badge.mark === "instagram" && badge.colors.length === 0 ? 45 : 0
        gradient: Gradient {
            orientation: badge.mark === "instagram" && badge.colors.length === 0 ? Gradient.Horizontal : Gradient.Vertical
            // Five stops sampled along the colours, however many there are.
            GradientStop { position: 0; color: badge.colorAt(0) }
            GradientStop { position: 0.25; color: badge.colorAt(0.25) }
            GradientStop { position: 0.5; color: badge.colorAt(0.5) }
            GradientStop { position: 0.75; color: badge.colorAt(0.75) }
            GradientStop { position: 1; color: badge.colorAt(1) }
        }
    }

    LText {
        visible: badge.mark === "vk"
        anchors.centerIn: parent
        text: "VK"
        font.pixelSize: Math.round(badge.width * 0.36)
        font.weight: Font.Black
        color: badge.ink
    }

    // One mark: a 24 × 24 drawing placed [inset] units in from each side (lines shrink with it).
    component Mark: Shape {
        property string name
        property real inset: 0
        readonly property real unit: badge.width / 24
        visible: badge.mark === name
        transformOrigin: Item.TopLeft
        x: inset * unit
        y: inset * unit
        width: 24
        height: 24
        scale: unit * (24 - 2 * inset) / 24
        preferredRendererType: Shape.CurveRenderer
    }

    // Telegram's paper plane, placed in the circle as in its logo.
    Mark {
        name: "telegram"
        ShapePath {
            fillColor: badge.ink
            strokeWidth: -1
            PathSvg { path: "M16.906 7.224c.1-.002.321.023.465.14a.506.506 0 0 1 .171.325c.016.093.036.306.02.472-.18 1.898-.962 6.502-1.36 8.627-.168.9-.499 1.201-.82 1.23-.696.065-1.225-.46-1.9-.902-1.056-.693-1.653-1.124-2.678-1.8-1.185-.78-.417-1.21.258-1.91.177-.184 3.247-2.977 3.307-3.23.007-.032.014-.15-.056-.212s-.174-.041-.249-.024c-.106.024-1.793 1.14-5.061 3.345-.48.33-.913.49-1.302.48-.428-.008-1.252-.241-1.865-.44-.752-.245-1.349-.374-1.297-.789.027-.216.325-.437.893-.663 3.498-1.524 5.83-2.529 6.998-3.014 3.332-1.386 4.025-1.627 4.476-1.635z" }
        }
    }
    // Instagram's camera: rounded square, lens and flash dot.
    Mark {
        name: "instagram"
        ShapePath {
            fillColor: "transparent"
            strokeColor: badge.ink
            strokeWidth: 1.8
            PathRectangle { x: 6; y: 6; width: 12; height: 12; radius: 3.6 }
        }
        ShapePath {
            fillColor: "transparent"
            strokeColor: badge.ink
            strokeWidth: 1.8
            PathAngleArc { centerX: 12; centerY: 12; radiusX: 2.9; radiusY: 2.9; startAngle: 0; sweepAngle: 360 }
        }
        ShapePath {
            fillColor: badge.ink
            strokeWidth: -1
            PathAngleArc { centerX: 15.4; centerY: 8.6; radiusX: 0.85; radiusY: 0.85; startAngle: 0; sweepAngle: 360 }
        }
    }
    // WhatsApp's speech bubble with a handset inside.
    Mark {
        name: "whatsapp"
        inset: 4.5
        ShapePath {
            fillColor: "transparent"
            strokeColor: badge.ink
            strokeWidth: 2
            capStyle: ShapePath.RoundCap
            joinStyle: ShapePath.RoundJoin
            PathSvg { path: "M7.9 20A9 9 0 1 0 4 16.1L2 22Z" }
        }
    }
    Mark {
        name: "whatsapp"
        inset: 4.5 + 6.6 * 15 / 24
        // Inset twice: the handset sits 6.6 units into the bubble's own box.
        scale: unit * (15 / 24) * (24 - 13.2) / 24
        ShapePath {
            fillColor: badge.ink
            strokeWidth: -1
            PathSvg { path: "M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7A2 2 0 0 1 22 16.92z" }
        }
    }
    // YouTube's play button: just the triangle, large (a white rectangle would hide the red).
    Mark {
        name: "youtube"
        ShapePath {
            fillColor: badge.ink
            strokeColor: badge.ink
            strokeWidth: 1.4
            joinStyle: ShapePath.RoundJoin
            startX: 9.6; startY: 7.8
            PathLine { x: 17; y: 12 }
            PathLine { x: 9.6; y: 16.2 }
            PathLine { x: 9.6; y: 7.8 }
        }
    }
    // Lucide's globe for any other site.
    Mark {
        name: "globe"
        inset: 5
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
