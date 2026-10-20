import QtQuick
import LimCore

// Sends the logs to the developer (core/Telemetry): a note, then a code the user gives to support.
// Addresses, links, server names, keys and the HWID are cut out before they leave.
Dialog {
    id: dialog
    title: Theme.tr("Отправить логи разработчику", "Send logs to the developer")
    cardWidth: 480
    property bool sending: false
    property string code
    property string error

    onAboutToShow: {
        note.input.text = ""
        sending = false
        code = ""
        error = ""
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
        visible: dialog.code === ""
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
        text: Theme.tr("Адреса, ссылки, имена серверов, ключи и HWID вырезаются перед отправкой. Вы получите код для поддержки.",
                       "Addresses, links, server names, keys and the HWID are removed before sending. You'll get a code to give to support.")
    }
    InlineField {
        id: note
        width: parent.width
        visible: dialog.code === ""
        enabled: !dialog.sending
        placeholder: Theme.tr("Что случилось (необязательно)", "What went wrong (optional)")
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
            text: dialog.code === "" ? Theme.tr("Отмена", "Cancel") : Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            visible: dialog.code === ""
            enabled: !dialog.sending
            text: dialog.sending ? Theme.tr("Отправка…", "Sending…") : Theme.tr("Отправить", "Send")
            onClicked: {
                dialog.sending = true
                dialog.error = ""
                App.sendLogs(note.input.text)
            }
        },
        PrimaryButton {
            visible: dialog.code !== ""
            text: Theme.tr("Копировать код", "Copy the code")
            onClicked: App.copyText(dialog.code)
        }
    ]
}
