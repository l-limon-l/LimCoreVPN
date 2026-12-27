import QtQuick
import LimCore

SettingRow {
    id: row
    // Bound value and editable draft are deliberately separate. Unbound
    // forms must read the editor, including edits that still have focus.
    property string settingKey
    property string value: settingKey ? App.settings[settingKey] : ""
    property bool dirty: false
    readonly property string validationHint: {
        switch (settingKey) {
        case "ping_url": return Theme.tr("Нужен адрес с http:// или https://", "Enter an HTTP or HTTPS address")
        case "resolve_dns_domain": return Theme.tr("Нужен адрес с https://", "Enter an HTTPS address")
        case "resolve_dns_ip":
        case "vpn_dns": return Theme.tr("Введите IPv4, например 1.1.1.1", "Enter an IPv4 address such as 1.1.1.1")
        case "noise_range": return Theme.tr("Введите число или диапазон от 0 до 255", "Enter a number or range from 0 to 255")
        default: return Theme.tr("Введите число или диапазон, например 10-20", "Enter a number or range such as 10-20")
        }
    }
    errorMessage: dirty && !App.settings.validText(settingKey, field.input.text.trim()) ? validationHint : ""
    property alias editor: field.input
    property alias placeholder: field.placeholder
    property alias numeric: field.numeric
    property alias fieldWidth: field.implicitWidth
    signal edited(string value)

    InlineField {
        id: field
        text: row.value
        invalid: row.errorMessage.length > 0
        fieldLabel: row.title
        width: Math.min(implicitWidth, Math.max(0, row.width - 32))
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        enabled: row.enabled
        onEdited: (v) => {
            row.dirty = row.settingKey.length > 0
            row.edited(v)
        }
        onEditingFinished: (v) => {
            if (!row.dirty) return
            const draft = v.trim()
            if (!App.settings.validText(row.settingKey, draft)) {
                if (field.input.activeFocus) return
                App.showMessage(row.validationHint)
            } else if (draft !== row.value) {
                App.settings[row.settingKey] = draft
            }
            row.dirty = false
            field.input.text = row.value
        }
    }
}
