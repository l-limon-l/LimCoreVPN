import QtQuick
import LimCore

// "Delete?": a question, its explanation and the destructive button.
Dialog {
    id: dialog
    property string text
    property string confirmText: Theme.tr("Удалить", "Delete")
    signal confirmed()

    LText {
        width: parent.width
        text: dialog.text
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
        font.pixelSize: 14
    }
    buttons: [
        TextAction {
            text: Theme.tr("Отмена", "Cancel")
            onClicked: dialog.close()
        },
        PrimaryButton {
            text: dialog.confirmText
            onClicked: {
                dialog.close()
                dialog.confirmed()
            }
        }
    ]
}
