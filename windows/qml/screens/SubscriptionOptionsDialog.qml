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
                        NumberRow {
                            title: Theme.tr("Интервал, ч", "Interval (hours)")
                            subtitle: !App.settings.sub_auto_update
                                ? Theme.tr("Общее автообновление выключено в настройках подписок.", "Automatic updates are off in subscription settings.")
                                : value === 0 ? Theme.tr("Как в настройках подписок", "Uses subscription settings")
                                              : Theme.tr("Очистите поле для общего интервала", "Clear to use the global interval")
                            from: 0; to: 730
                            zeroLabel: Theme.tr("Авто", "Auto")
                            value: dialog.info.autoUpdateHours || 0
                            onChanged: (v) => dialog.set("autoUpdateHours", v)
                        }
                    }
                    RowDivider {}
                    // C9: a notice when an update the user didn't start went through.
                    SwitchRow {
                        title: Theme.tr("Уведомление после обновления", "Notify after an update")
                        checked: dialog.info.notifyUpdates === true
                        onToggled: (v) => dialog.set("notifyUpdates", v)
                    }
                }
                SectionLabel { text: Theme.tr("Основные", "General") }
                Group {
                    SwitchRow { title: Theme.tr("Обновлять при открытии", "Update on open"); checked: dialog.info.updateOnOpen === true; onToggled: (v) => dialog.set("updateOnOpen", v) }
                    RowDivider {}
                    SwitchRow { title: Theme.tr("Пинг при открытии", "Ping on open"); checked: dialog.info.pingOnOpen === true; onToggled: (v) => dialog.set("pingOnOpen", v) }
                    RowDivider {}
                    // C9: this subscription's own connect on open, over the app-wide one.
                    SwitchRow {
                        title: Theme.tr("Подключаться при открытии", "Connect on open")
                        subtitle: Theme.tr("К одному из серверов этой подписки", "To one of this subscription's servers")
                        checked: dialog.info.autoConnect === true
                        onToggled: (v) => dialog.set("autoConnect", v)
                    }
                    Unfold {
                        shown: dialog.info.autoConnect === true
                        RowDivider {}
                        DropdownRow {
                            title: Theme.tr("Подключаться к", "Connect to")
                            options: ["LAST_USED", "LOWEST_DELAY", "RANDOM"]
                            current: dialog.info.autoConnectType
                            labelOf: (v) => v === "LAST_USED" ? Theme.tr("Последнему", "Last used") : v === "LOWEST_DELAY" ? Theme.tr("С наименьшим пингом", "Lowest delay") : Theme.tr("Случайному", "Random")
                            boxWidth: 170
                            onPicked: (v) => dialog.set("autoConnectType", v)
                        }
                    }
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
                    RowDivider {}
                    // C9: the User-Agent of this subscription's downloads; the provider's change-user-agent locks it.
                    TextRow {
                        title: "User-Agent"
                        subtitle: dialog.info.userAgentByProvider ? Theme.tr("Редактирование User-Agent ограничено провайдером", "The provider has locked the User-Agent") : ""
                        enabled: dialog.info.userAgentByProvider !== true
                        fieldWidth: 230
                        value: dialog.info.userAgent || ""
                        placeholder: dialog.info.defaultUserAgent || ""
                        onEdited: (v) => dialog.set("userAgent", v)
                    }
                }
            }
        }
    }
    buttons: [ PrimaryButton { text: Theme.tr("Готово", "Done"); onClicked: dialog.close() } ]
}
