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
        width: Math.min(implicitWidth, Math.max(0, row.width - 32))
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        enabled: row.enabled
        onEdited: (v) => row.edited(v)
    }
}
