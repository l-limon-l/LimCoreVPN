import QtQuick
import LimCore

// The system clock is minutes off from subscription servers' time (their HTTP Date header). VMess and REALITY servers
// drop such clients, so nothing connects and nothing says why: as in Happ, a window tells the user to fix the clock.
Dialog {
    id: dialog
    title: Theme.tr("Неверные дата и время", "Wrong date and time")
    cardWidth: 460

    Connections {
        target: App
        function onClockSkewFound() { dialog.open() }
        function onClockSkewChanged() { if (App.clockSkewMinutes === 0) dialog.close() }
    }

    LText {
        width: parent.width
        text: Theme.tr("Часы компьютера расходятся с временем серверов подписки на %1 мин. Из-за этого серверы VMess и REALITY отклоняют подключение. Включите синхронизацию времени в настройках системы.",
                       "This computer's clock is %1 min off from the subscription servers' time, so VMess and REALITY servers refuse the connection. Turn on time sync in the system settings.")
              .arg(App.clockSkewMinutes)
        color: Theme.inkMuted
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }

    buttons: [
        TextAction {
            text: Theme.tr("Больше не показывать", "Don't show again")
            onClicked: {
                App.settings.clock_warning = false
                dialog.close()
            }
        },
        TextAction {
            text: Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            visible: Qt.platform.os === "windows"
            text: Theme.tr("Настройки времени", "Time settings")
            onClicked: {
                dialog.close()
                Qt.openUrlExternally("ms-settings:dateandtime")
            }
        }
    ]
}
