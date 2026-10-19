import QtQuick
import LimCore
import "../Palette.js" as Palette

// The colour picker: a saturation/value square, hue and alpha bars and a hex field; the
// default colour is shown next to the current one, Reset brings it back.
Dialog {
    id: dialog
    cardWidth: 400

    property bool showAlpha: true
    property string defaultColor
    property var pickHandler: null
    property var resetHandler: null

    property real hue: 0
    property real sat: 0
    property real val: 0
    property real alpha: 1
    readonly property string current: Palette.hsv(hue, sat, val, alpha)
    property string hexText
    readonly property bool valid: Palette.parse(hexText) !== null && (showAlpha || hexText.length === 6)

    /** Opens for [initial]; [pick] gets the chosen "#…" colour, [reset] (if given) drops the user's one. */
    function openFor(title_, initial, withAlpha, default_, pick, reset) {
        title = title_
        showAlpha = withAlpha
        defaultColor = default_ || ""
        pickHandler = pick
        resetHandler = reset || null
        const c = Palette.toHsv(initial)
        hue = c.h; sat = c.s; val = c.v
        alpha = withAlpha ? c.a : 1
        syncHex()
        open()
    }
    function syncHex() { hexText = Palette.format(Palette.parse(current), showAlpha).replace("#", "") }

    // Saturation → right, value → up.
    Rectangle {
        id: square
        width: parent.width
        height: 170
        radius: 14
        color: Palette.hsv(dialog.hue, 1, 1)
        Rectangle {
            anchors.fill: parent
            radius: parent.radius
            gradient: Gradient {
                orientation: Gradient.Horizontal
                GradientStop { position: 0; color: "white" }
                GradientStop { position: 1; color: "#00FFFFFF" }
            }
        }
        Rectangle {
            anchors.fill: parent
            radius: parent.radius
            gradient: Gradient {
                GradientStop { position: 0; color: "#00000000" }
                GradientStop { position: 1; color: "black" }
            }
        }
        Thumb { x: dialog.sat * square.width - width / 2; y: (1 - dialog.val) * square.height - height / 2 }
        MouseArea {
            anchors.fill: parent
            cursorShape: Qt.CrossCursor
            function at(mouse) {
                dialog.sat = Math.min(1, Math.max(0, mouse.x / width))
                dialog.val = 1 - Math.min(1, Math.max(0, mouse.y / height))
                dialog.syncHex()
            }
            onPressed: (mouse) => at(mouse)
            onPositionChanged: (mouse) => at(mouse)
        }
    }
    Item { width: 1; height: 6 }
    Bar {
        fill: Gradient {
            orientation: Gradient.Horizontal
            GradientStop { position: 0 / 6; color: "#FF0000" }
            GradientStop { position: 1 / 6; color: "#FFFF00" }
            GradientStop { position: 2 / 6; color: "#00FF00" }
            GradientStop { position: 3 / 6; color: "#00FFFF" }
            GradientStop { position: 4 / 6; color: "#0000FF" }
            GradientStop { position: 5 / 6; color: "#FF00FF" }
            GradientStop { position: 6 / 6; color: "#FF0000" }
        }
        position: dialog.hue / 360
        onMoved: (p) => { dialog.hue = p * 359.9; dialog.syncHex() }
    }
    Item { width: 1; height: 6; visible: dialog.showAlpha }
    Bar {
        id: alphaBar
        visible: dialog.showAlpha
        checker: true
        readonly property string opaque: Palette.hsv(dialog.hue, dialog.sat, dialog.val, 1)
        fill: Gradient {
            orientation: Gradient.Horizontal
            GradientStop { position: 0; color: Theme.alpha(alphaBar.opaque, 0) }
            GradientStop { position: 1; color: alphaBar.opaque }
        }
        position: dialog.alpha
        onMoved: (p) => { dialog.alpha = p; dialog.syncHex() }
    }
    Item { width: 1; height: 8 }
    Row {
        spacing: 12
        Row {
            anchors.verticalCenter: parent.verticalCenter
            ColorChip {
                visible: dialog.defaultColor.length > 0
                width: 32; height: 36
                color: dialog.defaultColor || "transparent"
            }
            ColorChip { width: 32; height: 36; color: dialog.current }
        }
        LText {
            anchors.verticalCenter: parent.verticalCenter
            text: "#"
            font.family: Theme.mono
            font.pixelSize: 15
            color: Theme.inkMuted
        }
        InlineField {
            id: hexField
            anchors.verticalCenter: parent.verticalCenter
            width: 150
            mono: true
            text: dialog.hexText
            border.color: !dialog.valid ? Theme.error : input.activeFocus ? Theme.alpha(Theme.primary, 0.6) : Theme.outlineVariant
            input.maximumLength: dialog.showAlpha ? 8 : 6
            onEdited: (value) => {
                const clean = value.replace(/[^0-9a-fA-F]/g, "")
                dialog.hexText = clean
                if (!dialog.valid) return
                const h = Palette.toHsv(clean)
                dialog.hue = h.h; dialog.sat = h.s; dialog.val = h.v
                dialog.alpha = dialog.showAlpha ? h.a : 1
            }
        }
    }
    LText {
        visible: dialog.defaultColor.length > 0
        text: Theme.tr("По умолчанию: ", "Default: ") + dialog.defaultColor
        color: Theme.inkMuted
        font.pixelSize: 12
    }

    buttons: [
        TextAction {
            visible: dialog.resetHandler !== null
            text: Theme.tr("Сбросить", "Reset")
            onClicked: {
                const reset = dialog.resetHandler
                dialog.close()
                reset()
            }
        },
        TextAction {
            text: Theme.tr("Отмена", "Cancel")
            onClicked: dialog.close()
        },
        PrimaryButton {
            text: Theme.tr("Сохранить", "Save")
            enabled: dialog.valid
            onClicked: {
                const pick = dialog.pickHandler
                const color = Palette.format(Palette.parse(dialog.hexText), dialog.showAlpha)
                dialog.close()
                if (pick) pick(color)
            }
        }
    ]

    component Thumb: Rectangle {
        width: 18; height: 18
        radius: 9
        color: "transparent"
        border.width: 3
        border.color: "white"
        Rectangle {
            anchors.centerIn: parent
            anchors.alignWhenCentered: false
            width: parent.width + 3; height: width
            radius: width / 2
            color: "transparent"
            border.width: 1
            border.color: Qt.rgba(0, 0, 0, 0.35)
        }
    }

    // A bar to drag along (hue, alpha), [position] 0..1.
    component Bar: Item {
        id: bar
        property Gradient fill
        property bool checker: false
        property real position
        signal moved(real p)
        width: parent ? parent.width : 0
        height: 24
        ColorChip {
            anchors.fill: parent
            visible: bar.checker
            radius: height / 2
            color: "transparent"
        }
        Rectangle {
            anchors.fill: parent
            radius: height / 2
            gradient: bar.fill
        }
        Thumb { x: bar.position * bar.width - width / 2; anchors.verticalCenter: parent.verticalCenter }
        MouseArea {
            anchors.fill: parent
            anchors.leftMargin: -6
            anchors.rightMargin: -6
            cursorShape: Qt.PointingHandCursor
            function at(mouse) { bar.moved(Math.min(1, Math.max(0, (mouse.x - 6) / bar.width))) }
            onPressed: (mouse) => at(mouse)
            onPositionChanged: (mouse) => at(mouse)
        }
    }
}
