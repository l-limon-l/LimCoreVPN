import QtQuick
import LimCore

// What subscription panels learn about this PC (x-hwid, x-device-os, x-ver-os, x-device-model),
// each replaceable as in the Android app (advanced settings). App-wide, an empty field sends the real
// value; with subscriptionId set, that subscription's own values over the app-wide ones.
Dialog {
    id: dialog
    /** Empty: the app-wide values; else this subscription's own. */
    property string subscriptionId: ""
    readonly property bool forSubscription: subscriptionId.length > 0
    title: forSubscription ? Theme.tr("Устройство", "Device") : Theme.tr("Данные устройства", "Device data")
    cardWidth: 500
    // What an empty field sends: the real device, or for a subscription the app-wide values.
    readonly property var real: forSubscription ? App.device : App.realDevice
    readonly property bool valid: !hwid.invalid && !os.invalid && !osVersion.invalid && !model.invalid
    onOpened: scrollToTop()

    onAboutToShow: {
        if (forSubscription) {
            const s = App.subscriptionInfo(subscriptionId)
            hwid.input.text = s.deviceHwid || ""
            os.input.text = s.deviceOs || ""
            osVersion.input.text = s.deviceOsVersion || ""
            model.input.text = s.deviceModel || ""
            return
        }
        hwid.input.text = App.settings.device_hwid
        os.input.text = App.settings.device_os
        osVersion.input.text = App.settings.device_os_version
        model.input.text = App.settings.device_model
    }

    LText {
        width: parent.width
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
        text: dialog.forSubscription
              ? Theme.tr("Уходит только провайдеру этой подписки, со следующего обновления. Пустое поле — значение из «О программе».",
                         "Sent to this subscription's provider only, from its next update. An empty field sends the value from About.")
              : Theme.tr("Их видят панели подписок. Пустое поле — настоящее значение этого компьютера. Свой HWID панель посчитает другим устройством.",
                         "Subscription panels see these. An empty field sends this PC's real value; another HWID counts as another device.")
    }
    DeviceField { id: hwid; label: "HWID"; fallback: dialog.real.hwid }
    Row {
        spacing: 4
        TextAction { text: Theme.tr("Случайный", "Random"); onClicked: hwid.input.text = App.randomHwid() }
        TextAction { text: Theme.tr("Копировать", "Copy"); enabled: !hwid.invalid; onClicked: App.copyText(App.normalizedDeviceValue(hwid.input.text) || dialog.real.hwid) }
    }
    DeviceField { id: os; label: Theme.tr("ОС", "OS"); fallback: dialog.real.os }
    DeviceField { id: osVersion; label: Theme.tr("Версия ОС", "OS version"); fallback: dialog.real.osVersion }
    DeviceField { id: model; label: Theme.tr("Модель", "Model"); fallback: dialog.real.model }

    buttons: [
        TextAction {
            text: Theme.tr("Сбросить", "Reset")
            onClicked: { hwid.input.text = ""; os.input.text = ""; osVersion.input.text = ""; model.input.text = "" }
        },
        TextAction { text: Theme.tr("Отмена", "Cancel"); onClicked: dialog.close() },
        PrimaryButton {
            text: Theme.tr("Сохранить", "Save")
            enabled: dialog.valid
            onClicked: {
                if (dialog.forSubscription) App.setSubscriptionDevice(dialog.subscriptionId, hwid.input.text, os.input.text, osVersion.input.text, model.input.text)
                else App.setDevice(hwid.input.text, os.input.text, osVersion.input.text, model.input.text)
                dialog.close()
            }
        }
    ]

    component DeviceField: Column {
        id: entry
        required property string label
        required property string fallback
        property alias input: editor.input
        readonly property int invalidAt: App.invalidDevicePosition(editor.input.text)
        readonly property bool invalid: invalidAt !== 0
        readonly property bool focused: editor.input.activeFocus
        width: parent.width
        spacing: 5
        function reveal() { if (entry.focused) dialog.revealItem(entry) }
        onFocusedChanged: if (focused) Qt.callLater(reveal)
        onHeightChanged: if (focused) Qt.callLater(reveal)

        LText {
            width: parent.width
            text: entry.label
            topPadding: 4
            color: entry.invalid ? Theme.error : Theme.inkMuted
        }
        InlineField {
            id: editor
            width: parent.width
            fieldLabel: entry.label
            placeholder: entry.fallback
            invalid: entry.invalid
            errorText: {
                if (!invalid) return ""
                const ch = input.text.charAt(entry.invalidAt - 1)
                if (/[\u0400-\u04ff]/.test(ch))
                    return Theme.tr("«%1» на позиции %2 — кириллица. Введите латинскую букву.",
                                    "“%1” at position %2 is Cyrillic. Type a Latin letter.").arg(ch).arg(entry.invalidAt)
                return Theme.tr("Проверьте символ №%1. Подходят латинские буквы, цифры, пробелы и знаки с английской клавиатуры.",
                                "Check character %1. Use Latin letters, digits, spaces and punctuation from an English keyboard.").arg(entry.invalidAt)
            }
        }
        LText {
            visible: entry.invalid
            width: parent.width
            text: editor.errorText
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            font.pixelSize: 12
            color: Theme.error
        }
    }
}
