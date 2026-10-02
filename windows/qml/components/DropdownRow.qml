import QtQuick
import LimCore

SettingRow {
    id: row
    property alias options: dropdown.options
    property alias current: dropdown.current
    property alias labelOf: dropdown.labelOf
    property alias boxWidth: dropdown.implicitWidth
    signal picked(var value)

    Dropdown {
        id: dropdown
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        enabled: row.enabled
        onPicked: (v) => row.picked(v)
    }
}
