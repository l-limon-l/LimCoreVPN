import QtQuick
import LimCore

Item {
    id: root
    property bool active: false
    property alias icon: orb.icon
    property alias iconFraction: orb.iconFraction
    property alias dots: orb.dots
    property alias dotScale: orb.dotScale
    property alias color: orb.color
    readonly property bool face: active && App.settings.meme_ping_face
    MorphIcon {
        id: orb
        anchors.fill: parent
        visible: !root.face
        active: root.active && !root.face
    }
    MemeSprite {
        anchors.fill: parent
        visible: root.face
    }
}
