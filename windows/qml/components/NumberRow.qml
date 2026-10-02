import QtQuick
import LimCore

// A whole number with up/down steppers, like Happ's port and interval boxes.
SettingRow {
    id: row
    property int value
    property int from: 0
    property int to: 65535
    signal changed(int value)

    Rectangle {
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        width: 90
        height: Theme.controlHeight
        radius: Theme.controlRadius
        color: Theme.surfaceContainerLowest
        border.color: Theme.outlineVariant
        border.width: 1
        InlineField {
            anchors.left: parent.left
            anchors.verticalCenter: parent.verticalCenter
            width: 66
            bare: true
            numeric: true
            enabled: row.enabled
            text: String(row.value)
            onEdited: (v) => {
                const n = parseInt(v)
                if (!isNaN(n) && n >= row.from && n <= row.to) row.changed(n)
            }
        }
        Column {
            anchors.right: parent.right
            anchors.rightMargin: 4
            anchors.verticalCenter: parent.verticalCenter
            MorphIcon {
                width: 18; height: 14
                icon: "ChevronUp"
                color: Theme.inkMuted
                opacity: row.enabled && row.value < row.to ? 1 : 0.35
                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: if (row.enabled && row.value < row.to) row.changed(row.value + 1)
                }
            }
            MorphIcon {
                width: 18; height: 14
                icon: "ChevronDown"
                color: Theme.inkMuted
                opacity: row.enabled && row.value > row.from ? 1 : 0.35
                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: if (row.enabled && row.value > row.from) row.changed(row.value - 1)
                }
            }
        }
    }
}
