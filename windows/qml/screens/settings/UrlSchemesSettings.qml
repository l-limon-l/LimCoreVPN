import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("URL-схемы", "URL schemes")
    parentTitle: Theme.tr("Настройки", "Settings")

    Repeater {
        model: [
            [Theme.tr("Запустить VPN-туннель", "Start the tunnel"), ["limcore://connect", "limcore://open"]],
            [Theme.tr("Остановить VPN-туннель", "Stop the tunnel"), ["limcore://disconnect", "limcore://close"]],
            [Theme.tr("Переключить VPN-туннель", "Toggle the tunnel"), ["limcore://toggle"]],
            [Theme.tr("Добавить сервер", "Add a server"), ["limcore://add/{url}"]],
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
    Hint { text: Theme.tr("Щелчок копирует ссылку. Ссылки happ:// тоже открываются в LimCore.", "Click to copy. happ:// links open in LimCore as well.") }
}
