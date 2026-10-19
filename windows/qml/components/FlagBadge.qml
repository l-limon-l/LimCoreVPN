import QtQuick
import LimCore

// A country flag as a round badge, the way Happ shows servers (Windows fonts can't draw flag
// emoji, so they're SVGs from flag-icons); a globe when the name has no flag.
Item {
    id: badge
    property string code
    property int size: 22
    width: size
    height: size

    FlagIcon {
        id: flag
        textureSize: Qt.size(Math.ceil(width * Theme.uiScale), Math.ceil(height * Theme.uiScale))
        anchors.fill: parent
        code: badge.code
        visible: valid
    }
    Rectangle {
        visible: !flag.valid
        anchors.fill: parent
        radius: width / 2
        color: Theme.surfaceContainerHighest
        MorphIcon {
            anchors.centerIn: parent
            width: badge.size * 0.62
            height: width
            icon: "Globe"
            color: Theme.inkMuted
        }
    }
}
