import QtQuick
import QtQuick.Controls.Basic as Controls
import LimCore

Dialog {
    id: dialog
    title: Theme.tr("Диагностика", "Diagnostics")
    closePolicy: Controls.Popup.CloseOnEscape | (sending ? Controls.Popup.NoAutoClose : Controls.Popup.CloseOnPressOutside)
    cardWidth: 460
    property bool sending: false
    property string code
    property string problem
    property int sent: 0
    property int total: 0
    property bool copied: false

    function start() {
        if (sending) return
        copied = false
        sent = total = 0
        code = problem = ""
        sending = true
        if (!App.sendLogs("")) {
            sending = false
            problem = "busy"
        }
    }

    function message(reason) {
        if (reason === "busy")
            return Theme.tr("Другой отчёт ещё отправляется. Дождитесь завершения.", "Another report is being sent. Wait for it to finish.")
        if (reason === "too many logs sent today")
            return Theme.tr("Достигнут дневной лимит отчётов. Попробуйте завтра.", "Daily report limit reached. Try again tomorrow.")
        if (reason === "diagnostic report too large")
            return Theme.tr("Размер отчёта превышает 512 МиБ. Сохраните журналы и свяжитесь с поддержкой.",
                            "The report exceeds 512 MiB. Keep your logs and contact support.")
        if (reason === "diagnostic entry too large")
            return Theme.tr("Одна из записей слишком длинная. Сохраните журналы и свяжитесь с поддержкой.",
                            "A log entry is too long. Keep your logs and contact support.")
        if (reason === "diagnostic storage error")
            return Theme.tr("Не удалось подготовить отчёт. Проверьте свободное место на диске.",
                            "Couldn’t prepare the report. Check the available disk space.")
        if (reason === "bad answer from the server")
            return Theme.tr("Сервер не подтвердил получение отчёта.", "The server didn’t confirm receipt.")
        if (reason === "could not read complete log" || reason === "incomplete diagnostic report")
            return Theme.tr("Не удалось прочитать журналы. Попробуйте ещё раз.", "Couldn’t read the logs. Try again.")
        if (reason === "no connection to the server")
            return Theme.tr("Нет связи с сервером. Проверьте подключение к интернету.", "Server unavailable. Check your internet connection.")
        if (reason.startsWith("server answered "))
            return Theme.tr("Сервер вернул ошибку %1. Попробуйте позже.", "Server error %1. Try again later.").arg(reason.slice(16))
        return Theme.tr("Не удалось отправить отчёт. Попробуйте позже.", "Couldn’t send the report. Try again later.")
    }

    onAboutToShow: start()
    onAboutToHide: {
        if (!sending) return
        sending = false
        App.cancelSendLogs()
    }

    Connections {
        target: App
        function onLogsProgress(sent, total) {
            if (!dialog.sending) return
            dialog.sent = sent
            dialog.total = total
        }
        function onLogsSent(code, error) {
            if (!dialog.sending) return
            dialog.sending = false
            dialog.code = code
            dialog.problem = error
        }
    }

    LText {
        width: parent.width
        visible: dialog.sending
        text: dialog.total > 0
              ? Theme.tr("Отправлено частей %1 из %2", "Sent %1 of %2 parts").arg(dialog.sent).arg(dialog.total)
              : Theme.tr("Подготовка отчёта…", "Preparing report…")
    }
    Rectangle {
        width: parent.width
        height: 5
        radius: height / 2
        visible: dialog.sending && dialog.total > 0
        color: Theme.outlineVariant
        Rectangle {
            height: parent.height
            radius: parent.radius
            width: parent.width * dialog.sent / Math.max(1, dialog.total)
            color: Theme.primary
        }
    }
    LText {
        visible: dialog.problem !== ""
        width: parent.width
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.error
        text: dialog.message(dialog.problem)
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
        text: Theme.tr("Отчёт отправлен. Сообщите этот код поддержке, чтобы его нашли.", "Report sent. Give this code to support so they can find it.")
    }

    buttons: [
        TextAction {
            text: dialog.sending ? Theme.tr("Отменить", "Cancel") : Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            visible: dialog.problem !== "" && dialog.problem !== "too many logs sent today"
            text: Theme.tr("Повторить", "Retry")
            onClicked: dialog.start()
        },
        PrimaryButton {
            visible: dialog.code !== ""
            text: dialog.copied ? Theme.tr("Скопировано", "Copied") : Theme.tr("Копировать код", "Copy code")
            onClicked: {
                App.copyText(dialog.code)
                dialog.copied = true
            }
        }
    ]
}
