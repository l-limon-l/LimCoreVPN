import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Pasted text gave no server (docs/happ-spec/happ-desktop.md B2): why, in a small window that
// closes by itself after 4 s (not while the pointer is over it), with the help page and the
// pasted text itself, so the user sees what they actually pasted.
Dialog {
    id: dialog
    property string reason
    property string pasted
    title: Theme.tr("Не удалось добавить", "Couldn't add")
    cardWidth: 440

    Connections {
        target: App
        function onImportFailed(reason, text) {
            dialog.reason = reason
            dialog.pasted = text
            dialog.open()
        }
    }
    onOpened: closeTimer.restart()
    onClosed: {
        closeTimer.stop()
        pasted = ""
    }

    Timer {
        id: closeTimer
        interval: 4000
        running: false
        onTriggered: if (!hover.hovered) dialog.close(); else restart()
    }
    HoverHandler { id: hover; parent: dialog.contentItem }

    LText {
        width: parent.width
        text: dialog.reason
        color: Theme.inkMuted
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }

    buttons: [
        TextAction {
            text: Theme.tr("Справка", "Help")
            onClicked: Qt.openUrlExternally("https://limcore.cc/docs/")
        },
        TextAction {
            visible: dialog.pasted.length > 0
            text: Theme.tr("Показать буфер обмена", "Show the clipboard")
            onClicked: {
                closeTimer.stop()
                clipboardView.open()
            }
        }
    ]

    Dialog {
        id: clipboardView
        title: Theme.tr("Буфер обмена", "Clipboard")
        cardWidth: 560
        onClosed: dialog.close()
        Rectangle {
            width: parent.width
            height: 240
            radius: Theme.controlRadius
            color: Theme.surfaceContainerLowest
            border.color: Theme.outlineVariant
            ScrollView {
                anchors.fill: parent
                anchors.margins: 2
                TextArea {
                    id: pastedArea
                    text: dialog.pasted
                    textFormat: TextEdit.PlainText
                    readOnly: true
                    selectByMouse: true
                    wrapMode: TextArea.WrapAnywhere
                    color: Theme.ink
                    selectionColor: Theme.alpha(Theme.primary, 0.35)
                    font.family: Theme.mono
                    font.pixelSize: 13
                    background: null
                }
            }
        }
        buttons: [
            TextAction {
                text: Theme.tr("Копировать", "Copy")
                onClicked: {
                    App.copyText(dialog.pasted)
                    App.showMessage(Theme.tr("Скопировано", "Copied"))
                }
            },
            PrimaryButton {
                text: Theme.tr("Закрыть", "Close")
                onClicked: clipboardView.close()
            }
        ]
    }
}
