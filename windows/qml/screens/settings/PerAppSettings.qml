import QtQuick
import QtQuick.Dialogs
import LimCore

// Per-app proxy (Happ's "Настройки прокси для приложений"). A program is matched by its full
// path or only by its file name (Xray's process rules take both); each can be switched in its
// details, as in Happ.
Page {
    id: page
    title: Theme.tr("Настройки прокси для приложений", "Per-app proxy")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property var apps: (s.per_app_packages || []).slice()

    function nameOf(entry) { return entry.indexOf("/") >= 0 ? entry.substring(entry.lastIndexOf("/") + 1) : entry }
    function store(list) {
        s.per_app_packages = list
        App.connection.reconnectIfActive()
    }
    function setMode(mode) {
        s.per_app_mode = mode
        App.connection.reconnectIfActive()
    }
    function add(entry) {
        if (!entry || apps.some((a) => a.toLowerCase() === entry.toLowerCase())) return
        store(apps.concat([entry]))
    }
    function replace(old, entry) { store(apps.map((a) => a === old ? entry : a)) }
    function remove(entry) { store(apps.filter((a) => a !== entry)) }

    SectionLabel { text: Theme.tr("Режим маршрутизации трафика", "Traffic routing mode") }
    Group {
        RadioRow {
            title: Theme.tr("Системные настройки", "System default")
            subtitle: Theme.tr("Маршрутизация по приложениям отключена. Ко всем приложениям применяются общие настройки туннеля.", "Per-app routing is off: every app follows the tunnel settings.")
            selected: page.s.per_app_mode === "OFF"
            onClicked: page.setMode("OFF")
        }
        RowDivider {}
        RadioRow {
            title: Theme.tr("Прямое подключение для выбранных приложений", "Direct connection for selected apps")
            subtitle: Theme.tr("Трафик выбранных приложений идёт в обход VPN-туннеля, напрямую в интернет. Остальные приложения по-прежнему идут через прокси.", "The chosen apps go straight to the internet; the rest go through the proxy.")
            selected: page.s.per_app_mode === "BYPASS"
            onClicked: page.setMode("BYPASS")
        }
        RowDivider {}
        RadioRow {
            title: Theme.tr("Прокси только для выбранных приложений", "Proxy only for selected apps")
            subtitle: Theme.tr("Через VPN-туннель идёт только трафик выбранных приложений. Все остальные приложения подключаются напрямую.", "Only the chosen apps use the tunnel; everything else connects directly.")
            selected: page.s.per_app_mode === "ON"
            onClicked: page.setMode("ON")
        }
    }

    SectionLabel {
        text: Theme.tr("Выбранные приложения", "Selected apps")
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Добавить", "Add")
            onClicked: addMenu.open()
            AppMenu {
                id: addMenu
                x: more.width - width
                MenuEntry { text: Theme.tr("Добавить запущенное приложение", "Add a running app"); icon: "Activity"; onTriggered: { addMenu.close(); picker.open() } }
                MenuEntry { text: Theme.tr("Обзор…", "Browse…"); icon: "FileText"; onTriggered: { addMenu.close(); fileDialog.open() } }
            }
        }
    }
    Group {
        Repeater {
            model: page.apps
            Column {
                required property string modelData
                width: parent ? parent.width : 0
                NavRow {
                    title: page.nameOf(modelData)
                    subtitle: modelData.indexOf("/") >= 0 ? modelData : Theme.tr("По имени", "By name")
                    onClicked: details.openFor(modelData)
                }
                RowDivider {}
            }
        }
        NavRow { title: Theme.tr("Добавить…", "Add…"); onClicked: picker.open() }
    }
    Hint {
        text: Theme.tr("«По пути» совпадает с полным путём программы, «По имени» — только с именем файла, где бы он ни лежал. Работает во всех режимах; в режиме системного прокси — только для приложений, которые им пользуются.",
                       "'By path' matches the full path of the program, 'By name' only its file name wherever it is. Works in every mode; with the system proxy only for apps that use it.")
    }

    FileDialog {
        id: fileDialog
        title: Theme.tr("Выберите программу", "Select executable")
        nameFilters: [Theme.tr("Программы (*.exe)", "Executable files (*.exe)"), Theme.tr("Все файлы (*)", "All files (*)")]
        onAccepted: page.add(App.filePath(selectedFile))
    }

    // Happ's "App Details": name, path, how it's matched, removing it.
    Dialog {
        id: details
        property string entry
        property string path
        title: Theme.tr("Сведения о приложении", "App details")
        cardWidth: 520
        function openFor(e) {
            entry = e
            path = e.indexOf("/") >= 0 ? e : ""
            if (!path) {
                // A name only: its path if it's running now, so it can be matched by path again.
                const found = App.runningProcesses().find((p) => p.name.toLowerCase() === e.toLowerCase() && p.path.length)
                path = found ? found.path : ""
            }
            open()
        }
        readonly property bool byPath: entry.indexOf("/") >= 0
        Group {
            NavRow { clickable: false; title: Theme.tr("Имя", "Name"); value: page.nameOf(details.entry) }
            RowDivider {}
            NavRow { clickable: false; title: Theme.tr("Путь", "Path"); value: details.path.length ? details.path : "—" }
            RowDivider {}
            DropdownRow {
                title: Theme.tr("Режим сопоставления", "Match mode")
                options: details.path.length ? ["path", "name"] : ["name"]
                current: details.byPath ? "path" : "name"
                labelOf: (v) => v === "path" ? Theme.tr("По пути", "By path") : Theme.tr("По имени", "By name")
                boxWidth: 160
                onPicked: (v) => {
                    const next = v === "path" ? details.path : page.nameOf(details.entry)
                    page.replace(details.entry, next)
                    details.entry = next
                }
            }
        }
        LText {
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: Theme.inkMuted
            text: Theme.tr("«По пути» совпадает с полным путём программы. «По имени» — только с именем файла, где бы он ни находился.",
                           "'By path' matches the full executable path. 'By name' matches only the file name, regardless of location.")
        }
        buttons: [
            TextAction { text: Theme.tr("Удалить из списка", "Remove from list"); onClicked: { page.remove(details.entry); details.close() } },
            PrimaryButton { text: Theme.tr("Готово", "Done"); onClicked: details.close() }
        ]
    }

    // Happ's "Select App": running programs, apps with windows first, then background ones.
    Dialog {
        id: picker
        title: Theme.tr("Выберите приложение", "Select app")
        cardWidth: 560
        property var processes: []
        property bool loading: true
        onAboutToShow: {
            loading = true
            filter.input.text = ""
            Qt.callLater(() => { processes = App.runningProcesses(); loading = false })
        }
        readonly property var shown: processes.filter((p) => {
            const q = filter.input.text.trim().toLowerCase()
            return q.length === 0 || p.name.toLowerCase().indexOf(q) >= 0 || p.path.toLowerCase().indexOf(q) >= 0
        })
        InlineField {
            id: filter
            width: parent.width
            placeholder: Theme.tr("Поиск по имени или пути…", "Search by name or path…")
        }
        ListView {
            width: parent.width
            height: 340
            clip: true
            model: picker.shown.filter((p) => p.app).concat(picker.shown.filter((p) => !p.app))
            delegate: Column {
                id: processRow
                required property var modelData
                required property int index
                width: ListView.view.width
                // Happ's two groups: apps with a window, then background processes.
                readonly property var previous: index > 0 ? ListView.view.model[index - 1] : null
                LText {
                    visible: processRow.index === 0 || (processRow.previous && processRow.previous.app !== processRow.modelData.app)
                    height: visible ? 30 : 0
                    verticalAlignment: Text.AlignVCenter
                    text: processRow.modelData.app ? Theme.tr("Приложения", "Apps") : Theme.tr("Фоновые процессы", "Background processes")
                    font.weight: Font.DemiBold
                    color: Theme.inkMuted
                }
                NavRow {
                    title: processRow.modelData.name
                    subtitle: processRow.modelData.path
                    onClicked: {
                        picker.close()
                        page.add(processRow.modelData.path.length ? processRow.modelData.path : processRow.modelData.name)
                    }
                }
            }
            header: LText {
                visible: picker.loading || picker.shown.length === 0
                height: visible ? 40 : 0
                text: picker.loading ? Theme.tr("Загрузка процессов…", "Loading processes…") : Theme.tr("Подходящих процессов нет", "No matching processes found")
                color: Theme.inkMuted
                verticalAlignment: Text.AlignVCenter
            }
        }
        buttons: [ TextAction { text: Theme.tr("Отмена", "Cancel"); onClicked: picker.close() } ]
    }
}
