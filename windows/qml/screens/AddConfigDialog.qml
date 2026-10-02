import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Happ's "Добавить конфигурацию" window, opened by the rail's plus: a subscription (name, URL
// and its options) or share links / Xray JSON. It floats over the dimmed app.
Popup {
    id: dialog
    signal addSubscription(string url, string name, bool hideSettings, bool allowInsecure)
    signal addConfig(string text)

    property string type: "subscription"
    readonly property string url: urlField.input.text.trim()
    readonly property bool urlValid: (url.startsWith("https://") || url.startsWith("http://")) && url.length > 10
    readonly property bool canAdd: type === "subscription" ? urlValid : configArea.text.trim().length > 0

    function submit() {
        if (!canAdd) return
        if (type === "subscription") addSubscription(url, nameField.input.text.trim(), hideSwitch.checked, insecureSwitch.checked)
        else addConfig(configArea.text.trim())
        close()
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: Math.min(720, parent.width * 0.82)
    height: Math.min(560, content.implicitHeight + 48)
    modal: true
    focus: true
    padding: 0
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside
    onAboutToShow: {
        type = "subscription"
        nameField.input.text = ""
        urlField.input.text = ""
        configArea.text = ""
        hideSwitch.checked = false
        insecureSwitch.checked = false
        nameField.input.forceActiveFocus()
    }

    Overlay.modal: Rectangle { color: Qt.rgba(0, 0, 0, 0.55) }
    background: Rectangle {
        radius: 12
        color: Theme.surfaceContainer
        border.color: Theme.outlineVariant
    }
    enter: Transition {
        NumberAnimation { property: "opacity"; from: 0; to: 1; duration: 180 }
        NumberAnimation { property: "scale"; from: 0.94; to: 1; duration: 360; easing.type: Easing.OutBack; easing.overshoot: 1.1 }
    }
    exit: Transition {
        NumberAnimation { property: "opacity"; from: 1; to: 0; duration: 140 }
        NumberAnimation { property: "scale"; from: 1; to: 0.96; duration: 160 }
    }

    contentItem: Item {
        Keys.onReturnPressed: if (dialog.type === "subscription") dialog.submit()
        Column {
            id: content
            x: 32
            y: 24
            width: parent.width - 56
            spacing: 0

            Item {
                width: parent.width
                height: 36
                LText {
                    anchors.verticalCenter: parent.verticalCenter
                    text: Theme.tr("Добавить конфигурацию", "Add configuration")
                    font.pixelSize: 22
                    font.weight: Font.DemiBold
                }
                IconButton {
                    anchors.right: parent.right
                    anchors.verticalCenter: parent.verticalCenter
                    width: 36; height: 36
                    iconSize: 22
                    icon: "X"
                    onClicked: dialog.close()
                }
            }
            Item { width: 1; height: 8 }
            FieldLabel { text: Theme.tr("Тип", "Type") }
            Dropdown {
                width: parent.width
                options: ["subscription", "config"]
                current: dialog.type
                labelOf: (v) => v === "subscription" ? Theme.tr("Подписка", "Subscription") : Theme.tr("Ссылка или JSON", "Link or JSON")
                onPicked: (v) => dialog.type = v
            }

            // The form changes shape with the type.
            Column {
                width: parent.width
                visible: dialog.type === "subscription"
                FieldLabel { text: Theme.tr("Имя подписки", "Subscription name") }
                InlineField { id: nameField; width: parent.width; height: 38 }
                FieldLabel { text: Theme.tr("URL подписки", "Subscription URL") }
                Item {
                    width: parent.width
                    height: 38
                    InlineField { id: urlField; anchors.fill: parent; anchors.rightMargin: 40; onAccepted: dialog.submit() }
                    IconButton {
                        anchors.right: parent.right
                        anchors.verticalCenter: parent.verticalCenter
                        icon: "Clipboard"
                        tooltip: Theme.tr("Вставить из буфера", "Paste")
                        onClicked: urlField.input.text = App.clipboardText().trim()
                    }
                }
                Item { width: 1; height: 10 }
                OptionSwitch {
                    id: hideSwitch
                    title: Theme.tr("Скрыть настройки сервера", "Hide server settings")
                    subtitle: Theme.tr("Вы не сможете редактировать настройки сервера в этой подписке", "You won't be able to edit the servers of this subscription")
                }
                OptionSwitch {
                    title: Theme.tr("Зашифрованная подписка", "Encrypted subscription")
                    subtitle: Theme.tr("Ссылка, которую вы добавляете, зашифрована", "The link you're adding is encrypted")
                    enabled: false
                }
                OptionSwitch {
                    id: insecureSwitch
                    title: Theme.tr("Разрешить небезопасное подключение", "Allow insecure connection")
                    subtitle: Theme.tr("Загружать подписку, даже если сертификат сервера недействителен", "Download even if the server's certificate is invalid")
                    divider: false
                }
                LText {
                    width: parent.width
                    topPadding: 10
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    color: Theme.inkMuted
                    text: Theme.tr("Если включить скрытие настроек сервера, их больше нельзя будет просматривать и редактировать.",
                                   "With hidden server settings, the servers of this subscription can't be viewed or edited any more.")
                }
            }
            Column {
                width: parent.width
                visible: dialog.type === "config"
                FieldLabel { text: Theme.tr("Ссылки vless://, vmess://, trojan://, ss:// или JSON-конфиг Xray", "vless://, vmess://, trojan://, ss:// links or an Xray JSON config") }
                Rectangle {
                    width: parent.width
                    height: 200
                    radius: 6
                    color: Theme.surfaceContainerHighest
                    ScrollView {
                        anchors.fill: parent
                        anchors.rightMargin: 40
                        TextArea {
                            id: configArea
                            wrapMode: TextArea.WrapAnywhere
                            color: Theme.ink
                            selectionColor: Theme.alpha(Theme.primary, 0.35)
                            font.family: Theme.mono
                            font.pixelSize: 13
                            background: null
                        }
                    }
                    IconButton {
                        anchors.right: parent.right
                        anchors.top: parent.top
                        anchors.margins: 2
                        icon: "Clipboard"
                        tooltip: Theme.tr("Вставить из буфера", "Paste")
                        onClicked: configArea.text = App.clipboardText().trim()
                    }
                }
            }
            Item { width: 1; height: 20 }
            PrimaryButton {
                anchors.right: parent.right
                width: 140
                text: Theme.tr("Добавить", "Add")
                enabled: dialog.canAdd
                onClicked: dialog.submit()
            }
        }
    }

    component FieldLabel: LText {
        topPadding: 14
        bottomPadding: 6
        color: Theme.inkMuted
    }
    component OptionSwitch: Column {
        id: option
        property string title
        property string subtitle
        property bool checked: false
        property bool enabled: true
        property bool divider: true
        width: parent ? parent.width : 0
        Item {
            width: parent.width
            height: texts.implicitHeight + 20
            Column {
                id: texts
                anchors.left: parent.left
                anchors.right: switchRow.left
                anchors.verticalCenter: parent.verticalCenter
                LText { width: parent.width; text: option.title; font.pixelSize: 14; font.weight: Font.DemiBold; color: option.enabled ? Theme.ink : Theme.inkMuted }
                LText { width: parent.width; text: option.subtitle; color: Theme.inkMuted; wrapMode: Text.Wrap; elide: Text.ElideNone }
            }
            Row {
                id: switchRow
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                spacing: 10
                LText {
                    anchors.verticalCenter: parent.verticalCenter
                    text: option.checked ? Theme.tr("Вкл.", "On") : Theme.tr("Выкл.", "Off")
                    color: Theme.alpha(Theme.inkMuted, option.enabled ? 1 : 0.5)
                }
                LSwitch {
                    anchors.verticalCenter: parent.verticalCenter
                    checked: option.checked
                    enabled: option.enabled
                    onToggled: (v) => option.checked = v
                }
            }
        }
        RowDivider { visible: option.divider }
    }
}
