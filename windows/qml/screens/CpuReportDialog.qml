import QtQuick
import LimCore

// The core, a program working with it (sing-box, byedpi, zapret) or the app itself used the processor
// heavily and error reports are set to "Ask" (cpuwatch.go in the core, core/CpuWatch,
// AppController::offerCpuReport).
Dialog {
    id: dialog
    title: Theme.tr("LimCore сильно нагружает процессор", "LimCore is loading the processor heavily")
    cardWidth: 480

    Connections {
        target: App
        function onCpuReportPendingChanged() { if (App.cpuReportPending) dialog.open(); else dialog.close() }
    }
    Component.onCompleted: if (App.cpuReportPending) open()

    LText {
        width: parent.width
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
        text: Theme.tr("LimCore или программа, которая работает вместе с подключением (sing-box, zapret и подобные), уже минуту нагружает процессор почти без трафика. Отправить отчёт разработчику, чтобы это исправить? В нём замер нагрузки, версии приложения и системы, модель компьютера и конец логов. Адреса, ссылки, имена серверов и ключи вырезаются.",
                       "LimCore or a program working with the connection (sing-box, zapret and the like) has been loading the processor for a minute with almost no traffic. Send a report to the developer so it can be fixed? It holds the load measurement, the app and system versions, the computer model and the end of the logs. Addresses, links, server names and keys are removed.")
    }

    buttons: [
        TextAction { text: Theme.tr("Не отправлять", "Don't send"); onClicked: App.declineCpuReport() },
        TextAction { text: Theme.tr("Всегда отправлять", "Always send"); onClicked: App.sendCpuReport(true) },
        PrimaryButton { text: Theme.tr("Отправить", "Send"); onClicked: App.sendCpuReport(false) }
    ]
}
