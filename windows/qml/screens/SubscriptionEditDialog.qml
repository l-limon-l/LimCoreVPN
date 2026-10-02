import QtQuick
import LimCore

// Happ's "Edit subscription": its title, URL (hidden for encrypted ones) and download options.
Dialog {
    id: dialog
    property string subscriptionId
    property var info: ({})
    title: Theme.tr("Редактировать подписку", "Edit subscription")
    cardWidth: 560

    function openFor(id) {
        subscriptionId = id
        info = App.subscriptionInfo(id)
        titleField.input.text = info.customName.length ? info.customName : info.title
        urlField.input.text = info.url
        hide.checked = info.hideSettings
        encrypted.checked = info.encrypted
        insecure.checked = info.allowInsecure
        cookie.checked = info.hwidInCookie
        open()
    }
    readonly property string url: urlField.input.text.trim()
    readonly property bool valid: info.encrypted || ((url.startsWith("https://") || url.startsWith("http://")) && url.length > 10)

    Label_ { text: Theme.tr("Имя подписки", "Subscription name") }
    InlineField { id: titleField; width: parent.width; height: 36 }
    Label_ { text: Theme.tr("URL подписки", "Subscription URL") }
    InlineField {
        id: urlField
        width: parent.width
        height: 36
        enabled: !dialog.info.encrypted
        placeholder: dialog.info.encrypted ? Theme.tr("Адрес скрыт", "The address is hidden") : ""
    }
    Item { width: 1; height: 4 }
    Option { id: hide; title: Theme.tr("Скрыть настройки сервера", "Hide server settings"); subtitle: Theme.tr("Вы не сможете редактировать настройки сервера в этой подписке", "You won't be able to edit the servers of this subscription") }
    Option { id: encrypted; title: Theme.tr("Зашифрованная подписка", "Encrypted subscription"); subtitle: Theme.tr("Адрес подписки больше не будет показываться", "The address won't be shown any more"); enabled: !dialog.info.encrypted }
    Option { id: insecure; title: Theme.tr("Разрешить небезопасное подключение", "Allow insecure connection"); subtitle: Theme.tr("Загружать подписку, даже если сертификат сервера недействителен", "Download even if the server's certificate is invalid") }
    Option { id: cookie; title: Theme.tr("Передавать HWID в cookie", "Send the HWID in a cookie"); subtitle: Theme.tr("Для панелей, которые читают HWID только из cookie", "For panels that read the HWID from a cookie only") }

    buttons: [
        TextAction { text: Theme.tr("Отмена", "Cancel"); onClicked: dialog.close() },
        PrimaryButton {
            text: Theme.tr("Сохранить", "Save")
            enabled: dialog.valid
            onClicked: {
                App.editSubscription(dialog.subscriptionId, titleField.input.text, urlField.input.text, hide.checked, encrypted.checked, insecure.checked, cookie.checked)
                dialog.close()
            }
        }
    ]

    component Label_: LText { topPadding: 4; color: Theme.inkMuted }
    component Option: Item {
        id: option
        property string title
        property string subtitle
        property bool checked: false
        property bool enabled: true
        width: parent ? parent.width : 0
        height: texts.implicitHeight + 14
        Column {
            id: texts
            anchors.left: parent.left
            anchors.right: toggle.left
            anchors.rightMargin: 12
            anchors.verticalCenter: parent.verticalCenter
            LText { width: parent.width; text: option.title; font.pixelSize: 14; color: option.enabled ? Theme.ink : Theme.inkMuted }
            LText { width: parent.width; text: option.subtitle; font.pixelSize: 12; color: Theme.inkMuted; wrapMode: Text.Wrap; elide: Text.ElideNone }
        }
        LSwitch {
            id: toggle
            anchors.right: parent.right
            anchors.verticalCenter: parent.verticalCenter
            checked: option.checked
            enabled: option.enabled
            onToggled: (v) => option.checked = v
        }
    }
}
