import QtQuick
import LimCore

// A measured delay in a pill tinted by its quality ("Timeout" when it failed), or as just a dot in
// that colour (Settings → Ping → result, or the server's provider), as on Android. value: ms or -1.
Rectangle {
    id: label
    property int value: -1
    /** The server whose delay this is: its subscription's provider may ask for the dot. */
    property string profileId: ""
    readonly property bool failed: value < 0
    // Re-read when the setting or the servers (and so their subscriptions) change.
    readonly property bool asIcon: (App.settings.ping_result_user, App.dataRevision, App.pingAsIcon(profileId))
    // By availability (the user's choice or the provider's ping-color) any answer is green.
    readonly property bool byAvailability: (App.settings.ping_color_user, App.dataRevision, App.pingByAvailability(profileId))
    readonly property color tone: failed ? Theme.pingBad : byAvailability || value < 300 ? Theme.pingGood : value < 800 ? Theme.pingMedium : Theme.pingBad

    implicitWidth: asIcon ? 10 : text.implicitWidth + 12
    implicitHeight: asIcon ? 10 : text.implicitHeight + 4
    radius: asIcon ? 5 : 6
    color: asIcon ? (failed ? "transparent" : tone) : Theme.alpha(tone, 0.12)
    Accessible.role: Accessible.StaticText
    Accessible.name: text.text
    MorphIcon {
        visible: label.asIcon && label.failed
        anchors.centerIn: parent
        width: 14
        height: 14
        icon: "X"
        color: label.tone
    }

    LText {
        id: text
        visible: !label.asIcon
        anchors.centerIn: parent
        text: label.failed ? Theme.tr("Таймаут", "Timeout") : label.value + Theme.tr(" мс", " ms")
        font.family: Theme.mono
        font.pixelSize: 11
        color: label.failed ? label.tone : Theme.ink
    }
}
