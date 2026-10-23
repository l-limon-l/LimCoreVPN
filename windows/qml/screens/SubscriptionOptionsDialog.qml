import QtQuick
import QtQuick.Controls.Basic
import LimCore

// One subscription's own settings (Happ's "Settings" in its menu): options it keeps for itself
// instead of the global ones. Changes apply at once. Its routing is a page (RoutingOwnerPage).
Dialog {
    id: dialog
    property string subscriptionId
    property string mode: "settings"
    property var info: ({})
    title: Theme.tr("Настройки подписки", "Subscription settings") + (info.title ? " · " + info.title : "")
    cardWidth: 600

    function openFor(id, which) {
        subscriptionId = id
        mode = which
        reload()
        open()
    }
    function reload() { info = App.subscriptionInfo(subscriptionId) }
    function set(key, value) {
        App.setSubscriptionOption(subscriptionId, key, value)
        reload()
    }

    ScrollView {
        width: parent.width
        height: Math.min(contentHeight, 460)
        contentWidth: availableWidth
        clip: true
        Column {
            width: parent.width
            spacing: 0

            // ---- Settings ----
            Column {
                width: parent.width
                visible: dialog.mode === "settings"
                SectionLabel { text: Theme.tr("Обновление", "Updates") }
                Group {
                    SwitchRow { title: Theme.tr("Автообновление", "Auto update"); checked: dialog.info.autoUpdate === true; onToggled: (v) => dialog.set("autoUpdate", v) }
                    Unfold {
                        shown: dialog.info.autoUpdate === true
                        RowDivider {}
                        DropdownRow {
                            title: Theme.tr("Интервал обновления", "Update interval")
                            options: [0, 1, 2, 3, 6, 12, 24, 48, 72, 168]
                            current: dialog.info.autoUpdateHours
                            labelOf: (v) => v === 0 ? Theme.tr("Как в настройках", "As in Settings") : v + Theme.tr(" ч.", " h")
                            boxWidth: 170
                            onPicked: (v) => dialog.set("autoUpdateHours", v)
                        }
                    }
                }
                SectionLabel { text: Theme.tr("Основные", "General") }
                Group {
                    SwitchRow { title: Theme.tr("Обновлять при открытии", "Update on open"); checked: dialog.info.updateOnOpen === true; onToggled: (v) => dialog.set("updateOnOpen", v) }
                    RowDivider {}
                    SwitchRow { title: Theme.tr("Пинг при открытии", "Ping on open"); checked: dialog.info.pingOnOpen === true; onToggled: (v) => dialog.set("pingOnOpen", v) }
                    RowDivider {}
                    DropdownRow {
                        title: Theme.tr("Сортировка серверов", "Server order")
                        options: ["", "NONE", "PING", "NAME"]
                        current: dialog.info.sort
                        labelOf: (v) => ({ "": Theme.tr("Как в настройках", "As in Settings"), NONE: Theme.tr("Без сортировки", "As sent"),
                                           PING: Theme.tr("По пингу", "By delay"), NAME: Theme.tr("По алфавиту", "By name") })[v]
                        boxWidth: 170
                        onPicked: (v) => dialog.set("sort", v)
                    }
                    RowDivider {}
                    DropdownRow {
                        title: Theme.tr("Таймаут запроса", "Request timeout")
                        options: [0, 5, 10, 15, 30]
                        current: dialog.info.timeout
                        labelOf: (v) => v === 0 ? Theme.tr("Как в настройках", "As in Settings") : v + Theme.tr(" сек.", " s")
                        boxWidth: 170
                        onPicked: (v) => dialog.set("timeout", v)
                    }
                }
                SectionLabel { text: Theme.tr("Отправка данных", "Device data") }
                Group {
                    SwitchRow {
                        title: Theme.tr("Передавать HWID", "Send HWID")
                        subtitle: dialog.info.hwidRequired ? Theme.tr("Требует провайдер", "Required by the provider") : ""
                        enabled: dialog.info.hwidRequired !== true
                        checked: dialog.info.sendHwid === true
                        onToggled: (v) => dialog.set("sendHwid", v)
                    }
                }
            }
        }
    }
    buttons: [ PrimaryButton { text: Theme.tr("Готово", "Done"); onClicked: dialog.close() } ]
}
