import QtQuick
import LimCore

Page {
    id: page
    title: Theme.tr("Подписки", "Subscriptions")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings

    // B12: these are for every subscription; one subscription's own settings live in its menu.
    Hint {
        text: Theme.tr("Здесь — общие настройки всех подписок. Настройки одной подписки (своё автообновление, User-Agent, подключение при открытии…) — в её меню «⋯ → Настройки» на экране серверов.",
                       "These settings are for all subscriptions. One subscription's own settings (its auto-update, User-Agent, connect on open…) are in its «⋯ → Settings» menu on the servers screen.")
    }
    SectionLabel { text: Theme.tr("Обновить", "Updates") }
    Group {
        SwitchRow { title: Theme.tr("Автоматическое обновление подписок", "Update subscriptions automatically"); checked: page.s.sub_auto_update; onToggled: (v) => page.s.sub_auto_update = v }
        RowDivider {}
        NumberRow {
            title: Theme.tr("Интервал обновления (часы)", "Update interval (hours)")
            from: 1; to: 720
            value: page.s.sub_interval_hours > 0 ? page.s.sub_interval_hours : 1
            onChanged: (v) => page.s.sub_interval_hours = v
        }
        RowDivider {}
        SwitchRow { title: Theme.tr("Уведомление обновления", "Update notifications"); checked: page.s.sub_update_notifications; onToggled: (v) => page.s.sub_update_notifications = v }
        RowDivider {}
        SliderRow {
            title: Theme.tr("Таймаут запроса", "Request timeout")
            from: 3; to: 30
            value: Math.max(3, Math.min(30, page.s.sub_timeout))
            suffix: Theme.tr("сек.", "s")
            onChanged: (v) => page.s.sub_timeout = v
        }
    }
    Hint { text: Theme.tr("Установите интервал обновления подписки во время работы приложения в часах.", "How often subscriptions update while the app runs.") }
    Item { width: 1; height: 8 }
    Group {
        SwitchRow { title: Theme.tr("Обновить при открытии", "Update on start"); checked: page.s.sub_update_on_start; onToggled: (v) => page.s.sub_update_on_start = v }
        RowDivider {}
        SwitchRow { title: Theme.tr("Пинг при открытии", "Ping on start"); checked: page.s.ping_on_open; onToggled: (v) => page.s.ping_on_open = v }
        RowDivider {}
        SwitchRow { title: Theme.tr("Подключаться при открытии", "Connect on start"); checked: page.s.connect_on_open; onToggled: (v) => page.s.connect_on_open = v }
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
    Hint { text: Theme.tr("Проверки обновления подписки, соединения и/или пинга будут запускаться при каждом запуске программы.", "These run every time the app starts.") }
    Item { width: 1; height: 8 }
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
