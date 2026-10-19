import QtQuick
import LimCore

Page {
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
}
