import QtQuick
import LimCore

// B8 «Поделиться QR-кодом»: the server's name, a QR code of its link (or JSON), Copy and Close.
// A text too long for a QR code is said so instead of a picture.
Dialog {
    id: dialog
    property string text
    property string image
    cardWidth: 420

    function openFor(profileId, name) {
        title = name
        text = App.shareText(profileId)
        image = App.qrImage(text)
        open()
    }

    Rectangle {
        visible: dialog.image.length > 0
        anchors.horizontalCenter: parent.horizontalCenter
        width: 300
        height: 300
        radius: Theme.tileRadius
        color: "white"
        Image {
            anchors.fill: parent
            anchors.margins: 8
            source: dialog.image
            fillMode: Image.PreserveAspectFit
            smooth: false
        }
    }
    LText {
        visible: dialog.image.length === 0
        width: parent.width
        text: Theme.tr("Ссылка слишком длинная для QR-кода. Скопируйте её кнопкой ниже.", "The link is too long for a QR code. Copy it with the button below.")
        color: Theme.inkMuted
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }

    buttons: [
        TextAction {
            text: Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            text: Theme.tr("Копировать", "Copy")
            onClicked: {
                App.copyText(dialog.text)
                App.showMessage(Theme.tr("Скопировано", "Copied"))
            }
        }
    ]
}
