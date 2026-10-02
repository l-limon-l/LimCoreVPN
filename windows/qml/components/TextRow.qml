import QtQuick
import LimCore

SettingRow {
    id: row
    property alias value: field.text
    property alias placeholder: field.placeholder
    property alias numeric: field.numeric
    property alias fieldWidth: field.implicitWidth
    signal edited(string value)

    InlineField {
        id: field
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        enabled: row.enabled
        onEdited: (v) => row.edited(v)
    }
}
