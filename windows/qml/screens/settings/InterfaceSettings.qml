import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Окно и масштаб", "Window and scale")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings

    SectionLabel { text: Theme.tr("Окно", "Window") }
    Group {
        DropdownRow {
            title: Theme.tr("Масштаб интерфейса", "Interface scale")
            subtitle: Theme.tr("Меняйте масштаб с помощью Ctrl и колеса мыши.", "Use Ctrl and the mouse wheel to zoom.")
            options: [75, 90, 100, 110, 125, 150, 175, 200]
            current: page.s.desktop_ui_scale
            labelOf: (v) => v + "%"
            onPicked: (v) => page.s.desktop_ui_scale = v
        }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Сворачивать в трей при закрытии", "Close to tray")
            checked: page.s.desktop_close_to_tray
            onToggled: (v) => page.s.desktop_close_to_tray = v
        }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Статистика на главном экране", "Statistics on the main screen")
            subtitle: Theme.tr("Трафик за сеанс, расход памяти и текущий IP-адрес", "Session traffic, memory usage and current IP address")
            checked: page.s.main_stats
            onToggled: (v) => page.s.main_stats = v
        }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Уменьшить движение", "Reduce motion")
            subtitle: Theme.tr("Убрать сдвиги страниц, волны вокруг кнопки и анимацию сворачивания.", "Skip page slides, connection waves and list folding animations.")
            checked: page.s.desktop_reduce_motion
            onToggled: (v) => page.s.desktop_reduce_motion = v
        }
        RowDivider {}
        SwitchRow {
            title: Theme.tr("Системная рамка и заголовок", "System frame and title bar")
            checked: page.s.desktop_system_frame
            onToggled: (v) => page.s.desktop_system_frame = v
        }
    }

    SectionLabel { text: Theme.tr("Отображение", "Rendering") }
    Group {
        DropdownRow {
            title: Theme.tr("Графический режим", "Graphics mode")
            subtitle: Theme.tr("Если окно отображается с ошибками, попробуйте другой режим. Без ускорения интерфейс может работать медленнее.",
                               "Try a different mode if the window draws incorrectly. Software rendering can be slower.")
            options: Qt.platform.os === "windows" ? ["DEFAULT", "DIRECT3D", "OPENGL", "SOFTWARE"] : ["DEFAULT", "OPENGL", "SOFTWARE"]
            current: page.s.desktop_render_api
            labelOf: (v) => v === "DIRECT3D" ? "Direct3D" : v === "OPENGL" ? "OpenGL" : v === "SOFTWARE" ? Theme.tr("Без ускорения", "Software") : Theme.tr("Автоматически", "Automatic")
            onPicked: (v) => page.s.desktop_render_api = v
        }
        RowDivider { visible: Qt.platform.os === "linux" }
        DropdownRow {
            visible: Qt.platform.os === "linux"
            title: Theme.tr("Оконная система", "Window system")
            subtitle: Theme.tr("В сеансе Wayland по умолчанию используется XWayland. Недоступный вариант заменится автоматически.",
                               "Wayland sessions use XWayland by default. An unavailable option falls back to the default.")
            options: ["DEFAULT", "XCB", "WAYLAND"]
            current: page.s.desktop_qpa
            labelOf: (v) => v === "XCB" ? "X11 (XCB)" : v === "WAYLAND" ? "Wayland" : Theme.tr("Автоматически", "Automatic")
            onPicked: (v) => {
                if (v === page.s.desktop_qpa) return
                page.s.desktop_qpa = v
                restartDialog.open()
            }
        }
    }
    Hint { text: Theme.tr("Настройки отображения применятся при следующем запуске LimCore.", "Rendering changes take effect the next time you start LimCore.") }

    ConfirmDialog {
        id: restartDialog
        title: Theme.tr("Перезапустить LimCore?", "Restart LimCore?")
        text: Theme.tr("Оконная система изменится после перезапуска. Если вы подключены, соединение на время прервётся.",
                       "The window system changes after a restart. An active connection will be interrupted briefly.")
        confirmText: Theme.tr("Перезапустить", "Restart")
        onConfirmed: App.restart()
    }
}
