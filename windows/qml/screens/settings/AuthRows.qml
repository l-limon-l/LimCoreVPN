import QtQuick
import LimCore

// An inbound's authorization mode, with its username and password when set by hand or generated.
Column {
    id: rows
    property string modeKey
    property string userKey
    property string passwordKey
    property bool enabled: true
    readonly property string mode: App.settings[modeKey]
    width: parent ? parent.width : 0

    function set(key, value) {
        App.settings[key] = value
        App.connection.reconnectIfActive()
    }

    DropdownRow {
        title: Theme.tr("Режим авторизации", "Authorization")
        enabled: rows.enabled
        options: ["DISABLED", "AUTO", "MANUAL", "FROM_JSON"]
        current: rows.mode
        labelOf: (v) => v === "DISABLED" ? Theme.tr("Отключено", "Off") : v === "AUTO" ? Theme.tr("Авто", "Auto")
                      : v === "MANUAL" ? Theme.tr("Вручную", "Manual") : Theme.tr("Из JSON", "From JSON")
        onPicked: (v) => rows.set(rows.modeKey, v)
    }
    Unfold {
        shown: rows.mode === "MANUAL"
        RowDivider {}
        TextRow { title: Theme.tr("Логин", "Username"); enabled: rows.enabled; value: App.settings[rows.userKey]; onEdited: (v) => rows.set(rows.userKey, v) }
        RowDivider {}
        TextRow { title: Theme.tr("Пароль", "Password"); enabled: rows.enabled; value: App.settings[rows.passwordKey]; onEdited: (v) => rows.set(rows.passwordKey, v) }
    }
    Unfold {
        shown: rows.mode === "AUTO"
        RowDivider {}
        NavRow { title: Theme.tr("Логин", "Username"); clickable: false; value: rows.mode === "AUTO" ? App.autoCredentials[0] : "" }
        RowDivider {}
        NavRow { title: Theme.tr("Пароль", "Password"); clickable: false; value: rows.mode === "AUTO" ? App.autoCredentials[1] : "" }
    }
}
