import QtQuick
import LimCore

// The last run crashed and error reports are set to "Ask" (core/CrashGuard, core/Telemetry).
Dialog {
    id: dialog
    title: Theme.tr("LimCore упал в прошлый раз", "LimCore crashed last time")
    cardWidth: 480

    Connections {
        target: App
        function onCrashPendingChanged() { if (App.crashPending) dialog.open(); else dialog.close() }
    }
    Component.onCompleted: if (App.crashPending) open()

    LText {
        width: parent.width
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
        text: Theme.tr("Отправить отчёт разработчику? В нём ошибка, версии приложения и системы, модель компьютера и конец лога. Адреса, ссылки, имена серверов и ключи вырезаются.",
                       "Send the report to the developer? It holds the error, the app and system versions, the computer model and the end of the log. Addresses, links, server names and keys are removed.")
    }

    buttons: [
        TextAction { text: Theme.tr("Не отправлять", "Don't send"); onClicked: App.declineCrashReport() },
        TextAction { text: Theme.tr("Всегда отправлять", "Always send"); onClicked: App.sendCrashReport(true) },
        PrimaryButton { text: Theme.tr("Отправить", "Send"); onClicked: App.sendCrashReport(false) }
    ]
}
