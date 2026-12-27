import QtQuick
import QtQuick.Window
import LimCore

// Happ's power button: a dark disc in rings, the outer ring breathing while connecting. The
// power symbol morphs into a shield with a tick once connected (as on Android); while
// connecting the orb turns in its place; waves spread from it while connected.
Item {
    id: button
    property int state_: 0
    readonly property bool connected: state_ === 2
    readonly property bool busy: state_ === 1 || state_ === 3
    // With the palette's accent gradient the connected button is filled with it, as on Android.
    readonly property bool accent: Theme.accentGradient
    readonly property color glow: accent ? Theme.primary : Theme.pingGood
    readonly property color ring: connected ? Theme.alpha(glow, 0.6) : Theme.outlineVariant
    signal clicked()
    activeFocusOnTab: !busy
    Accessible.role: Accessible.Button
    Accessible.name: busy ? (state_ === 1 ? Theme.tr("Подключение", "Connecting") : Theme.tr("Отключение", "Disconnecting"))
                          : connected ? Theme.tr("Отключиться", "Disconnect") : Theme.tr("Подключиться", "Connect")
    Accessible.onPressAction: if (!busy) clicked()
    Keys.onSpacePressed: (event) => { if (!busy && !event.isAutoRepeat) clicked() }
    Keys.onReturnPressed: (event) => { if (!busy && !event.isAutoRepeat) clicked() }
    Keys.onEnterPressed: (event) => { if (!busy && !event.isAutoRepeat) clicked() }
    readonly property bool animate: !Theme.reduceMotion && visible && windowState !== Window.Hidden && windowState !== Window.Minimized

    width: 260
    height: 260

    // Two waves, half a cycle apart, spreading from the button and fading out.
    // They move 23 px a second and never stop while connected: 30 steps a second look the same as
    // every frame of the display (each redraws the window), and none are needed out of sight.
    property real wave: 0
    readonly property int windowState: Window.window ? Window.window.visibility : Window.Windowed
    Timer {
        running: button.connected && button.animate
        repeat: true
        interval: 33
        onTriggered: button.wave = (Date.now() % 2600) / 2600
    }
    property real waves: connected && animate ? 1 : 0
    Behavior on waves { NumberAnimation { duration: 600 } }
    Repeater {
        model: 2
        Rectangle {
            required property int index
            readonly property real t: (button.wave + index * 0.5) % 1
            visible: button.waves > 0
            anchors.centerIn: parent
            width: 2 * (70 + (130 - 70) * t)
            height: width
            radius: width / 2
            color: "transparent"
            border.width: 1.5
            border.color: Theme.alpha(button.glow, (1 - t) * 0.35 * button.waves)
        }
    }

    Rectangle {
        anchors.centerIn: parent
        width: 230; height: 230
        radius: width / 2
        color: "transparent"
        border.width: 1
        border.color: button.ring
        Behavior on border.color { ColorAnimation { duration: 400 } }
        SequentialAnimation on scale {
            running: button.busy && button.animate
            loops: Animation.Infinite
            NumberAnimation { from: 0.96; to: 1.04; duration: 1400; easing.type: Easing.InOutSine }
            NumberAnimation { from: 1.04; to: 0.96; duration: 1400; easing.type: Easing.InOutSine }
        }
        Binding on scale { when: !button.busy || !button.animate; value: 1 }
    }
    Rectangle {
        anchors.centerIn: parent
        width: 186; height: 186
        radius: width / 2
        border.width: 1
        border.color: Theme.alpha(Theme.outlineVariant, 0.6)
        gradient: Gradient {
            orientation: Gradient.Vertical
            GradientStop { position: 0; color: Theme.surfaceContainerHighest }
            GradientStop { position: 1; color: Theme.surfaceContainerLow }
        }
    }
    Rectangle {
        id: disc
        anchors.centerIn: parent
        width: 140; height: 140
        radius: width / 2
        border.width: button.activeFocus ? 4 : 1.5
        border.color: button.activeFocus ? Theme.primary : button.connected ? button.ring : Theme.alpha(Theme.outline, 0.35)
        // Pressing sinks the button a little.
        scale: press.pressed && button.animate ? 0.96 : 1
        Behavior on scale { SpringAnimation { spring: 6; damping: 0.3; epsilon: 0.005 } }
        gradient: Gradient {
            orientation: Gradient.Vertical
            GradientStop { position: 0; color: Theme.surfaceContainerHigh }
            GradientStop { position: 1; color: Qt.tint(Theme.surfaceContainerHigh, Theme.alpha(Theme.surfaceContainerLow, 0.5)) }
        }

        Rectangle {
            anchors.fill: parent
            radius: width / 2
            // Diagonal, from the top left.
            rotation: 45
            visible: opacity > 0
            opacity: button.accent && button.connected ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 400 } }
            gradient: Gradient {
                orientation: Gradient.Horizontal
                GradientStop { position: 0; color: Theme.primary }
                GradientStop { position: 1; color: Theme.tertiary }
            }
        }
        MorphIcon {
            anchors.centerIn: parent
            width: 76; height: 76
            visible: !(button.connected && Theme.memes && App.settings.meme_connected_face)
            icon: button.connected ? "ShieldCheck" : "Power"
            iconFraction: 0.74
            active: button.busy && button.animate
            dots: 144
            dotScale: 1.4
            color: button.connected ? (button.accent ? Theme.inkOnPrimary : Theme.pingGood) : Theme.inkMuted
            Behavior on color { ColorAnimation { duration: 400 } }
        }
        MemeFace {
            anchors.centerIn: parent
            width: 76; height: 76
            cool: true
            visible: button.connected && Theme.memes && App.settings.meme_connected_face
        }
        MouseArea {
            id: press
            anchors.fill: parent
            enabled: !button.busy
            cursorShape: Qt.PointingHandCursor
            onClicked: button.clicked()
        }
    }
}
