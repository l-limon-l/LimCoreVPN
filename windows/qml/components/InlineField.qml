import QtQuick
import LimCore

// A short text or number edited in place (ports, URLs); edited fires on each change.
Rectangle {
    id: field
    property string text
    property string placeholder
    property string fieldLabel: placeholder
    property bool numeric: false
    property bool enabled: true
    property bool bare: false
    property bool mono: false
    property bool invalid: false
    property string errorText: ""
    property int trailingInset: 10
    property alias input: input
    property alias echoMode: input.echoMode
    signal edited(string value)
    signal accepted()
    signal editingFinished(string value)

    implicitWidth: 210
    implicitHeight: Theme.controlHeight
    radius: Theme.controlRadius
    color: bare ? "transparent" : Theme.surfaceContainerLowest
    border.width: bare ? 0 : 1
    border.color: invalid ? Theme.error : input.activeFocus ? Theme.alpha(Theme.primary, 0.6) : Theme.outlineVariant
    Behavior on border.color { ColorAnimation { duration: 150 } }

    TextInput {
        id: input
        anchors.fill: parent
        anchors.leftMargin: 10
        anchors.rightMargin: field.trailingInset
        verticalAlignment: TextInput.AlignVCenter
        clip: true
        text: field.text
        enabled: field.enabled
        activeFocusOnTab: enabled
        Accessible.name: field.fieldLabel
        Accessible.description: field.invalid && field.errorText.length ? field.errorText : field.placeholder
        selectByMouse: true
        color: field.enabled ? Theme.ink : Theme.inkMuted
        selectionColor: Theme.alpha(Theme.primary, 0.35)
        selectedTextColor: Theme.ink
        font.family: field.mono ? Theme.mono : Theme.font
        font.pixelSize: 13
        validator: field.numeric ? numbers : null
        onTextEdited: field.edited(text)
        onAccepted: field.accepted()
        onEditingFinished: field.editingFinished(text)
        RegularExpressionValidator { id: numbers; regularExpression: /-?[0-9]*/ }
    }
    // Follow the bound value unless the user is typing in it.
    onTextChanged: if (!input.activeFocus) input.text = text
    LText {
        anchors.left: parent.left
        anchors.leftMargin: 10
        anchors.right: parent.right
        anchors.rightMargin: field.trailingInset
        anchors.verticalCenter: parent.verticalCenter
        visible: input.text.length === 0
        text: field.placeholder
        color: Theme.inkMuted
    }
}
