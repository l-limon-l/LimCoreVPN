import QtQuick
import QtQuick.Shapes
import LimCore
import "../../Palette.js" as Palette

// Colours of the dark and the light theme, each customized on its own (as on Android): a palette
// (neutral, the Windows accent, a ready or own accent, a two-colour mix), gradients and any single
// colour, with a preview of the edited theme.
Page {
    id: page
    title: Theme.tr("Цвета", "Colors")
    parentTitle: Theme.tr("Настройки", "Settings")

    property bool editDark: Theme.dark
    readonly property var colors: Theme.colors
    readonly property var edited: editDark ? colors.dark : colors.light
    readonly property string accent: Theme.systemAccent
    readonly property var scheme: Palette.scheme(edited, editDark, accent)
    // Defaults of the edited theme: its palette without the user's single colours.
    readonly property var bare: {
        const p = Palette.copyPalette(edited)
        p.overrides = {}
        return Palette.scheme(p, editDark, accent)
    }

    function save(c) { App.settings.theme_colors = Palette.write(c, false) }
    function setPalette(p) {
        const c = { dark: colors.dark, light: colors.light }
        c[editDark ? "dark" : "light"] = p
        save(c)
    }
    function changed(fields) { setPalette(Object.assign(Palette.copyPalette(edited), fields)) }
    function setColor(role, color) {
        const p = Palette.copyPalette(edited)
        if (color) p.overrides[role] = color
        else delete p.overrides[role]
        setPalette(p)
    }

    // The edited theme on a few of the app's parts, whatever theme the app shows now.
    Rectangle {
        id: preview
        width: parent.width
        height: previewPanel.height + 28
        radius: Theme.cardRadius
        color: page.scheme.BACKGROUND
        border.color: page.scheme.OUTLINE_VARIANT
        component PreviewFill: BackgroundFill {
            visible: page.edited.gradientBackground
            angle: page.edited.backgroundAngle
            start: page.scheme.PRIMARY
            end: page.scheme.TERTIARY
            tint: page.editDark ? 0.16 : 0.12
        }
        PreviewFill {
            base: page.scheme.BACKGROUND
            radius: Theme.cardRadius
        }

        Rectangle {
            id: previewPanel
            x: 14; y: 14
            width: parent.width - 28
            height: previewColumn.implicitHeight + 32
            radius: 18
            color: page.scheme.SURFACE
            PreviewFill {
                base: page.scheme.SURFACE
                radius: 18
            }

            Column {
                id: previewColumn
                x: 16; y: 16
                width: parent.width - 32
                spacing: 12

                AccentText {
                    width: parent.width
                    text: "LimCore"
                    font.pixelSize: 15
                    font.weight: Font.DemiBold
                    color: page.scheme.ON_SURFACE
                    gradient: page.edited.gradientAccent && mixCard.mix
                    from: page.scheme.PRIMARY
                    to: page.scheme.TERTIARY
                }
                // A server card.
                Rectangle {
                    width: parent.width
                    height: 58
                    radius: 14
                    color: page.scheme.SURFACE_CONTAINER
                    Rectangle {
                        id: badge
                        x: 14
                        anchors.verticalCenter: parent.verticalCenter
                        width: 32; height: 32
                        radius: 8
                        color: page.scheme.PRIMARY_CONTAINER
                        MorphIcon {
                            anchors.centerIn: parent
                            width: 18; height: 18
                            icon: "Globe"
                            color: page.scheme.ON_PRIMARY_CONTAINER
                        }
                    }
                    Column {
                        anchors.left: badge.right
                        anchors.leftMargin: 12
                        anchors.verticalCenter: parent.verticalCenter
                        LText { text: Theme.tr("Финляндия", "Finland"); font.pixelSize: 14; color: page.scheme.ON_SURFACE }
                        LText { text: "VLESS · Reality"; font.family: Theme.mono; font.pixelSize: 12; color: page.scheme.ON_SURFACE_VARIANT }
                    }
                    Row {
                        anchors.right: parent.right
                        anchors.rightMargin: 14
                        anchors.verticalCenter: parent.verticalCenter
                        spacing: 8
                        LText { text: "42"; font.family: Theme.mono; font.pixelSize: 12; color: page.scheme.PING_GOOD }
                        LText { text: "310"; font.family: Theme.mono; font.pixelSize: 12; color: page.scheme.PING_MEDIUM }
                        LText { text: "900"; font.family: Theme.mono; font.pixelSize: 12; color: page.scheme.PING_BAD }
                    }
                }
                Row {
                    width: parent.width
                    spacing: 10
                    // The connected power button in miniature.
                    Rectangle {
                        width: 44; height: 44
                        radius: 22
                        color: page.scheme.PRIMARY
                        Rectangle {
                            anchors.fill: parent
                            radius: width / 2
                            rotation: 45
                            visible: page.edited.gradientAccent && mixCard.mix
                            gradient: Gradient {
                                orientation: Gradient.Horizontal
                                GradientStop { position: 0; color: page.scheme.PRIMARY }
                                GradientStop { position: 1; color: page.scheme.TERTIARY }
                            }
                        }
                        MorphIcon {
                            anchors.centerIn: parent
                            width: 22; height: 22
                            icon: "ShieldCheck"
                            color: page.scheme.ON_PRIMARY
                        }
                    }
                    Rectangle {
                        anchors.verticalCenter: parent.verticalCenter
                        width: connectLabel.implicitWidth + 40
                        height: Theme.buttonHeight
                        radius: height / 2
                        color: page.scheme.PRIMARY
                        LText {
                            id: connectLabel
                            anchors.centerIn: parent
                            text: Theme.tr("Подключить", "Connect")
                            font.pixelSize: 14
                            font.weight: Font.Medium
                            color: page.scheme.ON_PRIMARY
                        }
                    }
                    Rectangle {
                        anchors.verticalCenter: parent.verticalCenter
                        width: chipLabel.implicitWidth + 24
                        height: 30
                        radius: 8
                        color: page.scheme.SECONDARY_CONTAINER
                        LText {
                            id: chipLabel
                            anchors.centerIn: parent
                            text: "Reality"
                            color: page.scheme.ON_SECONDARY_CONTAINER
                        }
                    }
                    Item { width: 1; height: 1 }
                    // A switch, on.
                    Rectangle {
                        anchors.verticalCenter: parent.verticalCenter
                        width: 32; height: 18
                        radius: 9
                        color: page.scheme.PRIMARY
                        Rectangle {
                            x: parent.width - width - 2
                            anchors.verticalCenter: parent.verticalCenter
                            width: 14; height: 14
                            radius: 7
                            color: page.scheme.SURFACE_CONTAINER_LOW
                        }
                    }
                }
            }
        }
    }

    // Which theme the settings below change.
    Item { width: 1; height: 14 }
    Rectangle {
        width: parent.width
        height: 40
        radius: 20
        color: Theme.tile
        Rectangle {
            x: page.editDark ? 4 : parent.width / 2
            y: 4
            width: parent.width / 2 - 4
            height: parent.height - 8
            radius: height / 2
            color: Theme.primary
            Behavior on x { SpringAnimation { spring: 5; damping: 0.5; epsilon: 0.3 } }
        }
        Repeater {
            model: [true, false]
            Item {
                required property bool modelData
                required property int index
                x: index * parent.width / 2
                width: parent.width / 2
                height: parent.height
                LText {
                    anchors.centerIn: parent
                    text: parent.modelData ? Theme.tr("Тёмная", "Dark") : Theme.tr("Светлая", "Light")
                    font.pixelSize: 14
                    font.weight: Font.Medium
                    color: page.editDark === parent.modelData ? Theme.inkOnPrimary : Theme.ink
                    Behavior on color { ColorAnimation { duration: 160 } }
                }
                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: page.editDark = parent.modelData
                }
            }
        }
    }
    Hint {
        text: page.editDark ? Theme.tr("Настройки ниже меняют только тёмную тему.", "The settings below change the dark theme only.")
                            : Theme.tr("Настройки ниже меняют только светлую тему.", "The settings below change the light theme only.")
    }

    SectionLabel { text: Theme.tr("Палитра", "Palette") }
    SwatchCard {
        id: paletteCard
        readonly property bool solid: page.edited.base === "TINTED" && !page.edited.seed2
        readonly property bool customSeed: solid && Palette.SEEDS.indexOf(Palette.normalize(page.edited.seed)) < 0
        caption: page.edited.base === "NEUTRAL" ? Theme.tr("Нейтральная", "Neutral")
               : page.edited.base === "DYNAMIC" ? (Qt.platform.os === "windows" ? Theme.tr("Цвет акцента Windows", "Windows accent color") : Theme.tr("Цвет акцента системы", "System accent color"))
               : page.edited.seed2 ? Theme.tr("Микс двух цветов", "Two-color mix")
               : customSeed ? Theme.tr("Свой акцент", "Own accent")
               : Theme.tr("Акцент ", "Accent ") + Palette.normalize(page.edited.seed)

        Swatch {
            selected: page.edited.base === "NEUTRAL"
            halves: ["#1F1F1F", "#E6E6E6"]
            tooltip: Theme.tr("Нейтральная", "Neutral")
            onClicked: page.setPalette(Palette.plain(page.edited, { base: "NEUTRAL" }))
        }
        Swatch {
            visible: page.accent.length > 0
            selected: page.edited.base === "DYNAMIC"
            fill: page.accent || "#808080"
            icon: "Monitor"
            tooltip: Qt.platform.os === "windows" ? Theme.tr("Цвет акцента Windows", "Windows accent color") : Theme.tr("Цвет акцента системы", "System accent color")
            onClicked: page.setPalette(Palette.plain(page.edited, { base: "DYNAMIC" }))
        }
        Repeater {
            model: Palette.SEEDS
            Swatch {
                required property string modelData
                selected: paletteCard.solid && Palette.normalize(page.edited.seed) === modelData
                fill: modelData
                onClicked: page.setPalette(Palette.plain(page.edited, { base: "TINTED", seed: modelData }))
            }
        }
        Swatch {
            selected: paletteCard.customSeed
            fill: selected ? page.edited.seed : String(Theme.surfaceContainerHighest)
            icon: "Pencil"
            tooltip: Theme.tr("Свой акцент", "Own accent")
            onClicked: picker.openFor(Theme.tr("Цвет акцента", "Accent color"), page.edited.seed, false, "",
                                      (c) => page.setPalette(Palette.plain(page.edited, { base: "TINTED", seed: c })))
        }
    }

    SectionLabel { text: Theme.tr("Градиенты", "Gradients") }
    SwatchCard {
        id: mixCard
        readonly property bool mix: page.edited.base === "TINTED" && page.edited.seed2.length > 0
        readonly property bool customMix: mix && !Palette.MIXES.some(m => m[0] === Palette.normalize(page.edited.seed) && m[1] === Palette.normalize(page.edited.seed2))
        caption: mix ? Palette.normalize(page.edited.seed) + " → " + Palette.normalize(page.edited.seed2) : Theme.tr("Без микса", "No mix")

        Repeater {
            model: Palette.MIXES
            Swatch {
                required property var modelData
                selected: mixCard.mix && Palette.normalize(page.edited.seed) === modelData[0] && Palette.normalize(page.edited.seed2) === modelData[1]
                mixOf: modelData
                onClicked: page.setPalette(Palette.withMix(page.edited, modelData[0], modelData[1]))
            }
        }
        Swatch {
            selected: mixCard.customMix
            mixOf: selected ? [page.edited.seed, page.edited.seed2] : []
            fill: String(Theme.surfaceContainerHighest)
            icon: "Pencil"
            tooltip: Theme.tr("Свой микс", "Own mix")
            onClicked: picker.openFor(Theme.tr("Первый цвет", "First color"), page.edited.seed, false, "", (first) => {
                // The second colour's picker opens once the first one has closed.
                Qt.callLater(() => picker.openFor(Theme.tr("Второй цвет", "Second color"), page.edited.seed2 || first, false, "",
                                                  (second) => page.setPalette(Palette.withMix(page.edited, first, second))))
            })
        }
    }
    Item { width: 1; height: 10 }
    Group {
        // The accent gradient runs to a mix's second color: with one color there's nothing to run to.
        SwitchRow {
            visible: mixCard.mix
            title: Theme.tr("Градиент акцента", "Accent gradient")
            subtitle: Theme.tr("Кнопка подключения и заголовки разделов", "The connect button and section titles")
            checked: page.edited.gradientAccent
            onToggled: (v) => page.changed({ gradientAccent: v })
        }
        RowDivider { visible: mixCard.mix }
        SwitchRow {
            title: Theme.tr("Градиентный фон", "Gradient background")
            checked: page.edited.gradientBackground
            onToggled: (v) => page.changed({ gradientBackground: v })
        }
    }
    // The background gradient's direction, any angle, on a slider; the window behind follows it.
    Unfold {
        width: parent.width
        shown: page.edited.gradientBackground
        Item { width: 1; height: 10 }
        Group {
            SliderRow {
                title: Theme.tr("Угол градиента", "Gradient angle")
                subtitle: Theme.tr("0° — снизу вверх, 90° — слева направо, 180° — сверху вниз", "0° bottom to top, 90° left to right, 180° top to bottom")
                from: 0
                to: 359
                suffix: "°"
                value: page.edited.backgroundAngle
                onChanged: (v) => page.changed({ backgroundAngle: v })
                // A disc shaded that way with an arrow along it, after the number.
                Rectangle {
                    anchors.verticalCenter: parent ? parent.verticalCenter : undefined
                    width: 32; height: 32
                    radius: 16
                    clip: true
                    Shape {
                        id: angleShape
                        anchors.fill: parent
                        readonly property var line: Palette.gradientLine(page.edited.backgroundAngle, 32, 32)
                        ShapePath {
                            strokeWidth: -1
                            fillGradient: LinearGradient {
                                x1: angleShape.line.x1; y1: angleShape.line.y1; x2: angleShape.line.x2; y2: angleShape.line.y2
                                GradientStop { position: 0; color: page.scheme.PRIMARY }
                                GradientStop { position: 1; color: page.scheme.TERTIARY }
                            }
                            PathRectangle { width: 32; height: 32; radius: 16 }
                        }
                    }
                    MorphIcon {
                        anchors.centerIn: parent
                        width: 16; height: 16
                        icon: "ArrowUp"
                        rotation: page.edited.backgroundAngle
                        color: page.scheme.ON_PRIMARY
                    }
                }
            }
        }
    }

    Repeater {
        model: Palette.GROUPS
        Column {
            id: groupColumn
            required property string modelData
            width: parent.width
            SectionLabel { text: Theme.tr(Palette.GROUP_LABELS[modelData][0], Palette.GROUP_LABELS[modelData][1]) }
            Group {
                Repeater {
                    model: Palette.rolesOf(groupColumn.modelData)
                    Column {
                        id: roleRow
                        required property var modelData
                        required property int index
                        readonly property string role: modelData[0]
                        readonly property string name: Theme.tr(modelData[2], modelData[3])
                        readonly property bool overridden: page.edited.overrides[role] !== undefined
                        width: parent.width
                        RowDivider { visible: roleRow.index > 0 }
                        SettingRow {
                            title: roleRow.name
                            subtitle: Palette.normalize(page.scheme[roleRow.role]) + (roleRow.overridden ? Theme.tr("  ·  изменён", "  ·  changed") : "")
                            clickable: true
                            onClicked: picker.openFor(roleRow.name, page.scheme[roleRow.role], true, Palette.normalize(page.bare[roleRow.role]),
                                                      (c) => page.setColor(roleRow.role, c),
                                                      roleRow.overridden ? () => page.setColor(roleRow.role, null) : null)
                            Rectangle {
                                visible: roleRow.overridden
                                anchors.verticalCenter: parent ? parent.verticalCenter : undefined
                                width: 6; height: 6; radius: 3
                                color: Theme.primary
                            }
                            ColorChip {
                                anchors.verticalCenter: parent ? parent.verticalCenter : undefined
                                color: page.scheme[roleRow.role]
                            }
                        }
                    }
                }
            }
        }
    }

    SectionLabel { text: Theme.tr("Управление палитрой", "Manage colors") }
    Group {
        NavRow {
            title: page.editDark ? Theme.tr("Скопировать в светлую тему", "Copy to the light theme") : Theme.tr("Скопировать в тёмную тему", "Copy to the dark theme")
            opens: false
            onClicked: {
                const c = { dark: page.colors.dark, light: page.colors.light }
                c[page.editDark ? "light" : "dark"] = Palette.copyPalette(page.edited)
                page.save(c)
                App.showMessage(Theme.tr("Скопировано", "Copied"))
            }
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Экспорт в буфер обмена", "Export to the clipboard")
            opens: false
            onClicked: {
                App.copyText(Palette.write(page.colors, true))
                App.showMessage(Theme.tr("Скопировано", "Copied"))
            }
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Импорт из буфера обмена", "Import from the clipboard")
            opens: false
            onClicked: {
                const parsed = Palette.read(App.clipboardText().trim() || "-")
                if (!parsed) {
                    App.showMessage(Theme.tr("В буфере обмена нет палитры цветов", "There's no color palette in the clipboard"))
                    return
                }
                page.save(parsed)
                App.showMessage(Theme.tr("Цвета импортированы", "Colors imported"))
            }
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Сбросить эту тему", "Reset this theme")
            opens: false
            onClicked: page.setPalette(Palette.defaultPalette())
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Сбросить все цвета", "Reset all colors")
            danger: true
            opens: false
            onClicked: resetAll.open()
        }
    }

    ColorPickerDialog { id: picker }
    ConfirmDialog {
        id: resetAll
        title: Theme.tr("Сбросить цвета обеих тем?", "Reset the colors of both themes?")
        confirmText: Theme.tr("Сбросить", "Reset")
        onConfirmed: App.settings.theme_colors = ""
    }

    // A card with the swatches and the chosen one's name under it.
    component SwatchCard: Rectangle {
        id: card
        property string caption
        default property alias swatches: flow.data
        width: parent ? parent.width : 0
        height: flow.implicitHeight + captionLabel.implicitHeight + 40
        radius: Theme.cardRadius
        color: Theme.tile
        Flow {
            id: flow
            x: 16; y: 14
            width: parent.width - 32
            spacing: 8
        }
        LText {
            id: captionLabel
            x: 20
            anchors.top: flow.bottom
            anchors.topMargin: 10
            width: parent.width - 40
            text: card.caption
            color: Theme.inkMuted
        }
    }

    // A round swatch: one colour, two halves or a diagonal mix; a ring and a tick when chosen.
    component Swatch: Item {
        id: swatch
        property bool selected: false
        property string fill: "#808080"
        property var halves: []
        property var mixOf: []
        // Direction of the mix (CSS degrees: the default 135 runs from the top left corner).
        property int mixAngle: 135
        // Turns the icon and keeps it when selected (the ring shows the choice); -1 = a tick when selected.
        property int iconRotation: -1
        property string icon
        property string tooltip
        signal clicked()
        width: 44; height: 44

        Rectangle {
            anchors.fill: parent
            radius: width / 2
            color: "transparent"
            border.width: 2
            border.color: Theme.primary
            opacity: swatch.selected ? 1 : mouse.containsMouse ? 0.35 : 0
            Behavior on opacity { NumberAnimation { duration: 150 } }
        }
        Rectangle {
            id: disc
            anchors.centerIn: parent
            width: swatch.selected ? 34 : 40
            height: width
            radius: width / 2
            color: swatch.fill
            clip: true
            Behavior on width { NumberAnimation { duration: 160; easing.type: Easing.OutCubic } }
            border.width: 1
            border.color: Theme.alpha(Theme.outline, 0.25)
            Rectangle {
                visible: swatch.halves.length === 2
                anchors.fill: parent
                radius: width / 2
                rotation: 45
                gradient: Gradient {
                    orientation: Gradient.Horizontal
                    GradientStop { position: 0; color: swatch.halves[0] || "black" }
                    GradientStop { position: 0.499; color: swatch.halves[0] || "black" }
                    GradientStop { position: 0.501; color: swatch.halves[1] || "white" }
                    GradientStop { position: 1; color: swatch.halves[1] || "white" }
                }
            }
            Rectangle {
                visible: swatch.mixOf.length === 2
                anchors.fill: parent
                radius: width / 2
                rotation: swatch.mixAngle - 90
                gradient: Gradient {
                    orientation: Gradient.Horizontal
                    GradientStop { position: 0; color: swatch.mixOf[0] || "black" }
                    GradientStop { position: 1; color: swatch.mixOf[1] || "black" }
                }
            }
            MorphIcon {
                anchors.centerIn: parent
                width: 18; height: 18
                visible: swatch.selected || swatch.icon.length > 0
                icon: swatch.selected && swatch.iconRotation < 0 ? "Check" : swatch.icon
                rotation: Math.max(0, swatch.iconRotation)
                readonly property string under: swatch.mixOf.length === 2 ? swatch.mixOf[0] : swatch.halves.length === 2 ? swatch.halves[1] : swatch.fill
                color: Palette.luminance(under) > 0.45 ? "#1B1B1B" : "#FFFFFF"
            }
        }
        MouseArea {
            id: mouse
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            onClicked: swatch.clicked()
        }
        Tip {
            visible: swatch.tooltip.length > 0 && mouse.containsMouse
            text: swatch.tooltip
        }
    }
}
