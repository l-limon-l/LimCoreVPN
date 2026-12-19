import QtQuick
import QtQuick.Controls.Basic as Controls
import LimCore

// Opening the dialog starts one upload. Its result is the support code.
Dialog {
    id: dialog
    title: Theme.tr("Диагностика", "Diagnostics")
    closePolicy: sending ? Controls.Popup.NoAutoClose : Controls.Popup.CloseOnEscape | Controls.Popup.CloseOnPressOutside
    cardWidth: 480
    property bool sending: false
    property string code
    property string error

    onAboutToShow: {
        if (sending) return
        sending = true
        code = ""
        error = ""
        App.sendLogs("")
    }

    Connections {
        target: App
        function onLogsSent(code, error) {
            dialog.sending = false
            dialog.code = code
            dialog.error = error
        }
    }

    LText {
        width: parent.width
        visible: dialog.sending
        text: Theme.tr("Отправка диагностики…", "Sending diagnostics…")
    }
    LText {
        visible: dialog.error !== ""
        width: parent.width
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        font.pixelSize: 12
        color: Theme.error
        text: Theme.tr("Не отправлено: %1", "Not sent: %1").arg(dialog.error)
    }
    LText {
        visible: dialog.code !== ""
        text: dialog.code
        font.pixelSize: 30
        font.weight: Font.DemiBold
        font.family: Theme.mono
    }
    LText {
        visible: dialog.code !== ""
        width: parent.width
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
        text: Theme.tr("Сообщите этот код в поддержку: по нему найдут ваши логи.", "Give this code to support: it finds your logs.")
    }

    buttons: [
        TextAction {
            visible: !dialog.sending
            text: Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            visible: dialog.code !== ""
            text: Theme.tr("Копировать код", "Copy the code")
            onClicked: App.copyText(dialog.code)
        }
    ]
}
