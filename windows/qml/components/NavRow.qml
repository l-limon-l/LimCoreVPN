import QtQuick
import LimCore

// Title, optional value and a chevron when it opens something.
SettingRow {
    id: row
    property string value
    property bool opens: clickable
    clickable: true
    activeFocusOnTab: enabled && clickable
    Accessible.role: clickable ? Accessible.Button : Accessible.StaticText
    Accessible.name: title + (value ? ", " + value : "")
    Accessible.description: subtitle
    Accessible.onPressAction: if (enabled && clickable) clicked()
    Keys.onReturnPressed: if (enabled && clickable) clicked()
    Keys.onEnterPressed: if (enabled && clickable) clicked()
    Keys.onSpacePressed: if (enabled && clickable) clicked()
    border.width: activeFocus ? 1 : 0
    border.color: Theme.primary

    // A value to select on a plain row; on a row that opens something the click belongs to the row,
    // and the value is plain text: a TextEdit's own cursor over the row's flickered with it.
    TextEdit {
        visible: row.value.length > 0 && !row.clickable
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        width: Math.max(0, Math.min(implicitWidth, 420, row.width - 32 - (row.opens ? 24 : 0)))
        text: row.value
        readOnly: true
        selectByMouse: true
        color: Theme.inkMuted
        selectionColor: Theme.alpha(Theme.primary, 0.3)
        font.family: Theme.font
        font.pixelSize: 13
        wrapMode: TextEdit.Wrap
        textFormat: TextEdit.PlainText
        clip: true
    }
    LText {
        visible: row.value.length > 0 && row.clickable
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        width: Math.max(0, Math.min(implicitWidth, 420, row.width - 32 - (row.opens ? 24 : 0)))
        text: row.value
        color: Theme.inkMuted
        font.pixelSize: 13
    }
    MorphIcon {
        visible: row.opens
        width: 16; height: 16
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        icon: "ChevronRight"
        color: Theme.inkMuted
    }
}
