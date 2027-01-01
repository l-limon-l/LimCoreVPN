import QtQuick
import QtQuick.Window
import LimCore

// The orb of a delay test, or the thinking emoji (Settings → Meme settings), which grows in as the
// icon fades and shrinks back, on the orb's own curve.
Item {
    id: root
    property bool active: false
    property string icon: ""
    property alias iconFraction: orb.iconFraction
    property alias dots: orb.dots
    property alias dotScale: orb.dotScale
    property alias color: orb.color
    readonly property bool face: !Theme.reduceMotion && Theme.memes && App.settings.meme_ping_face
    property real grown: active && face ? 1 : 0
    Behavior on grown { NumberAnimation { duration: root.active ? 650 : 550; easing.type: Easing.BezierSpline; easing.bezierCurve: [0.4, 0, 0.2, 1, 1, 1] } }
    readonly property real shown: grown * (2 - grown)
    MorphIcon {
        id: orb
        anchors.fill: parent
        opacity: 1 - root.shown
        visible: opacity > 0
        icon: root.active && Theme.reduceMotion ? "LoaderCircle" : root.icon
        active: root.active && root.visible && !!Window.window && Window.window.visibility !== Window.Hidden
                && Window.window.visibility !== Window.Minimized && !root.face && !Theme.reduceMotion
    }
    Loader {
        anchors.fill: parent
        active: root.shown > 0
        sourceComponent: MemeFace {
            opacity: root.shown
            scale: root.shown
        }
    }
}
