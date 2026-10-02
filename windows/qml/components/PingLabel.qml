import QtQuick
import LimCore

// A measured delay in a pill tinted by its quality ("—" when it failed). value: ms or -1.
Rectangle {
    id: label
    property int value: -1
    readonly property bool failed: value < 0
    readonly property color tone: failed ? Theme.pingBad : value < 300 ? Theme.pingGood : value < 800 ? Theme.pingMedium : Theme.pingBad

    implicitWidth: text.implicitWidth + 12
    implicitHeight: text.implicitHeight + 4
    radius: 6
    color: Theme.alpha(tone, 0.15)

    LText {
        id: text
        anchors.centerIn: parent
        text: label.failed ? "—" : label.value + " ms"
        font.family: Theme.mono
        font.pixelSize: 11
        color: label.failed ? label.tone : Theme.ink
    }
}
