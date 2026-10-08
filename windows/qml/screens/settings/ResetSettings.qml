import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Сброс", "Reset")
    parentTitle: Theme.tr("Настройки", "Settings")
    property string kind

    function ask(k) {
        kind = k
        confirm.open()
    }

    Group {
        NavRow {
            title: Theme.tr("Сбросить настройки пользователя", "Reset user data")
            subtitle: Theme.tr("Удаляются все подписки, серверы и настройки приложения.", "All subscriptions, servers and settings are removed.")
            onClicked: page.ask("userData")
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Сбросить настройки", "Reset settings")
            subtitle: Theme.tr("Настройки вернутся к значениям по умолчанию; подписки, серверы и профили маршрутизации останутся.", "Settings go back to defaults; subscriptions, servers and routing profiles stay.")
            onClicked: page.ask("settings")
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Сбросить конфигурацию туннеля", "Reset the tunnel")
            subtitle: Qt.platform.os === "windows"
                      ? Theme.tr("Отключает туннель, возвращает системный прокси Windows и убирает адаптер LimCore.", "Disconnects, restores the Windows system proxy and removes the LimCore adapter.")
                      : Theme.tr("Отключает туннель, возвращает системный прокси и убирает интерфейс LimCore.", "Disconnects, restores the system proxy and removes the LimCore interface.")
            onClicked: page.ask("tunnel")
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Перезапустить службу", "Restart the service")
            subtitle: Theme.tr("Переустанавливает службу LimCore, если подключение зависло и остальное не помогло.", "Reinstalls the LimCore service if connecting is stuck and nothing else helped.")
            onClicked: page.ask("service")
        }
        RowDivider {}
        NavRow {
            title: Theme.tr("Сбросить статистику трафика", "Reset traffic statistics")
            onClicked: page.ask("traffic")
        }
    }

    ConfirmDialog {
        id: confirm
        title: ({ userData: Theme.tr("Удалить все данные?", "Delete all data?"), settings: Theme.tr("Сбросить настройки?", "Reset settings?"),
                  tunnel: Theme.tr("Сбросить туннель?", "Reset the tunnel?"), service: Theme.tr("Перезапустить службу?", "Restart the service?"),
                  traffic: Theme.tr("Сбросить статистику?", "Reset statistics?") })[page.kind] || ""
        text: page.kind === "service" ? Theme.adminPrompt : Theme.tr("Это нельзя отменить.", "This can't be undone.")
        confirmText: Theme.tr("Сбросить", "Reset")
        onConfirmed: {
            switch (page.kind) {
            case "userData": App.resetUserData(); break
            case "settings": App.resetSettings(); break
            case "tunnel": App.resetTunnel(); break
            case "service": App.installService(false); break
            case "traffic": App.resetTraffic(); break
            }
        }
    }
}
