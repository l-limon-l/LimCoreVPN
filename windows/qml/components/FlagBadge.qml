import QtQuick
import QtQuick.Effects
import LimCore

// A country flag as a round badge, the way Happ shows servers (Windows fonts can't draw flag
// emoji, so they're SVGs from flag-icons); a globe when the name has no flag.
Item {
    id: badge
    property string code
    property int size: 22
    width: size
    height: size

    readonly property bool hasFlag: code.length === 2 && image.status !== Image.Error

    Image {
        id: image
        anchors.fill: parent
        visible: false
        source: badge.code.length === 2 ? "qrc:/qt/qml/LimCore/resources/flags/" + badge.code + ".svg" : ""
        sourceSize: Qt.size(badge.size * 2, badge.size * 2)
        smooth: true
        asynchronous: false
    }
    Rectangle {
        id: mask
        anchors.fill: parent
        radius: width / 2
        visible: false
        layer.enabled: true
    }
    MultiEffect {
        visible: badge.hasFlag
        anchors.fill: parent
        source: image
        maskEnabled: true
        maskSource: mask
        maskThresholdMin: 0.5
        maskSpreadAtMin: 1.0
    }
    Rectangle {
        visible: badge.hasFlag
        anchors.fill: parent
        radius: width / 2
        color: "transparent"
        border.width: 0.5
        border.color: Qt.rgba(0, 0, 0, 0.25)
    }
    Rectangle {
        visible: !badge.hasFlag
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
