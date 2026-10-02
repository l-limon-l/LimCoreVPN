import QtQuick
import QtQuick.Dialogs
import LimCore

// Per-app proxy (Happ's "Настройки прокси для приложений"), matched by executable name.
Page {
    id: page
    title: Theme.tr("Настройки прокси для приложений", "Per-app proxy")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property var apps: {
        const list = (s.per_app_packages || []).slice()
        list.sort((a, b) => a.toLowerCase().localeCompare(b.toLowerCase()))
        return list
    }
    function setMode(mode) {
        s.per_app_mode = mode
        App.connection.reconnectIfActive()
    }
    function addApp(exe) {
        if (!exe || page.apps.indexOf(exe) >= 0) return
        s.per_app_packages = page.apps.concat([exe])
        App.connection.reconnectIfActive()
    }
    function removeApp(exe) {
        s.per_app_packages = page.apps.filter((a) => a !== exe)
        App.connection.reconnectIfActive()
    }

    SectionLabel { text: Theme.tr("Режим маршрутизации трафика", "Traffic routing mode") }
    Group {
        RadioRow {
            title: Theme.tr("Системные настройки", "System settings")
            subtitle: Theme.tr("Маршрутизация по приложениям отключена. Ко всем приложениям применяются общие настройки туннеля.", "Per-app routing is off: every app follows the tunnel settings.")
            selected: page.s.per_app_mode === "OFF"
            onClicked: page.setMode("OFF")
        }
        RowDivider {}
        RadioRow {
            title: Theme.tr("Прямое подключение для выбранных приложений", "Direct for the chosen apps")
            subtitle: Theme.tr("Трафик выбранных приложений идёт в обход VPN-туннеля, напрямую в интернет. Остальные приложения по-прежнему идут через прокси.", "The chosen apps go straight to the internet; the rest go through the proxy.")
            selected: page.s.per_app_mode === "BYPASS"
            onClicked: page.setMode("BYPASS")
        }
        RowDivider {}
        RadioRow {
            title: Theme.tr("Прокси только для выбранных приложений", "Proxy only for the chosen apps")
            subtitle: Theme.tr("Через VPN-туннель идёт только трафик выбранных приложений. Все остальные приложения подключаются напрямую.", "Only the chosen apps use the tunnel; everything else connects directly.")
            selected: page.s.per_app_mode === "ON"
            onClicked: page.setMode("ON")
        }
    }

    SectionLabel {
        text: Theme.tr("Выбранные приложения", "Chosen apps")
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Добавить", "Add")
            onClicked: addMenu.open()
            AppMenu {
                id: addMenu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Из списка процессов", "From running processes")
                    icon: "Activity"
                    onTriggered: { addMenu.close(); picker.open() }
                }
                MenuEntry {
                    text: Theme.tr("Выбрать…", "Choose…")
                    icon: "FileText"
                    onTriggered: { addMenu.close(); fileDialog.open() }
                }
            }
        }
    }
    Group {
        Repeater {
            model: page.apps
            Column {
                required property string modelData
                width: parent ? parent.width : 0
                SettingRow {
                    title: modelData
                    IconButton {
                        icon: "Trash"
                        tooltip: Theme.tr("Убрать", "Remove")
                        onClicked: page.removeApp(modelData)
                    }
                }
                RowDivider {}
            }
        }
        NavRow { title: Theme.tr("Добавить…", "Add…"); onClicked: picker.open() }
    }
    Hint {
        text: Theme.tr("Приложения узнаются по имени исполняемого файла (например, chrome.exe). Работает во всех режимах; в режиме системного прокси — только для приложений, которые им пользуются.",
                       "Apps are matched by their executable name (e.g. chrome.exe). Works in every mode; with the system proxy only for apps that use it.")
    }

    FileDialog {
        id: fileDialog
        title: "LimCore"
        nameFilters: ["*.exe"]
        onAccepted: page.addApp(App.fileName(selectedFile))
    }

    // Programs running now, by executable name.
    Dialog {
        id: picker
        title: Theme.tr("Из списка процессов", "From running processes")
        property var names: []
        onAboutToShow: {
            names = App.runningProcesses()
            filter.input.text = ""
        }
        InlineField {
            id: filter
            width: parent.width
            placeholder: Theme.tr("Поиск", "Search")
        }
        ListView {
            width: parent.width
            height: 320
            clip: true
            model: picker.names.filter((n) => filter.input.text.length === 0 || n.toLowerCase().indexOf(filter.input.text.toLowerCase()) >= 0)
            delegate: NavRow {
                required property string modelData
                width: ListView.view.width
                title: modelData
                onClicked: {
                    picker.close()
                    page.addApp(modelData)
                }
            }
        }
        buttons: [ TextAction { text: Theme.tr("Закрыть", "Close"); onClicked: picker.close() } ]
    }
}
