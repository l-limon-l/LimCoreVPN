import QtQuick
import LimCore
import "../../Palette.js" as Palette

Page {
    id: page
    readonly property string mode: App.settings.meme_face_color
    readonly property bool changed: String(Palette.writeMemeColors(Theme.memeOwnColors)) !== Palette.writeMemeColors(Palette.MEME_ORIGINAL)
    readonly property var parts: [Theme.tr("Лицо", "Face"), Theme.tr("Глаза, брови и рот", "Eyes, brows and mouth"),
        Theme.tr("Рука 🤔", "Hand 🤔"), Theme.tr("Очки 😎", "Glasses 😎"), Theme.tr("Перчатка 😎", "Glove 😎")]
    function setPart(index, color) {
        const colors = Theme.memeOwnColors.slice()
        colors[index] = color
        App.settings.meme_colors = Palette.writeMemeColors(colors)
    }

    title: Theme.tr("Мем-настройки", "Meme settings")
    parentTitle: Theme.tr("Настройки", "Settings")
    SectionLabel { text: Theme.tr("Мем-настройки", "Meme settings") }
    Group {
        SwitchRow {
            title: Theme.tr("🤔 при проверке задержки", "🤔 in delay tests")
            subtitle: Theme.tr("Пока идёт замер, вместо шара крутится задумчивый смайлик.", "While delays are measured the thinking emoji spins instead of the orb.")
            checked: App.settings.meme_ping_face
            onToggled: (v) => App.settings.meme_ping_face = v
        }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Лицо «хмм» в трее", "Hmm face in the system tray")
            subtitle: Theme.tr("Выключено: в трее щит. Зелёный цвет означает, что VPN подключён.", "Off: the tray shows the shield. Green means the VPN is connected.")
            checked: App.settings.meme_tile_face
            onToggled: (v) => App.settings.meme_tile_face = v
        }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("😎 на кнопке подключения", "😎 on the connection button")
            subtitle: Theme.tr("При включённом VPN вместо щита показывается анимированный смайлик.", "Show an animated emoji instead of the shield while the VPN is connected.")
            checked: App.settings.meme_connected_face
            onToggled: (v) => App.settings.meme_connected_face = v
        }
    }
    SectionLabel { text: Theme.tr("Цвета смайликов", "Emoji colours") }
    Row {
        bottomPadding: 12
        spacing: 16
        MemeFace { width: 72; height: 72 }
        MemeFace { width: 72; height: 72; cool: true }
    }
    Group {
        RadioRow {
            title: Theme.tr("Родные цвета", "Original colours")
            selected: page.mode !== "THEME" && page.mode !== "CUSTOM"
            onClicked: App.settings.meme_face_color = "ORIGINAL"
        }
        RowDivider {}
        RadioRow {
            title: Theme.tr("Цвет темы", "Theme colour")
            selected: page.mode === "THEME"
            onClicked: App.settings.meme_face_color = "THEME"
        }
        RowDivider {}
        RadioRow {
            title: Theme.tr("Свои цвета", "Own colours")
            selected: page.mode === "CUSTOM"
            onClicked: App.settings.meme_face_color = "CUSTOM"
        }
    }
    Hint {
        text: Theme.tr("«Цвет темы» раскрашивает смайлики в цвета темы («Настройки → Цвета»). «Свои цвета» — свой цвет для каждой части.",
                       "“Theme colour” paints the emoji in the theme's colours (Settings → Colors). “Own colours” lets you choose a colour for each part.")
    }
    Item { width: 1; height: 8; visible: page.mode === "CUSTOM" }
    Group {
        visible: page.mode === "CUSTOM"
        Repeater {
            model: page.parts
            Column {
                id: part
                required property string modelData
                required property int index
                readonly property string current: Theme.memeOwnColors[index]
                readonly property string original: Palette.MEME_ORIGINAL[index]
                width: parent.width
                RowDivider { visible: part.index > 0 }
                SettingRow {
                    title: part.modelData
                    clickable: true
                    onClicked: picker.openFor(part.modelData, part.current, false, part.original,
                                              (c) => page.setPart(part.index, c),
                                              part.current !== part.original ? () => page.setPart(part.index, part.original) : null)
                    ColorChip { anchors.verticalCenter: parent ? parent.verticalCenter : undefined; color: part.current }
                }
            }
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Вернуть родные цвета", "Back to original colours")
            opens: false
            enabled: page.changed
            clickable: page.changed
            onClicked: App.settings.meme_colors = ""
        }
    }
    ColorPickerDialog { id: picker }
}
