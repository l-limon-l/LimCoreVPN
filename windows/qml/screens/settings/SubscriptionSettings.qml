import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Подписки", "Subscriptions")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings

    SectionLabel { text: Theme.tr("Обновление", "Updates") }
    Group {
        SwitchRow { title: Theme.tr("Автоматическое обновление подписок", "Update subscriptions automatically"); checked: page.s.sub_auto_update; onToggled: (v) => page.s.sub_auto_update = v }
        Unfold {
            shown: page.s.sub_auto_update
            RowDivider {}
            NumberRow {
                objectName: "subscriptionInterval"
                title: Theme.tr("Интервал, ч", "Interval (hours)")
                subtitle: value === 0
                    ? Theme.tr("По расписанию провайдера. Если его нет, каждые 24 часа.", "Uses the provider’s interval or 24 hours if none is set.")
                    : Theme.tr("Очистите поле, чтобы вернуть автоматический интервал.", "Clear the field to restore the automatic interval.")
                from: 0; to: 730
                value: page.s.sub_interval_hours
                zeroLabel: Theme.tr("Авто", "Auto")
                onChanged: (v) => page.s.sub_interval_hours = v
            }
        }
        RowDivider {}
        SwitchRow { title: Theme.tr("Уведомления об обновлении", "Update notifications"); checked: page.s.sub_update_notifications; onToggled: (v) => page.s.sub_update_notifications = v }
        RowDivider {}
        SliderRow {
            title: Theme.tr("Таймаут запроса", "Request timeout")
            from: 3; to: 30
            value: Math.max(3, Math.min(30, page.s.sub_timeout))
            suffix: Theme.tr("сек.", "s")
            onChanged: (v) => page.s.sub_timeout = v
        }
    }
    Hint {
        text: Theme.tr("Свой интервал для одной подписки можно задать в её меню «⋯» на экране серверов.",
                       "To override the interval for one subscription, open its “⋯” menu in Servers.")
    }

    SectionLabel { text: Theme.tr("При запуске", "On startup") }
    Group {
        SwitchRow { title: Theme.tr("Обновить подписки", "Update subscriptions"); checked: page.s.sub_update_on_start; onToggled: (v) => page.s.sub_update_on_start = v }
        RowDivider {}
        SwitchRow { title: Theme.tr("Проверить пинг", "Check ping"); checked: page.s.ping_on_open; onToggled: (v) => page.s.ping_on_open = v }
        RowDivider {}
        SwitchRow { title: Theme.tr("Подключаться автоматически", "Connect automatically"); checked: page.s.connect_on_open; onToggled: (v) => page.s.connect_on_open = v }
        Unfold {
            shown: page.s.connect_on_open
            RowDivider {}
            DropdownRow {
                title: Theme.tr("Подключаться к", "Connect to")
                options: ["LAST_USED", "LOWEST_DELAY", "RANDOM"]
                current: page.s.connect_to
                labelOf: (v) => v === "LAST_USED" ? Theme.tr("Последнему", "Last used") : v === "LOWEST_DELAY" ? Theme.tr("С наименьшим пингом", "Lowest delay") : Theme.tr("Случайному", "Random")
                onPicked: (v) => page.s.connect_to = v
            }
        }
    }
    SectionLabel { text: Theme.tr("Список серверов", "Server list") }
    Group {
        SwitchRow { title: Theme.tr("Запретить добавление дубликатов", "Reject duplicates"); checked: page.s.reject_duplicates; onToggled: (v) => page.s.reject_duplicates = v }
    }
    Hint { text: Theme.tr("Если эта опция включена, программа не будет добавлять серверы и подписки, которые уже есть в списке.", "Servers and subscriptions already in the list aren't added again.") }
    Item { width: 1; height: 8 }
    Group {
        SwitchRow { title: Theme.tr("Сворачивание подписок", "Collapsible subscriptions"); checked: page.s.subscriptions_collapse; onToggled: (v) => page.s.subscriptions_collapse = v }
    }
    Hint { text: Theme.tr("Позволяет сворачивать подписки в списке серверов. При отключении все подписки будут развёрнуты и не могут быть свёрнуты.", "Subscriptions can be collapsed in the server list; off keeps them all open.") }

    SectionLabel { text: Theme.tr("Отправка данных", "Device data") }
    Group {
        SwitchRow { title: Theme.tr("Передавать HWID", "Send HWID"); checked: page.s.sub_send_hwid; onToggled: (v) => page.s.sub_send_hwid = v }
        RowDivider { visible: App.settings.advanced_settings }
        SwitchRow {
            visible: App.settings.advanced_settings
            title: Theme.tr("Альтернативный HWID", "Alternative HWID")
            subtitle: page.s.device_hwid
            checked: page.s.device_hwid.length > 0
            onToggled: (v) => page.s.device_hwid = v ? App.randomHwid() : ""
        }
    }
    Hint {
        text: App.settings.advanced_settings
              ? Theme.tr("При обращении к адресу подписки устройство передаёт версию ОС и HWID; ни то, ни другое не содержит персональных данных. Альтернативный HWID панели считают другим устройством.",
                         "Subscription requests carry the OS version and a HWID, neither of them personal. Panels count an alternative HWID as another device.")
              : Theme.tr("При обращении к адресу подписки устройство передаёт версию ОС и HWID; ни то, ни другое не содержит персональных данных.",
                         "Subscription requests carry the OS version and a HWID, neither of them personal.")
    }

    SectionLabel { text: Theme.tr("Сортировка серверов в подписке", "Server order") }
    Group {
        RadioRow { title: Theme.tr("Без сортировки", "As sent"); selected: page.s.sub_sort === "NONE"; onClicked: page.s.sub_sort = "NONE" }
        RowDivider {}
        RadioRow { title: Theme.tr("Сортировка по пингу", "By delay"); selected: page.s.sub_sort === "PING"; onClicked: page.s.sub_sort = "PING" }
        RowDivider {}
        RadioRow { title: Theme.tr("Сортировка по алфавиту", "By name"); selected: page.s.sub_sort === "NAME"; onClicked: page.s.sub_sort = "NAME" }
    }
}
