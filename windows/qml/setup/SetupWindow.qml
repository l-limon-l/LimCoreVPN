import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Shapes
import QtQuick.Window
import LimCore

// The installer (LimCore.exe --setup, src/app/Setup.cpp) in the app's look, plain dark or light
// as Windows is (no palette, no gradients): its rows, switches and buttons. Motion in the manner
// of Apple's: soft springs and long ease-outs, text that cross-fades instead of jumping, nothing appearing or vanishing at once.
// It takes over from the setup stub's stand-in window, which drew the logo and a filled bar at
// the same spots (kLogoTop, kBarTop… in setup/SetupStub.cpp): the bar fades, the rest arrives.
// Installing, the logo becomes the power button's disc with the orb inside and a ring that
// fills; done, the orb gathers into a tick and waves spread. Leaving, the window fades out once
// the started LimCore shows its own.
ApplicationWindow {
    id: window
    // /SILENT (an update from inside the app) only shows the progress: a compact window.
    readonly property bool compact: Setup.silent
    // Uninstall.exe opens the same window to remove LimCore (shorter: one option).
    readonly property bool removing: Setup.uninstalling
    width: 600
    height: compact ? 300 : removing ? 410 : 560
    minimumWidth: width; maximumWidth: width
    minimumHeight: height; maximumHeight: height
    // Shown by main.cpp once it is centred where the stand-in window was.
    visible: false
    title: removing ? Theme.tr("Удаление LimCore", "Uninstall LimCore") : Theme.tr("Установка LimCore", "LimCore Setup")
    flags: Qt.Window | Qt.FramelessWindowHint
    color: Theme.window
    background: Rectangle {
        color: Theme.window
        BackgroundFill {
            visible: Theme.backgroundGradient
            base: Theme.window
        }
    }
    font.family: Theme.font

    readonly property string state_: Setup.state
    readonly property bool welcome: state_ === "welcome"
    readonly property bool installing: state_ === "installing"
    readonly property bool done: state_ === "done"
    readonly property bool failed: state_ === "failed"
    readonly property bool update: Setup.installedVersion.length > 0
    // Set while LimCore starts and the window fades away.
    property bool leaving: false

    // The stand-in's geometry (setup/SetupStub.cpp).
    readonly property int logoTop: 76
    readonly property int logoSize: 96
    readonly property int barTop: logoTop + logoSize + 44
    // The hero sits where the logo was while there are options to show; once they've gone,
    // it and the headline glide to the middle of the window.
    readonly property real heroHome: logoTop + logoSize / 2
    readonly property real heroMiddle: compact ? heroHome : (Chrome.titleHeight + height) / 2 - 40
    property real heroY: heroHome

    // Motion: Theme.arrive is a long ease-out (quick start, soft landing), Theme.leave its mirror.
    readonly property int slow: 620
    readonly property int medium: 420
    readonly property int quick: 200

    Component.onCompleted: {
        Setup.setDarkTitleBar(window, Theme.dark)
        intro.start()
        // An update goes straight on, once the window has settled in.
        if (Setup.silent) startLater.start()
    }
    Timer { id: startLater; interval: 450; onTriggered: Setup.install() }

    onClosing: (close) => {
        close.accepted = false
        if (!installing && !leaving) leave(false)
    }

    /** Starts LimCore if [launch], then fades the window out once LimCore's window is up. */
    function leave(launch) {
        if (leaving) return
        leaving = true
        if (launch) {
            Setup.launch()
            waitForApp.tries = 0
            waitForApp.start()
        } else {
            fadeOut.start()
        }
    }
    Timer {
        id: waitForApp
        property int tries: 0
        interval: 100
        repeat: true
        // Up to 6 s: a slow start shouldn't keep the installer on screen for good.
        onTriggered: if (Setup.appWindowShown() || ++tries >= 60) { stop(); fadeOut.start() }
    }
    SequentialAnimation {
        id: fadeOut
        ParallelAnimation {
            NumberAnimation { target: window; property: "opacity"; to: 0; duration: 280; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.leave }
            NumberAnimation { target: stage; property: "scale"; to: 0.97; duration: 280; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.leave }
        }
        ScriptAction { script: Setup.quit() }
    }

    Connections {
        target: Setup
        function onStateChanged() {
            Setup.setDarkTitleBar(window, Theme.dark)
            if (window.installing) toMiddle.start()
            if (window.done) {
                pop.start()
                if (Setup.silent) launchLater.start()
            }
            if (window.failed) shake.start()
        }
    }
    // An update: the tick stays a moment, then LimCore comes back.
    Timer { id: launchLater; interval: 1100; onTriggered: window.leave(true) }

    // The options leave first, then the hero and headline move down to the middle.
    SequentialAnimation {
        id: toMiddle
        PauseAnimation { duration: 140 }
        NumberAnimation { target: window; property: "heroY"; to: window.heroMiddle; duration: 760; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
    }

    // The first moments: the stand-in's bar fades, the headline, options and buttons arrive in turn.
    ParallelAnimation {
        id: intro
        SequentialAnimation {
            PauseAnimation { duration: 60 }
            NumberAnimation { target: bootBar; property: "opacity"; to: 0; duration: 320; easing.type: Easing.OutCubic }
        }
        SequentialAnimation {
            PauseAnimation { duration: 140 }
            ParallelAnimation {
                NumberAnimation { target: headline; property: "opacity"; from: 0; to: 1; duration: window.slow; easing.type: Easing.OutCubic }
                NumberAnimation { target: headlineShift; property: "y"; from: 12; to: 0; duration: window.slow; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
            }
        }
        SequentialAnimation {
            PauseAnimation { duration: 240 }
            NumberAnimation { target: options; property: "enter"; from: 0; to: 1; duration: window.slow + 80; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
        }
        SequentialAnimation {
            PauseAnimation { duration: 320 }
            NumberAnimation { target: buttons; property: "enter"; from: 0; to: 1; duration: window.slow + 80; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
        }
    }

    // Everything but the title strip, so leaving can shrink it a touch as it fades.
    Item {
        id: stage
        anchors.fill: parent

        // ---- The hero: logo → disc with the orb and the progress ring → tick ----

        Item {
            id: hero
            width: 240; height: 240
            x: (window.width - width) / 2
            y: window.heroY - height / 2
            readonly property bool disc: !window.welcome
            readonly property color glow: window.failed ? Theme.error : Theme.primary

            // Waves spread from the disc once it's done, as from the connected power button.
            property real wave: 0
            NumberAnimation on wave {
                running: window.done
                from: 0; to: 1
                duration: 2800
                loops: Animation.Infinite
            }
            Repeater {
                model: 2
                Rectangle {
                    required property int index
                    readonly property real t: (hero.wave + index * 0.5) % 1
                    visible: window.done
                    anchors.centerIn: parent
                    width: 2 * (60 + (116 - 60) * t)
                    height: width
                    radius: width / 2
                    color: "transparent"
                    border.width: 1.5
                    border.color: Theme.alpha(hero.glow, (1 - t) * (1 - t) * 0.45)
                }
            }

            // A soft glow breathing behind the logo, stronger behind the working disc.
            Rectangle {
                anchors.centerIn: parent
                width: 136; height: 136
                radius: width / 2
                color: Theme.alpha(hero.glow, window.welcome ? 0.07 : 0.15)
                Behavior on color { ColorAnimation { duration: 500 } }
                SequentialAnimation on scale {
                    loops: Animation.Infinite
                    NumberAnimation { from: 0.94; to: 1.08; duration: 2400; easing.type: Easing.InOutSine }
                    NumberAnimation { from: 1.08; to: 0.94; duration: 2400; easing.type: Easing.InOutSine }
                }
            }

            // The progress ring: its track draws itself in, the arc follows the work.
            Shape {
                id: ring
                anchors.fill: parent
                preferredRendererType: Shape.CurveRenderer
                property real track: 0
                property real arc: 0
                // Closing on the last stretch (the service) so the ring never sits still.
                property real creep: 0
                readonly property real target: Math.max(Setup.progress, creep)
                onTargetChanged: arcAnim.restart()
                NumberAnimation { id: arcAnim; target: ring; property: "arc"; to: ring.target; duration: 700; easing.type: Easing.OutQuint }
                opacity: 0
                scale: 0.9
                states: [
                    State { name: "on"; when: hero.disc && !window.done; PropertyChanges { ring.opacity: 1; ring.scale: 1; ring.track: 1 } },
                    State { name: "done"; when: window.done; PropertyChanges { ring.opacity: 0; ring.scale: 1.12; ring.track: 1 } }
                ]
                transitions: [
                    Transition {
                        to: "on"
                        SequentialAnimation {
                            PauseAnimation { duration: 120 }
                            ParallelAnimation {
                                NumberAnimation { property: "opacity"; duration: 300 }
                                NumberAnimation { property: "scale"; duration: window.slow; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
                                NumberAnimation { property: "track"; duration: 900; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
                            }
                        }
                    },
                    Transition {
                        to: "done"
                        SequentialAnimation {
                            PauseAnimation { duration: 380 }
                            ParallelAnimation {
                                NumberAnimation { property: "opacity"; duration: 520; easing.type: Easing.OutCubic }
                                NumberAnimation { property: "scale"; duration: 700; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
                            }
                        }
                    }
                ]
                ShapePath {
                    fillColor: "transparent"
                    strokeColor: Theme.alpha(Theme.ink, 0.08)
                    strokeWidth: 4
                    capStyle: ShapePath.RoundCap
                    PathAngleArc { centerX: 120; centerY: 120; radiusX: 64; radiusY: 64; startAngle: -90; sweepAngle: 360 * ring.track }
                }
                ShapePath {
                    fillColor: "transparent"
                    strokeColor: hero.glow
                    strokeWidth: 4
                    capStyle: ShapePath.RoundCap
                    PathAngleArc { centerX: 120; centerY: 120; radiusX: 64; radiusY: 64; startAngle: -90; sweepAngle: 360 * Math.min(ring.arc, ring.track) }
                }
            }
            Connections {
                target: Setup
                function onProgressChanged() {
                    if (Setup.progress >= 0.9 && Setup.progress < 0.99 && !creepAnim.running) {
                        ring.creep = Setup.progress
                        creepAnim.start()
                    }
                }
            }
            NumberAnimation { id: creepAnim; target: ring; property: "creep"; to: 0.985; duration: 6000; easing.type: Easing.OutCubic }

            // The app's logo, where the stand-in drew it; it sinks back as the disc rises.
            Image {
                anchors.centerIn: parent
                width: window.logoSize; height: window.logoSize
                source: "qrc:/qt/qml/LimCore/resources/limcore.png"
                sourceSize: Qt.size(192, 192)
                mipmap: true
                smooth: true
                opacity: hero.disc ? 0 : 1
                scale: hero.disc ? 0.84 : 1
                Behavior on opacity { NumberAnimation { duration: 260; easing.type: Easing.OutCubic } }
                Behavior on scale { NumberAnimation { duration: 420; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive } }
            }

            // The disc: the accent (or its gradient), red if it failed.
            Item {
                id: discBox
                anchors.centerIn: parent
                width: 104; height: 104
                property real shakeX: 0
                transform: Translate { x: discBox.shakeX }
                opacity: hero.disc ? 1 : 0
                scale: hero.disc ? 1 : 0.62
                Behavior on opacity { NumberAnimation { duration: 280; easing.type: Easing.OutCubic } }
                // A spring that just overshoots: alive, not bouncy.
                Behavior on scale { SpringAnimation { spring: 3.4; damping: 0.42; epsilon: 0.002 } }

                Rectangle {
                    id: disc
                    anchors.fill: parent
                    radius: width / 2
                    color: hero.glow
                    Behavior on color { ColorAnimation { duration: 500 } }
                    Rectangle {
                        anchors.fill: parent
                        radius: width / 2
                        rotation: 45
                        opacity: Theme.accentGradient && !window.failed ? 1 : 0
                        Behavior on opacity { NumberAnimation { duration: 500 } }
                        gradient: Gradient {
                            orientation: Gradient.Horizontal
                            GradientStop { position: 0; color: Theme.primary }
                            GradientStop { position: 1; color: Theme.tertiary }
                        }
                    }
                    MorphIcon {
                        anchors.centerIn: parent
                        width: 64; height: 64
                        icon: window.done ? "Check" : window.failed ? "X" : "ShieldCheck"
                        active: window.installing
                        iconFraction: 0.72
                        dots: 96
                        dotScale: 1.3
                        color: window.failed ? "#FFFFFF" : Theme.inkOnPrimary
                    }
                }
                // The tick lands: a small swell and a soft settle.
                SequentialAnimation {
                    id: pop
                    PauseAnimation { duration: 260 }
                    NumberAnimation { target: disc; property: "scale"; to: 1.1; duration: 180; easing.type: Easing.OutCubic }
                    SpringAnimation { target: disc; property: "scale"; to: 1; spring: 3; damping: 0.32; epsilon: 0.002 }
                }
                // It failed: the disc shakes its head, as a wrong password does on a Mac.
                SequentialAnimation {
                    id: shake
                    NumberAnimation { target: discBox; property: "shakeX"; to: -10; duration: 60; easing.type: Easing.OutQuad }
                    NumberAnimation { target: discBox; property: "shakeX"; to: 9; duration: 90; easing.type: Easing.InOutQuad }
                    NumberAnimation { target: discBox; property: "shakeX"; to: -6; duration: 80; easing.type: Easing.InOutQuad }
                    NumberAnimation { target: discBox; property: "shakeX"; to: 3; duration: 70; easing.type: Easing.InOutQuad }
                    NumberAnimation { target: discBox; property: "shakeX"; to: 0; duration: 60; easing.type: Easing.OutQuad }
                }
            }
        }

        // The stand-in's bar, full, where it drew it: fades as the window takes over.
        Item {
            id: bootBar
            x: (window.width - 160) / 2
            y: window.barTop
            width: 160; height: 4
            Rectangle { anchors.fill: parent; radius: 2; color: Theme.alpha(Theme.ink, 0.15) }
            Rectangle { anchors.fill: parent; radius: 2; color: Theme.ink }
        }

        // ---- Headline ----

        Column {
            id: headline
            y: window.heroY + 84
            width: parent.width
            spacing: 6
            opacity: 0
            transform: Translate { id: headlineShift }

            FadeText {
                anchors.horizontalCenter: parent.horizontalCenter
                target: window.removing
                    ? (window.done ? Theme.tr("LimCore удалён", "LimCore is removed")
                       : window.failed ? Theme.tr("Не получилось", "Something went wrong")
                       : window.installing ? Theme.tr("Удаляем LimCore", "Removing LimCore")
                       : Theme.tr("Удалить LimCore?", "Remove LimCore?"))
                    : window.done ? (window.update ? Theme.tr("LimCore обновлён", "LimCore is updated") : Theme.tr("LimCore установлен", "LimCore is installed"))
                    : window.failed ? Theme.tr("Не получилось", "Something went wrong")
                    : window.installing ? (window.update ? Theme.tr("Обновляем LimCore", "Updating LimCore") : Theme.tr("Устанавливаем LimCore", "Installing LimCore"))
                    : "LimCore"
                font.family: Qt.fontFamilies().indexOf("Segoe UI Variable Display") >= 0 ? "Segoe UI Variable Display" : Theme.font
                font.pixelSize: 26
                font.weight: Font.DemiBold
            }
            // The step and, apart from it (so the number doesn't make it flicker), the percentage.
            Row {
                anchors.horizontalCenter: parent.horizontalCenter
                spacing: 8
                FadeText {
                    width: Math.min(implicitWidth, window.width - 120)
                    horizontalAlignment: Text.AlignHCenter
                    // A notice (Linux: the service wasn't installed) can take a few lines.
                    wrapMode: Text.Wrap
                    maximumLineCount: 3
                    color: window.failed ? Theme.error : Theme.inkMuted
                    font.pixelSize: 13
                    target: window.failed ? Setup.error
                        : window.installing ? Setup.status
                        : window.removing ? (window.done ? Theme.tr("До встречи", "See you")
                                             : Theme.tr("Версия ", "Version ") + (Setup.installedVersion || Setup.version))
                        : window.done ? (Setup.notice.length > 0 ? Setup.notice : Theme.tr("Версия ", "Version ") + Setup.version)
                        : window.update ? Theme.tr("Обновление ", "Update ") + Setup.installedVersion + "  →  " + Setup.version
                        : Theme.tr("Версия ", "Version ") + Setup.version
                }
                LText {
                    readonly property bool shown: window.installing
                    width: shown ? implicitWidth : 0
                    clip: true
                    opacity: shown ? 1 : 0
                    Behavior on opacity { NumberAnimation { duration: 300 } }
                    text: Math.round(ring.arc * 100) + "%"
                    color: Theme.inkMuted
                    font.pixelSize: 13
                    font.features: { "tnum": 1 }
                }
            }
        }

        // ---- The options and buttons ----

        Item {
            id: bottom
            anchors.left: parent.left
            anchors.right: parent.right
            anchors.bottom: parent.bottom
            anchors.margins: 24
            height: window.height - (window.heroHome + 150) - 24
            visible: !window.compact

            // One card of the app's rows: arrives with the window, leaves when installing starts.
            Group {
                id: options
                visible: opacity > 0 && !window.removing
                anchors.top: parent.top
                width: parent.width
                property real enter: 0
                property real away: window.welcome ? 0 : 1
                Behavior on away { NumberAnimation { duration: 260; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.leave } }
                opacity: enter * (1 - away)
                scale: 1 - 0.03 * away
                transform: Translate { y: 18 * (1 - options.enter) + 14 * options.away }

                // Linux installs into the user's ~/.local/share/LimCore: nothing to choose.
                SettingRow {
                    visible: Qt.platform.os === "windows"
                    title: Theme.tr("Папка", "Folder")
                    subtitle: Setup.installDir
                    clickable: true
                    onClicked: Setup.chooseFolder()
                    LText {
                        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
                        text: Theme.tr("Изменить", "Change")
                        color: Theme.primary
                    }
                }
                RowDivider { visible: Qt.platform.os === "windows" }
                SwitchRow {
                    title: Theme.tr("Ярлык на рабочем столе", "Desktop shortcut")
                    checked: Setup.desktopShortcut
                    onToggled: (v) => Setup.desktopShortcut = v
                }
                RowDivider {}
                SwitchRow {
                    title: Qt.platform.os === "windows" ? Theme.tr("Ярлык в меню «Пуск»", "Start menu shortcut") : Theme.tr("Ярлык в меню приложений", "Application menu entry")
                    checked: Setup.startMenuShortcut
                    onToggled: (v) => Setup.startMenuShortcut = v
                }
                RowDivider {}
                // Linux: a game in Steam's library, so a Steam Deck's Game Mode can start LimCore.
                SwitchRow {
                    visible: Setup.steamAvailable
                    title: Theme.tr("Добавить в Steam", "Add to Steam")
                    subtitle: Theme.tr("Для игрового режима, с обложками в библиотеке", "For Game Mode, with library artwork")
                    checked: Setup.steamShortcut
                    onToggled: (v) => Setup.steamShortcut = v
                }
                RowDivider { visible: Setup.steamAvailable }
                SwitchRow {
                    title: Theme.tr("Сбросить настройки", "Reset settings")
                    subtitle: Theme.tr("Подписки и серверы останутся", "Subscriptions and servers stay")
                    checked: Setup.resetSettings
                    onToggled: (v) => Setup.resetSettings = v
                }
            }

            // Uninstalling: whether the user's data goes too (it stays unless they say so).
            Group {
                anchors.top: parent.top
                width: parent.width
                visible: window.removing && opacity > 0
                opacity: options.enter * (1 - options.away)
                scale: 1 - 0.03 * options.away
                transform: Translate { y: 18 * (1 - options.enter) + 14 * options.away }
                SwitchRow {
                    title: Theme.tr("Удалить также подписки, серверы и настройки", "Also remove subscriptions, servers and settings")
                    subtitle: Theme.tr("Оставьте выключенным, если установите LimCore снова", "Leave it off if you'll install LimCore again")
                    checked: Setup.removeData
                    onToggled: (v) => Setup.removeData = v
                }
            }

            // Install; launch and close; retry and close. They fade between states, never pop.
            Item {
                id: buttons
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.bottom: parent.bottom
                height: Theme.buttonHeight
                property real enter: 0
                readonly property bool shown: !window.installing && !window.leaving
                property real present: shown ? 1 : 0
                Behavior on present { NumberAnimation { duration: shown ? 480 : 200; easing.type: Easing.BezierSpline; easing.bezierCurve: buttons.shown ? Theme.arrive : Theme.leave } }
                opacity: enter * present
                visible: opacity > 0
                transform: Translate { y: 12 * (1 - buttons.enter) + 10 * (1 - buttons.present) }

                Row {
                    // At the right with the options; in the middle under the tick or the error.
                    x: window.welcome ? parent.width - width : (parent.width - width) / 2
                    Behavior on x { enabled: buttons.present > 0.5; NumberAnimation { duration: window.medium; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive } }
                    spacing: 10

                    SecondaryButton {
                        // Once LimCore is removed there's only "Done".
                        visible: !(window.removing && window.done)
                        text: window.welcome ? Theme.tr("Отмена", "Cancel") : Theme.tr("Закрыть", "Close")
                        onClicked: window.leave(false)
                    }
                    PrimaryButton {
                        text: window.removing
                            ? (window.welcome ? Theme.tr("Удалить", "Remove") : window.done ? Theme.tr("Готово", "Done") : Theme.tr("Повторить", "Try again"))
                            : window.welcome ? (window.update ? Theme.tr("Обновить", "Update") : Theme.tr("Установить", "Install"))
                            : window.done ? Theme.tr("Запустить LimCore", "Launch LimCore")
                            : Theme.tr("Повторить", "Try again")
                        icon: window.removing
                            ? (window.welcome ? "Trash" : window.done ? "Check" : "Refresh")
                            : window.welcome ? "Download" : window.done ? "Power" : "Refresh"
                        onClicked: window.done ? window.leave(!window.removing) : Setup.install()
                    }
                }
            }
        }
    }

    // The title strip: dragged by Windows (WindowChrome), the close button at its right.
    Item {
        id: titleBar
        width: parent.width
        height: Chrome.titleHeight
        LText {
            x: 16
            anchors.verticalCenter: parent.verticalCenter
            text: window.title
            font.pixelSize: 12
            color: Theme.inkMuted
        }
        // Linux: moved through the window manager.
        DragHandler {
            enabled: Qt.platform.os !== "windows"
            target: null
            onActiveChanged: if (active) window.startSystemMove()
        }
        Rectangle {
            id: closeButton
            readonly property bool active: !window.installing && !window.leaving
            anchors.right: parent.right
            width: Chrome.buttonWidth
            height: parent.height
            opacity: active ? 1 : 0.3
            Behavior on opacity { NumberAnimation { duration: 300 } }
            color: closeMouse.pressed && active ? "#A52A1D" : closeMouse.containsMouse && active ? "#C42B1C" : "transparent"
            Behavior on color { ColorAnimation { duration: 120 } }
            Repeater {
                model: [45, -45]
                Rectangle {
                    required property int modelData
                    anchors.centerIn: parent
                    width: 13; height: 1
                    antialiasing: true
                    rotation: modelData
                    color: closeMouse.containsMouse && closeButton.active ? "#FFFFFF" : Theme.ink
                }
            }
            MouseArea {
                id: closeMouse
                anchors.fill: parent
                hoverEnabled: true
                onClicked: window.close()
            }
        }
    }

    // Text that cross-fades when it changes: the old words sink away, the new ones rise in.
    component FadeText: LText {
        id: fade
        property string target: ""
        text: ""
        property bool started: false
        onTargetChanged: {
            if (!started) {
                started = true
                text = target
                return
            }
            swap.restart()
        }
        transform: Translate { id: fadeShift }
        SequentialAnimation {
            id: swap
            ParallelAnimation {
                NumberAnimation { target: fade; property: "opacity"; to: 0; duration: 140; easing.type: Easing.InQuad }
                NumberAnimation { target: fadeShift; property: "y"; to: -4; duration: 140; easing.type: Easing.InQuad }
            }
            ScriptAction { script: fade.text = fade.target }
            PropertyAction { target: fadeShift; property: "y"; value: 6 }
            ParallelAnimation {
                NumberAnimation { target: fade; property: "opacity"; to: 1; duration: 420; easing.type: Easing.OutCubic }
                NumberAnimation { target: fadeShift; property: "y"; to: 0; duration: 520; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
            }
        }
    }
}
