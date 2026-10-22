import QtQuick
import LimCore

// A measured delay in a pill tinted by its quality ("—" when it failed), or with Settings → Ping →
// "Icon" just a dot in that colour, as on Android. value: ms or -1.
Rectangle {
    id: label
    property int value: -1
    readonly property bool failed: value < 0
    readonly property bool asIcon: App.settings.ping_result === "ICON"
    readonly property color tone: failed ? Theme.pingBad : value < 300 ? Theme.pingGood : value < 800 ? Theme.pingMedium : Theme.pingBad

    implicitWidth: asIcon ? 10 : text.implicitWidth + 12
    implicitHeight: asIcon ? 10 : text.implicitHeight + 4
    radius: asIcon ? 5 : 6
    color: asIcon ? tone : Theme.alpha(tone, 0.15)

    LText {
        id: text
        visible: !label.asIcon
        anchors.centerIn: parent
        text: label.failed ? "—" : label.value + " ms"
        font.family: Theme.mono
        font.pixelSize: 11
        color: label.failed ? label.tone : Theme.ink
    }
}
