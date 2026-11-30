import QtQuick
import LimCore

// Every DNS query through the TUN failed after connecting (docs/happ-spec/happ-desktop.md A4):
// the server is down or DNS is blocked. The connection is already ended; with "connect to the
// lowest delay" chosen the window offers the fastest other server at once.
Dialog {
    id: dialog
    property string deadId: ""
    title: Theme.tr("Сервер недоступен", "Server unavailable")
    cardWidth: 460

    Connections {
        target: App.connection
        function onServerUnreachable(profileId, name) {
            dialog.deadId = profileId
            dialog.open()
        }
    }

    LText {
        width: parent.width
        text: Theme.tr("Похоже, выбранный сервер не работает или DNS заблокирован. Попробуйте другой сервер или обратитесь в поддержку.",
                       "The selected server seems to be down, or DNS is blocked. Try another server or contact support.")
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
            visible: App.settings.connect_to === "LOWEST_DELAY"
            text: Theme.tr("Подключиться к другому", "Connect to another")
            onClicked: {
                dialog.close()
                App.connectFastestExcept(dialog.deadId)
            }
        }
    ]
}
