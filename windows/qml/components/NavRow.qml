import QtQuick
import LimCore

// Title, optional value and a chevron when it opens something.
SettingRow {
    id: row
    property string value
    property bool opens: clickable
    clickable: true

    TextEdit {
        visible: row.value.length > 0
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        width: Math.min(implicitWidth, 420)
        text: row.value
        readOnly: true
        selectByMouse: true
        // On a row that opens something the click belongs to the row.
        enabled: !row.clickable
        color: Theme.inkMuted
        selectionColor: Theme.alpha(Theme.primary, 0.3)
        font.family: Theme.font
        font.pixelSize: 13
        wrapMode: TextEdit.NoWrap
        clip: true
    }
    MorphIcon {
        visible: row.opens
        width: 16; height: 16
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        icon: "ChevronRight"
        color: Theme.inkMuted
    }
}
