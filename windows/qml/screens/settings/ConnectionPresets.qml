import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Профили подключения", "Connection profiles")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property var profiles: {
        try {
            const value = JSON.parse(s.connection_presets || "[]")
            return Array.isArray(value) ? value : []
        } catch (e) { return [] }
    }
    readonly property var ssids: {
        try {
            const list = JSON.parse(s.preset_ssids || "[]")
            return Array.isArray(list) ? list : []
        } catch (e) { return [] }
    }
    function addWifi() {
        const name = wifiInput.value
        if (!name || name.length > 32 || ssids.some((r) => r.ssid === name)) return invalid()
        s.preset_ssids = JSON.stringify(ssids.concat([{ssid: name, action: ""}]))
        wifiInput.value = ""
    }
    readonly property var names: profiles.map((p) => p.name)
    property string selected: ""
    readonly property int index: names.indexOf(selected)
    readonly property var choices: ["", "connect", "disconnect"].concat(names.map((n) => "profile/" + n))
    function label(v) {
        if (!v) return Theme.tr("Не менять", "Keep current")
        if (v === "connect") return Theme.tr("Подключить", "Connect")
        if (v === "disconnect") return Theme.tr("Отключить", "Disconnect")
        return v.substring(8)
    }
    function invalid() {
        App.showMessage(Theme.tr("Проверьте имя, сервер и настройки профиля", "Check the profile name, server and settings"))
    }
    function save(item, oldName) {
        if (item && (!item.name || item.name !== item.name.trim() || (names.includes(item.name) && item.name !== oldName)
                    || !App.applyPreset(item, true))) {
            invalid()
            return
        }
        const list = profiles.filter((p) => p.name !== oldName)
        if (item) list.push(item)
        s.connection_presets = JSON.stringify(list)
        selected = item ? item.name : ""
        if (oldName) {
            s.preset_ssids = JSON.stringify(ssids.map((r) => r.action === "profile/" + oldName
                ? {ssid: r.ssid, action: selected ? "profile/" + selected : ""} : r))
            for (const key of ["preset_wifi", "preset_mobile", "preset_other"])
                if (s[key] === "profile/" + oldName) s[key] = selected ? "profile/" + selected : ""
        }
        input.value = ""
    }

    SectionLabel { text: Theme.tr("Настройки подключения", "Connection settings") }
    Group {
        TextRow { id: input; title: Theme.tr("Имя профиля", "Profile name"); fieldWidth: 200 }
        RowDivider {}
        NavRow {
            title: Theme.tr("Сохранить текущие настройки", "Save current settings")
            onClicked: page.save(App.capturePreset(input.value.trim()), "")
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Импорт из буфера", "Import from clipboard")
            onClicked: {
                try {
                    const text = App.clipboardText()
                    if (text.length > 262144) return page.invalid()
                    const item = JSON.parse(text)
                    if (!item || typeof item.name !== "string") return page.invalid()
                    page.save(item, "")
                } catch (e) { page.invalid() }
            }
        }
    }
    Hint {
        text: Theme.tr("Профили содержат локальные идентификаторы серверов и пути приложений. Импортируйте JSON только из доверенных источников.",
                       "Profiles include local server IDs and application paths. Only import JSON from trusted sources.")
    }
    Group {
        visible: page.names.length > 0
        DropdownRow {
            title: Theme.tr("Профиль", "Profile")
            options: [""].concat(page.names)
            current: page.selected
            labelOf: (v) => v || Theme.tr("Выбрать", "Choose")
            onPicked: (v) => page.selected = v
        }
        Unfold {
            shown: page.index >= 0
            RowDivider {}
            NavRow {
                title: Theme.tr("Применить", "Apply")
                onClicked: {
                    if (!App.applyPreset(page.profiles[page.index], false)) page.invalid()
                    else App.showMessage(Theme.tr("Профиль применён", "Profile applied"))
                }
            }
            RowDivider {}
            NavRow {
                title: Theme.tr("Переименовать", "Rename")
                subtitle: Theme.tr("Введите новое имя в поле выше", "Enter the new name above")
                onClicked: page.save(Object.assign({}, page.profiles[page.index], {name: input.value.trim()}), page.selected)
            }
            RowDivider {}
            NavRow {
                title: Theme.tr("Скопировать JSON", "Copy JSON")
                onClicked: App.copyText(JSON.stringify(page.profiles[page.index]))
            }
            RowDivider {}
            NavRow { title: Theme.tr("Удалить", "Delete"); danger: true; onClicked: page.save(null, page.selected) }
        }
    }
    SectionLabel { text: Theme.tr("При смене типа сети", "When the network type changes") }
    Group {
        DropdownRow {
            title: "Wi-Fi"
            options: page.choices
            current: page.s.preset_wifi
            labelOf: (v) => page.label(v)
            onPicked: (v) => page.s.preset_wifi = v
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Мобильная сеть", "Cellular")
            options: page.choices
            current: page.s.preset_mobile
            labelOf: (v) => page.label(v)
            onPicked: (v) => page.s.preset_mobile = v
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Остальные сети", "Other networks")
            options: page.choices
            current: page.s.preset_other
            labelOf: (v) => page.label(v)
            onPicked: (v) => page.s.preset_other = v
        }
    }
    SectionLabel { text: Theme.tr("Сети Wi-Fi", "Wi-Fi networks") }
    Group {
        TextRow { id: wifiInput; title: "SSID"; fieldWidth: 200 }
        RowDivider {}
        NavRow { title: Theme.tr("Добавить сеть", "Add network"); onClicked: page.addWifi() }
    }
    Repeater {
        model: page.ssids
        Group {
            id: wifiRule
            required property var modelData
            DropdownRow {
                title: wifiRule.modelData.ssid
                options: page.choices
                current: wifiRule.modelData.action
                labelOf: (v) => page.label(v)
                onPicked: (v) => page.s.preset_ssids = JSON.stringify(page.ssids.map((r) =>
                    r.ssid === wifiRule.modelData.ssid ? {ssid: r.ssid, action: v} : r))
            }
            RowDivider {}
            NavRow {
                title: Theme.tr("Удалить правило", "Remove rule")
                danger: true
                onClicked: page.s.preset_ssids = JSON.stringify(page.ssids.filter((r) => r.ssid !== wifiRule.modelData.ssid))
            }
        }
    }
    Hint { text: Theme.tr("Работает, если система сообщает тип сети.", "Requires network type information from the system.") }
}
