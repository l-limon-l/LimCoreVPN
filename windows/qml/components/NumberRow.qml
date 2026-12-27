import QtQuick
import LimCore

// Keep an unfinished number local until Enter or blur. In particular, never
// store an intermediate port while someone replaces all five digits.
SettingRow {
    id: row
    property int value
    property int from: 0
    property string zeroLabel
    readonly property string displayValue: value === 0 && zeroLabel ? "" : String(value)
    property int to: 65535
    property var unavailable: []
    signal changed(int value)
    function step(direction) {
        let n = value + direction
        while (n >= from && n <= to && unavailable.indexOf(n) >= 0) n += direction
        return n >= from && n <= to ? n : value
    }
    function commit(raw) {
        const n = Number(raw)
        if (raw === "" && zeroLabel && from === 0) {
            if (value !== 0) changed(0)
        } else if (!/^-?[0-9]+$/.test(raw) || n < from || n > to) {
            App.showMessage(Theme.tr("Введите число от " + from + " до " + to, "Enter a number from " + from + " to " + to))
        } else if (unavailable.indexOf(n) >= 0) {
            App.showMessage(Theme.tr("Этот порт уже используется в настройках", "This port is already in use in Settings"))
        } else if (n !== value) {
            changed(n)
        }
        inputField.input.text = displayValue
    }

    function stepBy(direction) {
        if (!enabled) return
        if (inputField.input.activeFocus) commit(inputField.input.text)
        const next = step(direction)
        if (next !== value) changed(next)
        inputField.input.text = displayValue
    }

    Rectangle {
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        width: 108
        height: Theme.controlHeight
        radius: Theme.controlRadius
        color: Theme.surfaceContainerLowest
        border.color: inputField.input.activeFocus ? Theme.primary : Theme.outlineVariant
        border.width: 1
        InlineField {
            anchors.left: parent.left
            anchors.verticalCenter: parent.verticalCenter
            id: inputField
            fieldLabel: row.title
            width: 72
            bare: true
            numeric: true
            enabled: row.enabled
            text: row.displayValue
            placeholder: row.zeroLabel
            Keys.onUpPressed: row.stepBy(1)
            Keys.onDownPressed: row.stepBy(-1)
            onEditingFinished: (v) => row.commit(v)
        }
        Column {
            anchors.right: parent.right
            anchors.rightMargin: 4
            anchors.verticalCenter: parent.verticalCenter
            MorphIcon {
                width: 28; height: Math.floor(Theme.controlHeight / 2)
                icon: "ChevronUp"
                color: Theme.inkMuted
                opacity: row.enabled && row.step(1) !== row.value ? 1 : 0.35
                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: row.stepBy(1)
                }
            }
            MorphIcon {
                width: 28; height: Math.floor(Theme.controlHeight / 2)
                icon: "ChevronDown"
                color: Theme.inkMuted
                opacity: row.enabled && row.step(-1) !== row.value ? 1 : 0.35
                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: row.stepBy(-1)
                }
            }
        }
    }
}
