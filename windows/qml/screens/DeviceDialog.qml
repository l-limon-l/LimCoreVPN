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
    readonly property bool valid: [hwid.input.text, os.input.text, osVersion.input.text, model.input.text].every((v) => App.validDeviceValue(v))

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
    Label_ { text: "HWID" }
    InlineField { id: hwid; width: parent.width; placeholder: dialog.real.hwid }
    Row {
        spacing: 4
        TextAction { text: Theme.tr("Случайный", "Random"); onClicked: hwid.input.text = App.randomHwid() }
        TextAction { text: Theme.tr("Копировать", "Copy"); onClicked: App.copyText(hwid.input.text.length ? hwid.input.text : dialog.real.hwid) }
    }
    Label_ { text: Theme.tr("ОС", "OS") }
    InlineField { id: os; width: parent.width; placeholder: dialog.real.os }
    Label_ { text: Theme.tr("Версия ОС", "OS version") }
    InlineField { id: osVersion; width: parent.width; placeholder: dialog.real.osVersion }
    Label_ { text: Theme.tr("Модель", "Model") }
    InlineField { id: model; width: parent.width; placeholder: dialog.real.model }
    LText {
        visible: !dialog.valid
        text: Theme.tr("Только латиница, цифры и знаки", "Latin letters, digits and signs only")
        font.pixelSize: 12
        color: Theme.error
    }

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

    component Label_: LText {
        topPadding: 4
        font.pixelSize: 13
        color: Theme.inkMuted
    }
}
