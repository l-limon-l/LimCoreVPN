import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Dialogs
import LimCore

// Happ's "Добавить конфигурацию" window, opened by the rail's plus and "Добавить URL": a
// subscription (name, URL and its options), share links one per line, or an Xray JSON config.
// The same window edits a subscription ("Редактирование подписки"). It floats over the dimmed app.
Popup {
    id: dialog
    signal addSubscription(string url, string name, bool hideSettings, bool allowInsecure)
    signal addConfig(string text)

    property string type: "subscription"
    /** The subscription being edited; empty when adding. */
    property string editId
    property var editInfo: ({})
    readonly property bool editing: editId.length > 0
    readonly property string url: urlField.input.text.trim()
    readonly property bool urlValid: (url.startsWith("https://") || url.startsWith("http://")) && url.length > 10
    readonly property bool canAdd: type === "subscription" ? (editing && editInfo.encrypted) || urlValid
                                 : type === "json" ? jsonArea.text.trim().length > 0 : configArea.text.trim().length > 0

    function openAdd() {
        editId = ""
        editInfo = ({})
        open()
    }
    function openEdit(id) {
        editId = id
        editInfo = App.subscriptionInfo(id)
        open()
    }
    /** A QR code's text: a subscription address fills the subscription form, share links the configuration. */
    function useQr(text) {
        text = text.trim()
        if (!text.length) return
        const first = text.split("\n")[0].trim()
        if (first.startsWith("https://") || first.startsWith("http://")) {
            type = "subscription"
            urlField.input.text = first
        } else {
            type = text.startsWith("{") || text.startsWith("[") ? "json" : "config"
            if (type === "json") jsonArea.text = text
            else configArea.text = text
        }
    }
    function submit() {
        if (!canAdd) return
        if (editing) App.editSubscription(editId, nameField.input.text, urlField.input.text, hideSwitch.checked, encryptedSwitch.checked, insecureSwitch.checked, editInfo.hwidInCookie === true)
        else if (type === "subscription") addSubscription(url, nameField.input.text.trim(), hideSwitch.checked, insecureSwitch.checked)
        else addConfig((type === "json" ? jsonArea.text : configArea.text).trim())
        close()
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: Math.min(720, parent.width * 0.82)
    height: Math.min(parent.height - 40, content.implicitHeight + 48 + footer.height + 20)
    modal: true
    focus: true
    padding: 0
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside
    onAboutToShow: {
        type = "subscription"
        nameField.input.text = editing ? (editInfo.customName.length ? editInfo.customName : editInfo.title) : ""
        urlField.input.text = editing ? editInfo.url : ""
        configArea.text = ""
        jsonArea.text = ""
        hideSwitch.checked = editing && editInfo.hideSettings === true
        encryptedSwitch.checked = editing && editInfo.encrypted === true
        insecureSwitch.checked = editing && editInfo.allowInsecure === true
        nameField.input.forceActiveFocus()
    }

    Overlay.modal: Rectangle { color: Qt.rgba(0, 0, 0, 0.55) }
    background: Rectangle {
        radius: 28
        color: Theme.panel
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
        Flickable {
            anchors.left: parent.left
            anchors.right: parent.right
            anchors.top: parent.top
            anchors.bottom: footer.top
            contentWidth: width
            contentHeight: content.implicitHeight + 48
            boundsBehavior: Flickable.StopAtBounds
            clip: true
            ScrollBar.vertical: ScrollBar {}
        Column {
            id: content
            x: 32
            y: 24
            width: parent.width - 56
            spacing: 0

            Item {
                width: parent.width
                height: Math.max(36, heading.implicitHeight)
                LText {
                    id: heading
                    anchors.verticalCenter: parent.verticalCenter
                    width: parent.width - 44
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    text: dialog.editing ? Theme.tr("Редактирование подписки", "Edit subscription") : Theme.tr("Добавить конфигурацию", "Add configuration")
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
            FieldLabel { visible: !dialog.editing; text: Theme.tr("Тип", "Type") }
            Dropdown {
                visible: !dialog.editing
                width: parent.width
                options: ["subscription", "config", "json", "qr"]
                current: dialog.type
                labelOf: (v) => v === "subscription" ? Theme.tr("Подписка", "Subscription") : v === "config" ? Theme.tr("Конфигурация", "Configuration")
                                                     : v === "qr" ? Theme.tr("QR-код", "QR code") : "JSON"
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
                    InlineField {
                        id: urlField
                        anchors.fill: parent
                        anchors.rightMargin: 40
                        // An encrypted subscription's address is never shown.
                        enabled: !(dialog.editing && dialog.editInfo.encrypted)
                        placeholder: dialog.editing && dialog.editInfo.encrypted ? Theme.tr("Адрес скрыт", "The address is hidden") : ""
                        onAccepted: dialog.submit()
                    }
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
                    id: encryptedSwitch
                    title: Theme.tr("Зашифрованная подписка", "Encrypted subscription")
                    subtitle: Theme.tr("Ссылка, которую вы добавляете, зашифрована", "The link you're adding is encrypted")
                    // Only a saved subscription has a hidden address to keep or show again.
                    enabled: dialog.editing
                }
                OptionSwitch {
                    id: insecureSwitch
                    title: Theme.tr("Разрешить небезопасное подключение", "Allow insecure connection")
                    subtitle: Theme.tr("Загружать подписку, даже если сертификат сервера недействителен", "Download even if the server's certificate is invalid")
                }
                LText {
                    width: parent.width
                    topPadding: 10
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    color: Theme.inkMuted
                    text: Theme.tr("Если включить скрытие настроек сервера или добавить зашифрованную подписку, редактировать её серверы будет нельзя.",
                                   "With hidden server settings or an encrypted subscription, its servers can't be edited any more.")
                }
            }
            Column {
                width: parent.width
                visible: dialog.type === "config"
                FieldLabel { text: Theme.tr("Конфигурация", "Configuration") }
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
                LText {
                    width: parent.width
                    topPadding: 8
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    color: Theme.inkMuted
                    text: Theme.tr("Вставьте одну или несколько ссылок vless://, vmess://, trojan://, ss://, hysteria2://, socks://, wireguard://, по одной на строку. Пустые строки пропускаются.",
                                   "Paste one or more vless://, vmess://, trojan://, ss://, hysteria2://, socks://, wireguard:// links, one per line. Empty lines are skipped.")
                }
            }
            Column {
                width: parent.width
                visible: dialog.type === "json"
                FieldLabel { text: "JSON" }
                Rectangle {
                    width: parent.width
                    height: 220
                    radius: 6
                    color: Theme.surfaceContainerHighest
                    ScrollView {
                        anchors.fill: parent
                        anchors.rightMargin: 40
                        TextArea {
                            id: jsonArea
                            wrapMode: TextArea.NoWrap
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
                        onClicked: jsonArea.text = App.clipboardText().trim()
                    }
                }
                LText {
                    width: parent.width
                    topPadding: 8
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    color: Theme.inkMuted
                    text: Theme.tr("Полная конфигурация Xray (объект или массив). Не меняйте параметры, в назначении которых не уверены, особенно маршруты и порты.",
                                   "A full Xray config (an object or an array). Don't change parameters you aren't sure about, especially routes and ports.")
                }
            }
            // Happ's "QR-Code": a picture with the code; what it holds goes to the matching form.
            Column {
                width: parent.width
                visible: dialog.type === "qr"
                spacing: 12
                Item { width: 1; height: 6 }
                SecondaryButton {
                    width: Math.min(implicitWidth, parent.width)
                    text: Theme.tr("Выбрать изображение с QR-кодом", "Select an image with a QR code")
                    icon: "Image"
                    onClicked: qrPicker.open()
                }
                SecondaryButton {
                    width: Math.min(implicitWidth, parent.width)
                    text: Theme.tr("Вставить снимок экрана из буфера", "Paste a screenshot from the clipboard")
                    icon: "Clipboard"
                    onClicked: {
                        const text = App.clipboardText().trim()
                        if (text.length) dialog.useQr(text)
                        else App.showMessage(Theme.tr("В буфере нет QR-кода", "No QR code in the clipboard"))
                    }
                }
                LText {
                    width: parent.width
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    color: Theme.inkMuted
                    text: Theme.tr("Код может быть на снимке экрана целиком: его найдёт сам LimCore. Ссылка на подписку откроется в форме подписки, ссылки серверов — в конфигурации.",
                                   "The code may be anywhere in a screenshot: LimCore finds it. A subscription link opens in the subscription form, server links in the configuration.")
                }
            }
        }
        }
        Item {
            id: footer
            anchors.left: parent.left
            anchors.right: parent.right
            anchors.bottom: parent.bottom
            height: 56
            PrimaryButton {
                anchors.right: parent.right
                anchors.rightMargin: 24
                anchors.verticalCenter: parent.verticalCenter
                width: 140
                text: dialog.editing ? Theme.tr("Сохранить", "Save") : Theme.tr("Добавить", "Add")
                enabled: dialog.canAdd
                onClicked: dialog.submit()
            }
        }
    }

    FileDialog {
        id: qrPicker
        title: Theme.tr("Выберите изображение с QR-кодом", "Select an image with a QR code")
        nameFilters: [Theme.tr("Изображения (*.png *.jpg *.jpeg *.bmp *.gif *.webp)", "Images (*.png *.jpg *.jpeg *.bmp *.gif *.webp)"), Theme.tr("Все файлы (*)", "All files (*)")]
        onAccepted: dialog.useQr(App.qrFromFile(selectedFile))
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
                LText { width: parent.width; text: option.title; wrapMode: Text.Wrap; elide: Text.ElideNone; font.pixelSize: 14; font.weight: Font.DemiBold; color: option.enabled ? Theme.ink : Theme.inkMuted }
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
