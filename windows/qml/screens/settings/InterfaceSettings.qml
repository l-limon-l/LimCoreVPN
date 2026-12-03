import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Настройки интерфейса", "Interface settings")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings

    SectionLabel { text: Theme.tr("Выберите масштаб интерфейса", "Interface scale") }
    Group {
        DropdownRow {
            title: Theme.tr("Масштаб интерфейса", "Interface scale")
            options: [75, 90, 100, 110, 125, 150, 175, 200]
            current: page.s.desktop_ui_scale
            labelOf: (v) => v + "%"
            onPicked: (v) => page.s.desktop_ui_scale = v
        }
    }
    Hint { text: Theme.tr("Масштаб применяется сразу. Быстро сменить масштаб: Ctrl + колесо мыши.", "Applies immediately. Ctrl + mouse wheel changes it quickly.") }

    SectionLabel { text: Theme.tr("Выберите графический бэкенд", "Graphics backend") }
    Group {
        DropdownRow {
            title: Theme.tr("Графический бэкенд", "Graphics backend")
            options: Qt.platform.os === "windows" ? ["DEFAULT", "DIRECT3D", "OPENGL", "SOFTWARE"] : ["DEFAULT", "OPENGL", "SOFTWARE"]
            current: page.s.desktop_render_api
            labelOf: (v) => v === "DIRECT3D" ? "Direct3D" : v === "OPENGL" ? "OpenGL" : v === "SOFTWARE" ? Theme.tr("Без ускорения (ЦП)", "Software (CPU)") : Theme.tr("По умолчанию", "Default")
            onPicked: (v) => page.s.desktop_render_api = v
        }
    }
    Hint {
        text: Theme.tr("Выберите другой графический бэкенд, если у вас возникают проблемы с отрисовкой. Отрисовка без аппаратного ускорения (на ЦП) значительно медленнее, но иногда помогает решить проблемы с отображением. Применяется после перезапуска.",
                       "Pick another backend if the window draws wrong. Software rendering is much slower but sometimes helps. Applies after a restart.")
    }

    // C6: Linux only, the window system Qt draws through; read at start.
    SectionLabel { visible: Qt.platform.os === "linux"; text: Theme.tr("Плагин платформы", "Platform plugin") }
    Group {
        visible: Qt.platform.os === "linux"
        DropdownRow {
            title: Theme.tr("Плагин платформы", "Platform plugin")
            options: ["DEFAULT", "XCB", "WAYLAND"]
            current: page.s.desktop_qpa
            labelOf: (v) => v === "XCB" ? "X11 (XCB)" : v === "WAYLAND" ? "Wayland" : Theme.tr("По умолчанию", "Default")
            onPicked: (v) => {
                if (v === page.s.desktop_qpa) return
                page.s.desktop_qpa = v
                restartDialog.open()
            }
        }
    }
    Hint {
        visible: Qt.platform.os === "linux"
        text: Theme.tr("По умолчанию на Wayland окна идут через XWayland: так меню трея и окна встают на свои места. Wayland — окна размещает сам рабочий стол. Если выбранного нет в сеансе, остаётся вариант по умолчанию. Применяется после перезапуска.",
                       "By default a Wayland desktop gets the windows through XWayland, so the tray menu and windows land where they should. Wayland lets the desktop place them. A choice this session lacks falls back to the default. Applies after a restart.")
    }

    SectionLabel { text: Theme.tr("Окно", "Window") }
    Group {
        SwitchRow {
            title: Theme.tr("Сворачивать в трей при закрытии", "Close to tray")
            checked: page.s.desktop_close_to_tray
            onToggled: (v) => page.s.desktop_close_to_tray = v
        }
        SwitchRow {
            title: Theme.tr("Показывать статистику на главном окне", "Statistics on the main window")
            subtitle: Theme.tr("Трафик за подключение, память приложения и ядра, текущий IP", "Traffic of the connection, memory of the app and core, current IP")
            checked: page.s.main_stats
            onToggled: (v) => page.s.main_stats = v
        }
        SwitchRow {
            title: Theme.tr("Системная рамка окна", "System window frame")
            subtitle: Theme.tr("Заголовок и рамка системы вместо собственных", "The system's title bar and frame instead of LimCore's")
            checked: page.s.desktop_system_frame
            onToggled: (v) => page.s.desktop_system_frame = v
        }
    }

    ConfirmDialog {
        id: restartDialog
        title: Theme.tr("Требуется перезапуск", "Restart required")
        text: Theme.tr("Плагин платформы сменится после перезапуска LimCore. Подключение восстановится само.",
                       "The platform plugin changes when LimCore restarts. The connection comes back by itself.")
        confirmText: Theme.tr("Перезапустить", "Restart")
        onConfirmed: App.restart()
    }
}
