import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Dialogs
import LimCore

// Per-app proxy (Happ's "Прокси для приложений"). A program is matched by its full
// path or only by its file name (Xray's process rules take both); each can be switched in its
// details, as in Happ.
Page {
    id: page
    title: Theme.tr("Прокси для приложений", "Per-app proxy")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property var apps: (s.per_app_packages || []).slice()
    // B7: programs whose connections always fail, whatever the mode.
    readonly property var blocked: (s.per_app_block || []).slice()
    // Which list the picker, the file dialog and the details work on: "main" or "block".
    property string target: "main"
    readonly property var current: target === "block" ? blocked : apps

    function nameOf(entry) { return entry.indexOf("/") >= 0 ? entry.substring(entry.lastIndexOf("/") + 1) : entry }
    function nativePath(path) { return Qt.platform.os === "windows" ? path.replace(/\//g, "\\") : path }
    function sameEntry(a, b) { return Qt.platform.os === "windows" ? a.toLowerCase() === b.toLowerCase() : a === b }
    function alreadySelected() {
        App.showMessage(Theme.tr("Это приложение уже есть в списке", "This app is already on the list"))
    }
    readonly property var assignments: {
        try { return JSON.parse(s.per_app_servers || "{}") || {} } catch (e) { return {} }
    }
    function assign(entry, id) {
        const next = Object.assign({}, assignments)
        if (id) next[entry] = id
        else delete next[entry]
        s.per_app_servers = JSON.stringify(next)
    }
    function store(list) {
        if (target === "block") s.per_app_block = list
        else {
            const next = {}
            for (const app of list) if (assignments[app]) next[app] = assignments[app]
            s.per_app_servers = JSON.stringify(next)
            s.per_app_packages = list
        }
    }
    function setMode(mode) { s.per_app_mode = mode }
    function add(entry) {
        if (!entry) return
        if (current.some((a) => sameEntry(a, entry))) return alreadySelected()
        store(current.concat([entry]))
        if (target === "block") App.showMessage(Theme.tr("Приложение заблокировано", "App blocked"))
    }
    function replace(old, entry) {
        if (old === entry) return true
        if (current.some((a) => a !== old && sameEntry(a, entry))) {
            alreadySelected()
            return false
        }
        const id = assignments[old]
        store(current.map((a) => a === old ? entry : a))
        if (target === "main" && id) assign(entry, id)
        return true
    }
    function remove(entry) { store(current.filter((a) => a !== entry)) }

    // C12: the TUN provider can't take the rules on this page.
    readonly property string limit: App.perAppLimit(s.desktop_tunnel_mode, s.desktop_tun_provider, s.desktop_tun_custom)
    Hint {
        visible: page.limit === "provider" || page.limit === "custom"
        color: Theme.pingBad
        text: page.limit === "provider"
              ? Theme.tr("Недоступно для выбранного провайдера TUN: у tun2proxy нет правил по программам. Выберите Xray TUN или Sing-box в «Дополнительных настройках → TUN».",
                         "Unavailable with the chosen TUN provider: tun2proxy has no per-program rules. Choose Xray TUN or Sing-box in Advanced settings → TUN.")
              : Theme.tr("Недоступно при пользовательской конфигурации TUN: правила по программам задаёт она сама.",
                         "Unavailable with a custom TUN configuration: it sets the per-program rules itself.")
    }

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

    // Windows, TUN: Mullvad's split tunnel driver (as in Happ) takes programs out of the tunnel: in
    // "direct" the selected ones, in "proxy only" every other one.
    Item {
        width: parent.width
        height: 12
        visible: driverGroup.visible
    }
    Group {
        id: driverGroup
        visible: Qt.platform.os === "windows" && (page.s.per_app_mode === "BYPASS" || page.s.per_app_mode === "ON")
        SwitchRow {
            title: Theme.tr("Через драйвер ядра", "Through the kernel driver")
            subtitle: page.s.per_app_mode === "ON"
                ? Theme.tr("Остальные программы вообще не заходят в туннель: игры, звонки и торренты работают как без VPN. Без драйвера они идут напрямую через ядро LimCore, и онлайн-игры (например, GTA Online) могут выкидывать из сессии. Только в режиме TUN. Не работает одновременно с Happ или Mullvad VPN.",
                           "Other programs never enter the tunnel: games, calls and torrents work as without the VPN. Without the driver they go direct through LimCore's core, and online games (GTA Online, for one) may drop you from sessions. TUN mode only. Doesn't work alongside Happ or Mullvad VPN.")
                : Theme.tr("Трафик выбранных программ вообще не заходит в туннель: меньше задержка, игры и UDP работают как без VPN. Только в режиме TUN и только для программ, выбранных по пути. Не работает одновременно с Happ или Mullvad VPN.",
                           "The apps' traffic never enters the tunnel: lower latency, games and UDP work as without the VPN. TUN mode only, for apps chosen by path. Doesn't work alongside Happ or Mullvad VPN.")
            checked: page.s.per_app_driver
            onToggled: (v) => page.s.per_app_driver = v
        }
    }

    SectionLabel {
        text: Theme.tr("Выбранные приложения", "Selected apps")
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: moreMenu.toggle()
            AppMenu {
                id: moreMenu
                x: more.width - width
                MenuEntry { text: Theme.tr("Из списка процессов", "From running processes"); icon: "Activity"; onTriggered: { moreMenu.close(); page.target = "main"; picker.open() } }
                MenuEntry { text: Theme.tr("Выбрать…", "Browse…"); icon: "FileText"; onTriggered: { moreMenu.close(); page.target = "main"; fileDialog.open() } }
                MenuDivider {}
                MenuEntry {
                    text: Theme.tr("Очистить список", "Clear the list")
                    icon: "Trash"
                    danger: true
                    enabled: page.apps.length > 0
                    onTriggered: { moreMenu.close(); page.target = "main"; clearConfirm.open() }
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
                AppRow {
                    name: page.nameOf(modelData)
                    path: modelData.indexOf("/") >= 0 ? modelData : ""
                    subtitle: modelData.indexOf("/") >= 0 ? page.nativePath(modelData) : Theme.tr("По имени", "By name")
                    onClicked: { page.target = "main"; details.openFor(modelData) }
                }
                RowDivider {}
            }
        }
        // Happ's "Добавить…": a menu at the click with the process list and a file dialog.
        AppRow {
            id: addRow
            objectName: "addApplication"
            name: Theme.tr("Добавить…", "Add…")
            glyph: "SquarePlus"
            muted: true
            onClicked: (x) => {
                addMenu.x = Math.min(x, addRow.width - addMenu.width)
                addMenu.toggle()
            }
            AppMenu {
                id: addMenu
                y: addRow.height - 8
                minWidth: 220
                MenuEntry { text: Theme.tr("Из списка процессов", "From running processes"); onTriggered: { addMenu.close(); page.target = "main"; picker.open() } }
                MenuDivider {}
                MenuEntry { text: Theme.tr("Выбрать…", "Browse…"); onTriggered: { addMenu.close(); page.target = "main"; fileDialog.open() } }
            }
        }
    }
    Hint {
        text: Theme.tr("«По пути» совпадает с полным путём программы, «По имени» — только с именем файла, где бы он ни лежал. Работает во всех режимах; в режиме системного прокси — только для приложений, которые им пользуются.",
                       "'By path' matches the full path of the program, 'By name' only its file name wherever it is. Works in every mode; with the system proxy only for apps that use it.")
    }

    SectionLabel { text: Theme.tr("Заблокированные приложения", "Blocked apps") }
    Group {
        Repeater {
            model: page.blocked
            Column {
                required property string modelData
                width: parent ? parent.width : 0
                AppRow {
                    name: page.nameOf(modelData)
                    path: modelData.indexOf("/") >= 0 ? modelData : ""
                    subtitle: modelData.indexOf("/") >= 0 ? page.nativePath(modelData) : Theme.tr("По имени", "By name")
                    onClicked: { page.target = "block"; details.openFor(modelData) }
                }
                RowDivider {}
            }
        }
        AppRow {
            id: blockAddRow
            objectName: "addBlockedApplication"
            name: Theme.tr("Добавить…", "Add…")
            glyph: "SquarePlus"
            muted: true
            onClicked: (x) => {
                blockAddMenu.x = Math.min(x, blockAddRow.width - blockAddMenu.width)
                blockAddMenu.toggle()
            }
            AppMenu {
                id: blockAddMenu
                y: blockAddRow.height - 8
                minWidth: 220
                MenuEntry { text: Theme.tr("Из списка процессов", "From running processes"); onTriggered: { blockAddMenu.close(); page.target = "block"; picker.open() } }
                MenuDivider {}
                MenuEntry { text: Theme.tr("Выбрать…", "Browse…"); onTriggered: { blockAddMenu.close(); page.target = "block"; fileDialog.open() } }
            }
        }
    }
    Hint {
        text: Theme.tr("Соединения этих приложений блокируются и в туннеле, и при прямом подключении.",
                       "Connections of the programs on the block list always fail, in every mode, through the tunnel or direct.")
    }

    ConfirmDialog {
        id: clearConfirm
        title: Theme.tr("Очистить список?", "Clear the list?")
        text: Theme.tr("Все выбранные приложения будут удалены из списка.", "Every selected app is removed from the list.")
        confirmText: Theme.tr("Очистить", "Clear")
        onConfirmed: page.store([])
    }

    FileDialog {
        objectName: "importFilePicker"
        id: fileDialog
        title: Theme.tr("Выберите исполняемый файл", "Select an executable")
        nameFilters: Qt.platform.os === "windows" ? [Theme.tr("Исполняемые файлы (*.exe)", "Executable files (*.exe)"), Theme.tr("Все файлы (*)", "All files (*)")]
                                                  : [Theme.tr("Все файлы (*)", "All files (*)")]
        onAccepted: page.add(App.filePath(selectedFile))
    }

    // Happ's "App Details": name, path, how it's matched, removing it.
    Dialog {
        id: details
        property string entry
        property string path
        title: Theme.tr("Сведения о приложении", "App details")
        cardWidth: 520
        property var servers: []
        readonly property bool canAssign: page.target === "main" && page.s.per_app_mode === "ON"
            && page.s.desktop_tun_provider === "XRAY" && ["TUN", "MIXED"].indexOf(page.s.desktop_tunnel_mode) >= 0
        function openFor(e) {
            servers = canAssign ? App.serverEntries() : []
            entry = e
            path = e.indexOf("/") >= 0 ? e : ""
            open()
            if (!path) App.requestRunningProcesses()
        }
        readonly property bool byPath: entry.indexOf("/") >= 0
        Group {
            NavRow { clickable: false; title: Theme.tr("Имя", "Name"); value: page.nameOf(details.entry) }
            RowDivider {}
            NavRow { clickable: false; title: Theme.tr("Путь", "Path"); value: details.path.length ? page.nativePath(details.path) : "—" }
            RowDivider {}
            DropdownRow {
                visible: details.canAssign
                title: Theme.tr("Сервер", "Server")
                options: [""].concat(details.servers.map((p) => p.id))
                current: page.assignments[details.entry] || ""
                labelOf: (v) => {
                    if (!v) return Theme.tr("Текущий", "Current")
                    const p = details.servers.find((item) => item.id === v)
                    return p ? (p.flag + " " + p.name).trim() : Theme.tr("Удалён · текущий", "Removed · current")
                }
                boxWidth: 250
                onPicked: (v) => page.assign(details.entry, v)
            }
            RowDivider { visible: details.canAssign }
            DropdownRow {
                objectName: "matchApplication"
                title: Theme.tr("Режим сопоставления", "Match mode")
                options: details.path.length ? ["path", "name"] : ["name"]
                current: details.byPath ? "path" : "name"
                labelOf: (v) => v === "path" ? Theme.tr("По пути", "By path") : Theme.tr("По имени", "By name")
                boxWidth: 160
                onPicked: (v) => {
                    const next = v === "path" ? details.path : page.nameOf(details.entry)
                    if (page.replace(details.entry, next)) details.entry = next
                }
            }
        }
        LText {
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: Theme.inkMuted
            visible: details.canAssign
            text: Theme.tr("DNS использует основной маршрут. Если сервер удалён или конфигурации несовместимы, используется текущий сервер.",
                           "DNS uses the main route. Removed servers and incompatible configurations fall back to the current server.")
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

    Connections {
        target: App
        function onRunningProcessesReady(processes) {
            if (picker.loading) {
                picker.processes = processes
                picker.loading = false
            }
            if (details.visible && !details.byPath) {
                const found = processes.find((p) => p.path.length && page.sameEntry(p.name, details.entry))
                details.path = found ? found.path : ""
            }
        }
    }

    // Only the result is delivered on the UI thread.
    Dialog {
        id: picker
        title: Theme.tr("Выберите приложение", "Select an app")
        cardWidth: 640
        property var processes: []
        property bool loading: false
        onAboutToShow: {
            loading = true
            filter.input.text = ""
            processes = []
            App.requestRunningProcesses()
        }
        onClosed: loading = false
        onOpened: filter.input.forceActiveFocus()
        readonly property string searchText: filter.input.text.trim().toLowerCase()
        readonly property var shown: processes.filter((p) => {
            const q = picker.searchText
            return q.length === 0 || p.name.toLowerCase().indexOf(q) >= 0 || p.path.toLowerCase().indexOf(q) >= 0
        })
        InlineField {
            id: filter
            width: parent.width
            implicitHeight: 40
            placeholder: Theme.tr("Поиск по имени или пути…", "Search by name or path…")
        }
        Rectangle {
            width: parent.width
            height: 380
            radius: Theme.controlRadius
            color: "transparent"
            clip: true
            ListView {
                id: processList
                anchors.fill: parent
                clip: true
                boundsBehavior: Flickable.StopAtBounds
                model: picker.shown
                ScrollBar.vertical: ScrollBar {
                    contentItem: Rectangle {
                        implicitWidth: 4
                        radius: 2
                        color: Theme.alpha(Theme.ink, parent.hovered || parent.pressed ? 0.4 : 0.18)
                    }
                }
                delegate: Column {
                    id: processRow
                    required property var modelData
                    width: ListView.view.width - 12
                    AppRow {
                        name: processRow.modelData.name
                        path: processRow.modelData.path
                        subtitle: page.nativePath(processRow.modelData.path)
                        onClicked: {
                            picker.close()
                            page.add(processRow.modelData.path.length ? processRow.modelData.path : processRow.modelData.name)
                        }
                    }
                    RowDivider {}
                }
                header: LText {
                    visible: picker.loading || picker.shown.length === 0
                    height: visible ? 40 : 0
                    leftPadding: 16
                    text: picker.loading ? Theme.tr("Загрузка процессов…", "Loading processes…") : Theme.tr("Подходящих процессов нет", "No matching processes found")
                    color: Theme.inkMuted
                    verticalAlignment: Text.AlignVCenter
                }
            }
        }
        buttons: [ SecondaryButton { text: Theme.tr("Отмена", "Cancel"); onClicked: picker.close() } ]
    }
}
