import QtQuick
import LimCore

// A switch with Happ's "Вкл./Выкл." label next to it; the whole row toggles it.
SettingRow {
    id: row
    property bool checked: false
    signal toggled(bool value)
    clickable: true
    onClicked: toggled(!checked)

    LText {
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        text: row.checked ? Theme.tr("Вкл.", "On") : Theme.tr("Выкл.", "Off")
        color: Theme.inkMuted
        rightPadding: 2
    }
    LSwitch {
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        Accessible.name: row.title
        Accessible.description: row.subtitle
        checked: row.checked
        enabled: row.enabled
        onToggled: (v) => row.toggled(v)
    }
}
