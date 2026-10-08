import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Shapes
import QtQuick.Window
import LimCore

// The installer (LimCore.exe --setup, src/app/Setup.cpp) in the app's look: the user's palette,
// its rows, switches and buttons. The logo turns into the power button's disc while installing:
// the orb spins inside with a progress ring around it, then gathers into a tick and waves spread
// out, as when connecting. The setup stub's stand-in window draws the logo at the same spot
// (kLogoTop, kLogo in setup/SetupStub.cpp), so the window takes over from it seamlessly.
ApplicationWindow {
    id: window
    width: 600
    height: 560
    minimumWidth: width; maximumWidth: width
    minimumHeight: height; maximumHeight: height
    // Shown by main.cpp once it is centred where the stand-in window was.
    visible: false
    title: Theme.tr("Установка LimCore", "LimCore Setup")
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
    readonly property bool installing: state_ === "installing"
    readonly property bool done: state_ === "done"
    readonly property bool failed: state_ === "failed"
    readonly property bool welcome: state_ === "welcome"
    readonly property bool update: Setup.installedVersion.length > 0
    // The logo's place, as the stand-in window has it.
    readonly property int logoTop: 76
    readonly property int logoSize: 96
    readonly property real heroY: logoTop + logoSize / 2

    Component.onCompleted: Setup.setDarkTitleBar(window, Theme.dark)
    onClosing: (close) => {
        if (installing) close.accepted = false
        else Setup.quit()
    }

    // The title strip: dragged by Windows (WindowChrome), the close button at its right.
    Item {
        id: titleBar
        width: parent.width
        height: Chrome.titleHeight
        z: 2
        LText {
            x: 16
            anchors.verticalCenter: parent.verticalCenter
            text: window.title
            font.pixelSize: 12
            color: Theme.inkMuted
        }
        Rectangle {
            id: closeButton
            anchors.right: parent.right
            width: Chrome.buttonWidth
            height: parent.height
            opacity: window.installing ? 0.35 : 1
            Behavior on opacity { NumberAnimation { duration: 200 } }
            color: closeMouse.pressed && !window.installing ? "#A52A1D" : closeMouse.containsMouse && !window.installing ? "#C42B1C" : "transparent"
            Behavior on color { ColorAnimation { duration: 120 } }
            Repeater {
                model: [45, -45]
                Rectangle {
                    required property int modelData
                    anchors.centerIn: parent
                    width: 13; height: 1
                    antialiasing: true
                    rotation: modelData
                    color: closeMouse.containsMouse && !window.installing ? "#FFFFFF" : Theme.ink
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

    // ---- The hero: logo → disc with the orb and the progress ring → tick ----

    Item {
        id: hero
        width: 220; height: 220
        x: (window.width - width) / 2
        y: window.heroY - height / 2
        readonly property color glow: Theme.accentGradient ? Theme.primary : Theme.pingGood
        readonly property bool disc: !window.welcome

        // Waves spread from the disc once it's done, as from the connected power button.
        property real wave: 0
        NumberAnimation on wave {
            running: window.done
            from: 0; to: 1
            duration: 2600
            loops: Animation.Infinite
        }
        Repeater {
            model: 2
            Rectangle {
                required property int index
                readonly property real t: (hero.wave + index * 0.5) % 1
                visible: window.done
                anchors.centerIn: parent
                width: 2 * (56 + (108 - 56) * t)
                height: width
                radius: width / 2
                color: "transparent"
                border.width: 1.5
                border.color: Theme.alpha(hero.glow, (1 - t) * 0.4)
            }
        }

        // A soft glow that breathes behind the logo, and behind the disc while it works.
        Rectangle {
            anchors.centerIn: parent
            width: 132; height: 132
            radius: width / 2
            color: Theme.alpha(window.failed ? Theme.error : Theme.primary, window.welcome ? 0.08 : 0.14)
            Behavior on color { ColorAnimation { duration: 400 } }
            SequentialAnimation on scale {
                loops: Animation.Infinite
                NumberAnimation { from: 0.92; to: 1.1; duration: 1800; easing.type: Easing.InOutSine }
                NumberAnimation { from: 1.1; to: 0.92; duration: 1800; easing.type: Easing.InOutSine }
            }
        }

        // The progress ring around the disc.
        Shape {
            id: ring
            anchors.fill: parent
            preferredRendererType: Shape.CurveRenderer
            opacity: hero.disc ? 1 : 0
            scale: hero.disc ? 1 : 0.7
            Behavior on opacity { NumberAnimation { duration: 400 } }
            Behavior on scale { NumberAnimation { duration: 600; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive } }
            property real shown: Setup.progress
            Behavior on shown { NumberAnimation { duration: 450; easing.type: Easing.OutCubic } }
            ShapePath {
                fillColor: "transparent"
                strokeColor: Theme.alpha(Theme.ink, 0.08)
                strokeWidth: 4
                PathAngleArc { centerX: 110; centerY: 110; radiusX: 62; radiusY: 62; startAngle: 0; sweepAngle: 360 }
            }
            ShapePath {
                fillColor: "transparent"
                strokeColor: window.failed ? Theme.error : Theme.primary
                strokeWidth: 4
                capStyle: ShapePath.RoundCap
                PathAngleArc { centerX: 110; centerY: 110; radiusX: 62; radiusY: 62; startAngle: -90; sweepAngle: 360 * ring.shown }
            }
        }

        // The app's logo, where the stand-in drew it.
        Image {
            anchors.centerIn: parent
            width: window.logoSize; height: window.logoSize
            source: "qrc:/qt/qml/LimCore/resources/limcore.png"
            sourceSize: Qt.size(192, 192)
            mipmap: true
            smooth: true
            opacity: hero.disc ? 0 : 1
            scale: hero.disc ? 0.6 : 1
            Behavior on opacity { NumberAnimation { duration: 300 } }
            Behavior on scale { NumberAnimation { duration: 400; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.leave } }
        }

        // The disc: the accent (or its gradient), red if it failed.
        Rectangle {
            id: disc
            anchors.centerIn: parent
            width: 104; height: 104
            radius: width / 2
            color: window.failed ? Theme.error : Theme.primary
            Behavior on color { ColorAnimation { duration: 400 } }
            opacity: hero.disc ? 1 : 0
            scale: hero.disc ? 1 : 0.5
            Behavior on opacity { NumberAnimation { duration: 300 } }
            Behavior on scale { SpringAnimation { spring: 3.2; damping: 0.22; epsilon: 0.004 } }
            Rectangle {
                anchors.fill: parent
                radius: width / 2
                rotation: 45
                visible: Theme.accentGradient && !window.failed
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
            // A little bounce when the tick lands.
            SequentialAnimation {
                id: pop
                NumberAnimation { target: disc; property: "scale"; to: 1.12; duration: 160; easing.type: Easing.OutQuad }
                NumberAnimation { target: disc; property: "scale"; to: 1; duration: 520; easing.type: Easing.OutBack; easing.overshoot: 2.2 }
            }
        }
    }
    Connections {
        target: Setup
        function onStateChanged() {
            if (window.done) pop.start()
            Setup.setDarkTitleBar(window, Theme.dark)
        }
    }

    // ---- Headline ----

    Column {
        id: headline
        y: window.heroY + 82
        width: parent.width
        spacing: 6
        opacity: 0
        Component.onCompleted: enter.start()
        ParallelAnimation {
            id: enter
            NumberAnimation { target: headline; property: "opacity"; from: 0; to: 1; duration: 500 }
            NumberAnimation { target: headline; property: "y"; from: window.heroY + 98; to: window.heroY + 82; duration: Theme.pageIn * 1.6; easing.type: Easing.BezierSpline; easing.bezierCurve: Theme.arrive }
        }

        LText {
            anchors.horizontalCenter: parent.horizontalCenter
            text: window.done ? (window.update ? Theme.tr("LimCore обновлён", "LimCore is updated") : Theme.tr("LimCore установлен", "LimCore is installed"))
                : window.failed ? Theme.tr("Не получилось", "Something went wrong")
                : window.installing ? (window.update ? Theme.tr("Обновляем LimCore", "Updating LimCore") : Theme.tr("Устанавливаем LimCore", "Installing LimCore"))
                : "LimCore"
            font.family: Qt.fontFamilies().indexOf("Segoe UI Variable Display") >= 0 ? "Segoe UI Variable Display" : Theme.font
            font.pixelSize: 26
            font.weight: Font.DemiBold
        }
        LText {
            anchors.horizontalCenter: parent.horizontalCenter
            width: Math.min(implicitWidth, window.width - 80)
            horizontalAlignment: Text.AlignHCenter
            color: window.failed ? Theme.error : Theme.inkMuted
            font.pixelSize: 13
            text: window.failed ? Setup.error
                : window.installing ? Setup.status + "  " + Math.round(Setup.progress * 100) + "%"
                : window.done ? Theme.tr("Версия ", "Version ") + Setup.version
                : window.update ? Theme.tr("Обновление ", "Update ") + Setup.installedVersion + "  →  " + Setup.version
                : Theme.tr("Версия ", "Version ") + Setup.version
        }
    }

    // ---- The bottom: options and buttons, changing with the state ----

    Item {
        id: bottom
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.bottom: parent.bottom
        anchors.margins: 24
        height: window.height - (window.heroY + 150) - 24

        // The options, in one card of the app's rows.
        Group {
            id: options
            anchors.top: parent.top
            width: parent.width
            visible: opacity > 0
            opacity: window.welcome ? 1 : 0
            transform: Translate { y: window.welcome ? 0 : 16; Behavior on y { NumberAnimation { duration: 300 } } }
            Behavior on opacity { NumberAnimation { duration: window.welcome ? 500 : 180 } }

            SettingRow {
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
            RowDivider {}
            SwitchRow {
                title: Theme.tr("Ярлык на рабочем столе", "Desktop shortcut")
                checked: Setup.desktopShortcut
                onToggled: (v) => Setup.desktopShortcut = v
            }
            RowDivider {}
            SwitchRow {
                title: Theme.tr("Ярлык в меню «Пуск»", "Start menu shortcut")
                checked: Setup.startMenuShortcut
                onToggled: (v) => Setup.startMenuShortcut = v
            }
            RowDivider {}
            SwitchRow {
                title: Theme.tr("Сбросить настройки", "Reset settings")
                subtitle: Theme.tr("Подписки и серверы останутся", "Subscriptions and servers stay")
                checked: Setup.resetSettings
                onToggled: (v) => Setup.resetSettings = v
            }
        }

        // The buttons: install; launch and close; retry and close.
        Row {
            anchors.bottom: parent.bottom
            anchors.right: window.welcome ? parent.right : undefined
            anchors.horizontalCenter: window.welcome ? undefined : parent.horizontalCenter
            spacing: 10
            visible: !window.installing && !(window.done && Setup.silent)
            opacity: visible ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 400 } }

            SecondaryButton {
                text: window.welcome ? Theme.tr("Отмена", "Cancel") : Theme.tr("Закрыть", "Close")
                onClicked: Setup.quit()
            }
            PrimaryButton {
                text: window.welcome ? (window.update ? Theme.tr("Обновить", "Update") : Theme.tr("Установить", "Install"))
                    : window.done ? Theme.tr("Запустить LimCore", "Launch LimCore")
                    : Theme.tr("Повторить", "Try again")
                icon: window.welcome ? "Download" : window.done ? "Power" : "Refresh"
                onClicked: window.done ? Setup.launchAndQuit() : Setup.install()
            }
        }
    }
}
