import QtQuick
import QtQuick.Controls.Basic
import LimCore

// A multi-line value (proxy exceptions, excluded routes) edited in a dialog.
Dialog {
    id: dialog
    property string initial
    property string hint
    property var validate: null
    property string problem
    signal saved(string text)
    cardWidth: 520

    onAboutToShow: { area.text = initial; problem = "" }

    LText {
        width: parent.width
        visible: dialog.hint.length > 0
        text: dialog.hint
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
    }
    Rectangle {
        width: parent.width
        height: 200
        radius: Theme.controlRadius
        color: Theme.surfaceContainerLowest
        border.color: area.activeFocus ? Theme.alpha(Theme.primary, 0.6) : Theme.outlineVariant
        ScrollView {
            anchors.fill: parent
            anchors.margins: 2
            TextArea {
                id: area
                onTextChanged: dialog.problem = ""
                wrapMode: TextArea.Wrap
                color: Theme.ink
                selectionColor: Theme.alpha(Theme.primary, 0.35)
                font.family: Theme.mono
                font.pixelSize: 13
                background: null
                focus: true
            }
        }
    }
    LText {
        width: parent.width
        visible: dialog.problem.length > 0
        text: dialog.problem
        color: Theme.error
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }
    buttons: [
        TextAction {
            text: Theme.tr("Отмена", "Cancel")
            onClicked: dialog.close()
        },
        PrimaryButton {
            text: Theme.tr("Сохранить", "Save")
            onClicked: {
                dialog.problem = dialog.validate ? dialog.validate(area.text) : ""
                if (dialog.problem) {
                    area.forceActiveFocus()
                    return
                }
                dialog.close()
                dialog.saved(area.text)
            }
        }
    ]
}
