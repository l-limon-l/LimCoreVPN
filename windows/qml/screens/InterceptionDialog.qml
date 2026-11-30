import QtQuick
import LimCore

// A web filter sends LimCore's connections back into the TUN (docs/happ-spec/happ-desktop.md B5):
// what it is and which of our files to add to its exceptions.
Dialog {
    id: dialog
    property string product
    property string file
    property var files: []
    title: Theme.tr("Обнаружен перехват трафика", "Traffic interception found")
    cardWidth: 520

    Connections {
        target: App.connection
        function onTrafficIntercepted(product, file, ourFiles) {
            dialog.product = product
            dialog.file = file
            dialog.files = ourFiles
            dialog.open()
        }
    }

    LText {
        width: parent.width
        text: Theme.tr("%1 (%2) перехватывает соединения LimCore и отправляет их обратно в TUN, трафик может не доходить до сервера. Если интернет не работает, добавьте эти файлы в исключения сетевого фильтра %1 и переподключитесь:",
                       "%1 (%2) intercepts LimCore's connections and sends them back into the TUN, so traffic may not reach the server. If the internet doesn't work, add these files to %1's network filter exceptions and reconnect:")
              .arg(dialog.product).arg(dialog.file)
        color: Theme.inkMuted
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }
    LText {
        width: parent.width
        text: dialog.files.join("\n")
        font.family: Theme.mono
        wrapMode: Text.WrapAnywhere
        elide: Text.ElideNone
    }

    buttons: [
        TextAction {
            text: Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            text: Theme.tr("Копировать пути", "Copy the paths")
            onClicked: {
                App.copyText(dialog.files.join("\n"))
                App.showMessage(Theme.tr("Пути скопированы", "Paths copied"))
            }
        }
    ]
}
