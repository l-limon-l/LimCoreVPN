import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("URL-схемы", "URL schemes")
    parentTitle: Theme.tr("Настройки", "Settings")

    Group {
        visible: Qt.platform.os === "windows"
        NavRow {
            title: Theme.tr("Приложения по умолчанию", "Default apps")
            subtitle: Theme.tr("В Windows можно выбрать LimCore для всех ссылок HAPP или INCY. Зашифрованные ссылки в LimCore не откроются.",
                               "Windows can send all HAPP or INCY links to LimCore. Encrypted links won’t open in LimCore.")
            onClicked: App.openDefaultApps()
        }
    }

    Repeater {
        model: [
            [Theme.tr("Добавить подписку или сервер", "Add a subscription or server"), ["limcore://add/{url}", "happ://add/{url}", "incy://add/{url}", "incy://import/{url}"]],
            [Theme.tr("Запустить VPN-туннель", "Start the tunnel"), ["limcore://connect", "limcore://open"]],
            [Theme.tr("Остановить VPN-туннель", "Stop the tunnel"), ["limcore://disconnect", "limcore://close"]],
            [Theme.tr("Переключить VPN-туннель", "Toggle the tunnel"), ["limcore://toggle"]],
            [Theme.tr("Маршрутизация", "Routing"), ["limcore://routing/add/{profile}", "limcore://routing/onadd/{profile}", "limcore://routing/off"]],
        ]
        Column {
            required property var modelData
            width: parent ? parent.width : 0
            SectionLabel { text: modelData[0] }
            Group {
                Repeater {
                    model: modelData[1]
                    Column {
                        required property string modelData
                        required property int index
                        width: parent ? parent.width : 0
                        RowDivider { visible: index > 0 }
                        NavRow {
                            title: modelData
                            opens: false
                            onClicked: {
                                App.copyText(modelData)
                                App.showMessage(Theme.tr("Скопировано", "Copied"))
                            }
                        }
                    }
                }
            }
        }
    }
    Hint { text: Theme.tr("Нажмите на ссылку, чтобы скопировать её. Для импорта подходят обычные ссылки на подписку без шифрования.",
                          "Click a link to copy it. Only unencrypted subscription links can be imported.") }
}
