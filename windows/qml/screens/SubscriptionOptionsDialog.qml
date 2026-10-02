import QtQuick
import QtQuick.Controls.Basic
import LimCore

// One subscription's own settings (Happ's "Settings" in its menu) or its routing ("Routing"):
// options it keeps for itself instead of the global ones. Changes apply at once.
Dialog {
    id: dialog
    property string subscriptionId
    property string mode: "settings"
    property var info: ({})
    title: (mode === "routing" ? Theme.tr("Маршрутизация", "Routing") : Theme.tr("Настройки подписки", "Subscription settings"))
           + (info.title ? " · " + info.title : "")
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

            // ---- Routing ----
            Column {
                width: parent.width
                visible: dialog.mode === "routing"
                Group {
                    SwitchRow {
                        title: Theme.tr("Включить маршрутизацию", "Enable routing")
                        subtitle: dialog.info.json ? "" : Theme.tr("Профиль маршрутизации применяется к серверам этой подписки", "A routing profile applies to this subscription's servers")
                        enabled: !dialog.info.json
                        checked: !dialog.info.json && dialog.info.routingEnabled === true
                        onToggled: (v) => dialog.set("routingEnabled", v)
                        onDisabledClicked: App.showMessage(Theme.tr("Для JSON-подписок маршрутизацию нельзя включать или выключать вручную",
                                                                    "Routing can't be switched by hand for JSON subscriptions"))
                    }
                }
                Hint {
                    visible: dialog.info.json === true
                    text: Theme.tr("Маршрутизация LimCore не применяется к JSON-конфигурациям: у них своя. Из профиля берутся только geo-файлы, поэтому настройки здесь заблокированы.",
                                   "LimCore's routing doesn't apply to JSON configs: they route on their own. Only the profile's geo files are used, so these options are locked.")
                }
                Unfold {
                    shown: !dialog.info.json && dialog.info.routingEnabled === true
                    SectionLabel { text: Theme.tr("Профиль", "Profile") }
                    Group {
                        RadioRow {
                            title: Theme.tr("Как в настройках", "As in Settings")
                            subtitle: Theme.tr("Сейчас: ", "Now: ") + (App.activeRoutingName.length ? App.activeRoutingName : Theme.tr("выключено", "off"))
                            selected: !dialog.info.routingProfileId
                            onClicked: dialog.set("routingProfileId", "")
                        }
                        Repeater {
                            model: App.routingProfiles
                            Column {
                                required property var modelData
                                width: parent ? parent.width : 0
                                RowDivider {}
                                RadioRow {
                                    title: modelData.name
                                    selected: dialog.info.routingProfileId === modelData.id
                                    onClicked: dialog.set("routingProfileId", modelData.id)
                                }
                            }
                        }
                    }
                    Hint {
                        text: Theme.tr("Профили добавляются в Настройки → Правила маршрутизации. JSON-конфигурации сохраняют свой DNS.",
                                       "Profiles are added in Settings → Routing rules. JSON configs keep their own DNS.")
                    }
                }
            }
        }
    }
    buttons: [ PrimaryButton { text: Theme.tr("Готово", "Done"); onClicked: dialog.close() } ]
}
