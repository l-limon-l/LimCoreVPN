import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Dialogs
import LimCore

// Happ's "Добавить конфигурацию" window, opened by the rail's plus and "Добавить URL": a
// subscription, share links, a WireGuard/AmneziaWG .conf file, or an Xray JSON config.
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
    // App links and base64-encoded links count as the subscription URL they hold.
    readonly property string url: App.subscriptionLinkOf(urlField.input.text)
    readonly property bool urlValid: (url.startsWith("https://") || url.startsWith("http://")) && url.length > 10
    readonly property bool canAdd: type === "subscription" ? (editing && editInfo.encrypted) || urlValid
                                 : type === "manual" ? !manualBusy && (manual.protocol === "custom" ? manual.customJson.trim().length > 0 : manual.address.trim().length > 0)
                                 : type === "json" ? jsonArea.text.trim().length > 0 && !jsonIsLink : type === "config" && configArea.text.trim().length > 0
    // Part D (Happ 4.8.3): a subscription link in the JSON field isn't added as a subscription from there.
    readonly property bool jsonIsLink: /^https?:\/\//i.test(jsonArea.text.trim())

    // C1: the manual entry (Happ's «Конфигурация»): its fields as one object, replaced on every change.
    readonly property var manualDefaults: ({
        protocol: "vless", name: "", address: "", port: "443", secret: "", flow: "", encryption: "", user: "", uot: false,
        secretKey: "", localAddress: "10.0.0.2/32", peerPublicKey: "", preSharedKey: "", reserved: "", wgMtu: "1420", allowedIps: "0.0.0.0/0, ::/0",
        wgKeepAlive: "", wgDns: "", awgOptions: "",
        obfsPassword: "", hopPorts: "", hopInterval: "30", udpIdleTimeout: "",
        network: "tcp", headerType: "none", host: "", path: "", xhttpMode: "auto", xhttpExtra: "", serviceName: "", authority: "", multiMode: false,
        security: "none", sni: "", fingerprint: "", alpn: "", allowInsecure: false, pinnedPeerCertSha256: "", publicKey: "", shortId: "", spiderX: "",
        customJson: ""
    })
    property var manual: manualDefaults
    property bool manualBusy: false
    property string manualError
    readonly property var manualOptions: App.manualOptions()
    function setManual(key, value) {
        const next = Object.assign({}, manual)
        next[key] = value
        manual = next
        manualError = ""
    }
    readonly property bool manualTransport: ["vless", "vmess", "trojan", "shadowsocks", "socks"].indexOf(manual.protocol) >= 0
    Connections {
        target: App
        function onManualServerAdded(error) {
            dialog.manualBusy = false
            if (error.length === 0) dialog.close()
            else dialog.manualError = error
        }
    }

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
        const first = App.subscriptionLinkOf(text.split("\n")[0])
        if (first.startsWith("https://") || first.startsWith("http://")) {
            type = "subscription"
            urlField.input.text = first
        } else {
            // A .conf starts with [Interface], while a JSON subscription is an object or array of objects.
            type = text.startsWith("{") || /^\[\s*[{\]]/.test(text) ? "json" : "config"
            if (type === "json") jsonArea.text = text
            else configArea.text = text
        }
    }
    function submit() {
        if (!canAdd) return
        if (type === "manual") {
            manualBusy = true
            manualError = ""
            App.addManualServer(manual)
            return
        }
        if (editing) App.editSubscription(editId, nameField.input.text, url, hideSwitch.checked, encryptedSwitch.checked, insecureSwitch.checked, editInfo.hwidInCookie === true)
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
        manual = manualDefaults
        manualError = ""
        manualBusy = false
        hideSwitch.checked = editing && editInfo.hideSettings === true
        encryptedSwitch.checked = editing && editInfo.encrypted === true
        insecureSwitch.checked = editing && editInfo.allowInsecure === true
        nameField.input.forceActiveFocus()
    }
    onClosed: {
        configArea.clear()
        jsonArea.clear()
        manual = manualDefaults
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
                options: ["subscription", "config", "json", "qr", "manual"]
                current: dialog.type
                labelOf: (v) => v === "subscription" ? Theme.tr("Подписка", "Subscription") : v === "config" ? Theme.tr("Конфигурация", "Configuration")
                                                     : v === "qr" ? Theme.tr("Файл или QR-код", "File or QR code") : v === "manual" ? Theme.tr("Вручную", "Manual entry") : "JSON"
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
                            objectName: "configPreview"
                            textFormat: TextEdit.PlainText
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
                    IconButton {
                        anchors.right: parent.right
                        anchors.top: parent.top
                        anchors.rightMargin: 2
                        anchors.topMargin: 40
                        icon: "FileText"
                        tooltip: Theme.tr("Открыть файл", "Open file")
                        onClicked: qrPicker.open()
                    }
                }
                LText {
                    width: parent.width
                    topPadding: 8
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    color: Theme.inkMuted
                    text: Theme.tr("Откройте или вставьте один файл .conf для AmneziaWG или WireGuard. Ссылки vpn:// (AmneziaWG), awg://, amneziawg://, wg://, wireguard://, vless://, vmess://, trojan://, ss://, hysteria2:// и socks:// вставляйте по одной на строку.",
                                   "Open or paste one AmneziaWG or WireGuard .conf file. Paste vpn:// (AmneziaWG), awg://, amneziawg://, wg://, wireguard://, vless://, vmess://, trojan://, ss://, hysteria2:// and socks:// links one per line.")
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
                            textFormat: TextEdit.PlainText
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
                    visible: dialog.jsonIsLink
                    width: parent.width
                    topPadding: 8
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                    color: Theme.error
                    text: Theme.tr("Это ссылка на подписку, а не JSON. Добавьте её на вкладке «Подписка».",
                                   "This is a subscription link, not JSON. Add it on the Subscription tab.")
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
            // C1: a server typed in field by field; the fields follow the protocol, transport and security.
            Column {
                width: parent.width
                visible: dialog.type === "manual"
                readonly property var m: dialog.manual
                readonly property var o: dialog.manualOptions

                FieldLabel { text: Theme.tr("Протокол", "Protocol") }
                Dropdown {
                    width: parent.width
                    options: parent.o.protocols
                    current: parent.m.protocol
                    labelOf: (v) => dialog.manualOptions.labels[v] || v
                    onPicked: (v) => dialog.setManual("protocol", v)
                }
                ManualField { key: "name"; label: Theme.tr("Имя", "Name") }
                // Custom: an outbound object or a whole config.
                ManualText {
                    visible: parent.m.protocol === "custom"
                    key: "customJson"
                    label: Theme.tr("Outbound или конфигурация Xray (JSON)", "An outbound or an Xray config (JSON)")
                }
                Column {
                    width: parent.width
                    visible: parent.m.protocol !== "custom"
                    readonly property var m: dialog.manual
                    readonly property var o: dialog.manualOptions
                    readonly property string p: m.protocol
                    ManualField { key: "address"; label: Theme.tr("Адрес", "Address") }
                    ManualField { key: "port"; label: Theme.tr("Порт", "Port") }
                    ManualField { visible: parent.p === "vless" || parent.p === "vmess"; key: "secret"; label: "UUID" }
                    ManualField { visible: ["trojan", "shadowsocks", "socks"].indexOf(parent.p) >= 0; key: "secret"; label: Theme.tr("Пароль", "Password") }
                    ManualField { visible: parent.p === "hysteria"; key: "secret"; label: Theme.tr("Пароль (auth)", "Password (auth)") }
                    ManualChoice { visible: parent.p === "vless"; key: "flow"; label: "Flow"; options: parent.o.flows; labelOf: (v) => v.length ? v : Theme.tr("нет", "none") }
                    ManualField { visible: parent.p === "vless"; key: "encryption"; label: Theme.tr("Шифрование", "Encryption"); placeholder: "none" }
                    ManualChoice { visible: parent.p === "vmess"; key: "encryption"; label: Theme.tr("Шифрование", "Security"); options: parent.o.vmessSecurity; fallback: "auto" }
                    ManualChoice { visible: parent.p === "shadowsocks"; key: "encryption"; label: Theme.tr("Метод", "Method"); options: parent.o.ssMethods; fallback: parent.o.ssMethods[0] }
                    ManualSwitch { visible: parent.p === "shadowsocks"; key: "uot"; label: Theme.tr("UDP через TCP", "UDP over TCP") }
                    ManualField { visible: parent.p === "socks"; key: "user"; label: Theme.tr("Пользователь", "User") }
                    Column {
                        width: parent.width
                        visible: parent.p === "wireguard" || parent.p === "amneziawg"
                        ManualField { key: "secretKey"; secret: true; label: Theme.tr("Секретный ключ", "Secret key") }
                        ManualField { key: "localAddress"; label: Theme.tr("Локальный адрес", "Local address") }
                        ManualField {
                            key: "wgDns"
                            label: Theme.tr("DNS (IP-адреса через запятую)", "DNS (comma-separated IP addresses)")
                            placeholder: "10.0.0.1, fd00::1"
                        }
                        ManualField { key: "peerPublicKey"; label: Theme.tr("Публичный ключ пира", "Peer public key") }
                        ManualField { key: "preSharedKey"; secret: true; label: Theme.tr("Общий ключ (необязательно)", "Pre-shared key (optional)") }
                        ManualField { visible: dialog.manual.protocol === "wireguard"; key: "reserved"; label: "Reserved"; placeholder: "0, 0, 0" }
                        ManualField { key: "wgMtu"; label: "MTU" }
                        ManualField { key: "allowedIps"; label: "Allowed IPs" }
                        ManualField { key: "wgKeepAlive"; label: Theme.tr("PersistentKeepalive, с", "PersistentKeepalive, s"); placeholder: "0" }
                        ManualText {
                            visible: dialog.manual.protocol === "amneziawg"
                            key: "awgOptions"
                            label: Theme.tr("Параметры AmneziaWG из [Interface]", "AmneziaWG options from [Interface]")
                            placeholder: "Jc = 4\nJmin = 40\nJmax = 70\nS1 = 56\nS2 = 82"
                        }
                        LText {
                            visible: dialog.manual.protocol === "amneziawg"
                            width: parent.width
                            topPadding: 8
                            wrapMode: Text.Wrap
                            elide: Text.ElideNone
                            color: Theme.inkMuted
                            text: Theme.tr("Вставьте параметры из профиля AmneziaWG по одному на строку, например Jc, Jmin, Jmax, S1–S4, H1–H4 и I1–I5. Весь файл .conf можно открыть в разделе «Файл или QR-код».",
                                           "Paste the options from your AmneziaWG profile one per line, such as Jc, Jmin, Jmax, S1–S4, H1–H4 and I1–I5. To import the entire .conf, choose File or QR code.")
                        }
                    }
                    // Hysteria2.
                    ManualField { visible: parent.p === "hysteria"; key: "obfsPassword"; label: Theme.tr("Пароль obfs (Salamander)", "Obfs password (Salamander)") }
                    ManualField { visible: parent.p === "hysteria"; key: "hopPorts"; label: Theme.tr("Порты для прыжков", "Port hopping"); placeholder: "20000-50000" }
                    ManualField { visible: parent.p === "hysteria" && parent.m.hopPorts.length > 0; key: "hopInterval"; label: Theme.tr("Интервал прыжков, с", "Hop interval, s") }
                    ManualField { visible: parent.p === "hysteria"; key: "udpIdleTimeout"; label: Theme.tr("Таймаут UDP-сессии, с", "UDP session timeout, s"); placeholder: "2–600" }
                    // Transport.
                    ManualChoice { visible: dialog.manualTransport; key: "network"; label: Theme.tr("Сеть", "Network"); options: parent.o.networks }
                    ManualChoice { visible: dialog.manualTransport && parent.m.network === "tcp"; key: "headerType"; label: Theme.tr("Тип заголовка", "Header type"); options: parent.o.headerTypes }
                    ManualChoice { visible: dialog.manualTransport && parent.m.network === "kcp"; key: "headerType"; label: Theme.tr("Тип заголовка", "Header type"); options: parent.o.kcpHeaderTypes }
                    ManualField {
                        visible: dialog.manualTransport && (["ws", "httpupgrade", "xhttp"].indexOf(parent.m.network) >= 0 || (parent.m.network === "tcp" && parent.m.headerType === "http")
                                                           || (parent.m.network === "kcp" && parent.m.headerType === "dns"))
                        key: "host"; label: parent.m.network === "kcp" ? Theme.tr("Домен", "Domain") : "Host"
                    }
                    ManualField {
                        visible: dialog.manualTransport && (["ws", "httpupgrade", "xhttp"].indexOf(parent.m.network) >= 0 || (parent.m.network === "tcp" && parent.m.headerType === "http"))
                        key: "path"; label: Theme.tr("Путь", "Path"); placeholder: "/"
                    }
                    ManualChoice { visible: dialog.manualTransport && parent.m.network === "xhttp"; key: "xhttpMode"; label: Theme.tr("Режим XHTTP", "XHTTP mode"); options: parent.o.xhttpModes }
                    ManualField { visible: dialog.manualTransport && parent.m.network === "xhttp"; key: "xhttpExtra"; label: "Extra (JSON)" }
                    ManualField { visible: dialog.manualTransport && parent.m.network === "grpc"; key: "serviceName"; label: "Service name" }
                    ManualField { visible: dialog.manualTransport && parent.m.network === "grpc"; key: "authority"; label: "Authority" }
                    ManualSwitch { visible: dialog.manualTransport && parent.m.network === "grpc"; key: "multiMode"; label: "Multi mode" }
                    // TLS / REALITY (Hysteria2 always runs over TLS).
                    ManualChoice { visible: dialog.manualTransport; key: "security"; label: Theme.tr("Безопасность", "Security"); options: parent.o.securities }
                    readonly property bool tls: (dialog.manualTransport && m.security === "tls") || p === "hysteria"
                    readonly property bool reality: dialog.manualTransport && m.security === "reality"
                    ManualField { visible: parent.tls || parent.reality; key: "sni"; label: "SNI" }
                    ManualChoice { visible: parent.tls || parent.reality; key: "fingerprint"; label: Theme.tr("Отпечаток", "Fingerprint"); options: parent.o.fingerprints; labelOf: (v) => v.length ? v : Theme.tr("нет", "none") }
                    ManualChoice { visible: parent.tls; key: "alpn"; label: "ALPN"; options: parent.o.alpns; labelOf: (v) => v.length ? v : Theme.tr("по умолчанию", "default") }
                    ManualSwitch { visible: parent.tls; key: "allowInsecure"; label: Theme.tr("Разрешить небезопасное соединение", "Allow insecure") }
                    ManualField { visible: parent.tls; key: "pinnedPeerCertSha256"; label: Theme.tr("SHA-256 сертификата (необязательно)", "Certificate SHA-256 (optional)") }
                    ManualField { visible: parent.reality; key: "publicKey"; label: Theme.tr("Публичный ключ", "Public key") }
                    ManualField { visible: parent.reality; key: "shortId"; label: "Short ID" }
                    ManualField { visible: parent.reality; key: "spiderX"; label: "SpiderX" }
                }
                LText {
                    visible: dialog.manualError.length > 0
                    width: parent.width
                    topPadding: 10
                    text: dialog.manualError
                    color: Theme.error
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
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
                    text: Theme.tr("Выбрать файл", "Choose file")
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
                    text: Theme.tr("Выберите .conf для AmneziaWG или WireGuard, файл .json, .txt или изображение с QR-кодом. LimCore найдёт код даже на снимке всего экрана.",
                                   "Choose an AmneziaWG or WireGuard .conf, a .json or .txt file, or a QR code image. LimCore can also find a QR code in a full screenshot.")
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
        objectName: "importFilePicker"
        id: qrPicker
        title: Theme.tr("Выберите файл с QR-кодом или конфигурацией", "Select a file with a QR code or a configuration")
        nameFilters: [Theme.tr("QR-коды и конфигурации (*.png *.jpg *.jpeg *.bmp *.gif *.webp *.json *.txt *.conf)", "QR codes and configurations (*.png *.jpg *.jpeg *.bmp *.gif *.webp *.json *.txt *.conf)"),
                      "AmneziaWG / WireGuard (*.conf)",
                      Theme.tr("Изображения (*.png *.jpg *.jpeg *.bmp *.gif *.webp)", "Images (*.png *.jpg *.jpeg *.bmp *.gif *.webp)"),
                      Theme.tr("Конфигурации (*.json *.txt *.conf)", "Configurations (*.json *.txt *.conf)"), Theme.tr("Все файлы (*)", "All files (*)")]
        onAccepted: dialog.useQr(App.importFile(selectedFile))
    }

    component ManualField: Column {
        property string key
        property string label
        property string placeholder
        property bool secret: false
        width: parent ? parent.width : 0
        FieldLabel { text: parent.label }
        InlineField {
            width: parent.width
            height: 38
            placeholder: parent.placeholder
            fieldLabel: parent.label
            echoMode: parent.secret ? TextInput.Password : TextInput.Normal
            text: dialog.manual[parent.key] ?? ""
            onEdited: (v) => dialog.setManual(parent.key, v)
        }
    }
    component ManualText: Column {
        id: field
        property string key
        property string label
        property string placeholder
        width: parent ? parent.width : 0
        FieldLabel { width: parent.width; text: field.label; wrapMode: Text.Wrap; elide: Text.ElideNone }
        Rectangle {
            width: parent.width
            height: 200
            radius: Theme.controlRadius
            color: Theme.surfaceContainerLowest
            border.color: area.activeFocus ? Theme.alpha(Theme.primary, 0.6) : Theme.outlineVariant
            ScrollView {
                anchors.fill: parent
                anchors.margins: 2
                TextArea {
                    id: area
                    objectName: field.key + "Editor"
                    text: dialog.manual[field.key] ?? ""
                    onTextChanged: if (text !== (dialog.manual[field.key] ?? "")) dialog.setManual(field.key, text)
                    textFormat: TextEdit.PlainText
                    placeholderText: field.placeholder
                    placeholderTextColor: Theme.inkMuted
                    Accessible.name: field.label
                    wrapMode: TextArea.WrapAnywhere
                    color: Theme.ink
                    font.family: Theme.mono
                    font.pixelSize: 13
                    background: null
                }
            }
        }
    }
    component ManualChoice: Column {
        property string key
        property string label
        property var options: []
        property string fallback: ""
        property var labelOf: (v) => v
        width: parent ? parent.width : 0
        FieldLabel { text: parent.label }
        Dropdown {
            width: parent.width
            options: parent.options
            current: (dialog.manual[parent.key] || "").length ? dialog.manual[parent.key] : parent.fallback
            labelOf: parent.labelOf
            onPicked: (v) => dialog.setManual(parent.key, v)
        }
    }
    component ManualSwitch: OptionSwitch {
        property string key
        property string label
        title: label
        checked: dialog.manual[key] === true
        onCheckedChanged: if (checked !== (dialog.manual[key] === true)) dialog.setManual(key, checked)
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
