import QtQuick
import LimCore

// An inbound's authorization, as Happ lays it out: the mode, then the username and password
// (generated ones shown read-only, typed ones editable), each with a copy button.
Column {
    id: rows
    property string protocol: "socks"
    property string modeKey
    property string userKey
    property string passwordKey
    property bool enabled: true
    readonly property string mode: App.settings[modeKey]
    readonly property var generated: protocol === "http" ? App.autoHttpCredentials : App.autoCredentials
    readonly property bool shown: mode === "AUTO" || mode === "MANUAL"
    width: parent ? parent.width : 0

    function set(key, value) {
        App.settings[key] = value
    }

    DropdownRow {
        title: Theme.tr("Авторизация", "Authentication")
        enabled: rows.enabled
        options: ["DISABLED", "AUTO", "MANUAL", "FROM_JSON"]
        current: rows.mode
        labelOf: (v) => v === "DISABLED" ? Theme.tr("Без пароля", "No password") : v === "AUTO" ? Theme.tr("Авто", "Auto")
                      : v === "MANUAL" ? Theme.tr("Вручную", "Manual") : Theme.tr("Из JSON", "From JSON")
        onPicked: (v) => rows.set(rows.modeKey, v)
    }
    Unfold {
        shown: rows.shown && rows.enabled
        RowDivider {}
        Credential {
            title: Theme.tr("Пользователь", "User")
            value: rows.mode === "AUTO" ? rows.generated[0] : App.settings[rows.userKey]
            editable: rows.mode === "MANUAL"
            onEdited: (v) => rows.set(rows.userKey, v)
        }
        RowDivider {}
        Credential {
            title: Theme.tr("Пароль", "Password")
            secret: true
            value: rows.mode === "AUTO" ? rows.generated[1] : App.settings[rows.passwordKey]
            editable: rows.mode === "MANUAL"
            onEdited: (v) => rows.set(rows.passwordKey, v)
        }
    }

    component Credential: SettingRow {
        id: credential
        property string value
        property bool editable: false
        property bool secret: false
        signal edited(string value)
        InlineField {
            anchors.verticalCenter: parent ? parent.verticalCenter : undefined
            width: Math.min(190, Math.max(0, credential.width - 80))
            echoMode: credential.secret ? TextInput.Password : TextInput.Normal
            text: credential.value
            enabled: credential.editable
            onEdited: (v) => credential.edited(v)
        }
        IconButton {
            anchors.verticalCenter: parent ? parent.verticalCenter : undefined
            icon: copied.running ? "Check" : "Copy"
            iconColor: copied.running ? Theme.pingGood : Theme.inkMuted
            iconSize: 16
            tooltip: Theme.tr("Копировать", "Copy") + " · " + credential.title
            enabled: credential.value.length > 0
            onClicked: {
                App.copyText(credential.value)
                copied.restart()
            }
            Timer { id: copied; interval: 1500 }
        }
    }
}
