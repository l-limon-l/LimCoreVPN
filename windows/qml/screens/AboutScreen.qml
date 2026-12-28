import QtQuick
import LimCore

// App information and device diagnostics.
Page {
    id: page
    title: Theme.tr("О программе", "About")
    readonly property bool advanced: App.settings.advanced_settings
    // Clicks on the Xray version that open the advanced settings; nothing shows for the first ones.
    property int taps: 0

    Group {
        Column {
            id: table
            width: parent.width
            AboutRow {
                // By hand too: automatic checks may have failed while the site was out of reach.
                readonly property string updateState: App.updater.state
                label: Theme.tr("Проверить обновления", "Check for updates")
                value: updateState === "checking" ? Theme.tr("Проверяю…", "Checking…")
                     : updateState === "downloading" ? Theme.tr("Загрузка… ", "Downloading… ") + Math.round(App.updater.progress * 100) + "%"
                     : updateState === "upToDate" ? Theme.tr("Последняя версия, ", "Latest, ") + App.version
                     : updateState === "failed" ? Theme.tr("Не удалось, повторить", "Failed, retry")
                     : App.version
                valueColor: updateState === "upToDate" ? Theme.pingGood : updateState === "failed" ? Theme.pingBad : Theme.ink
                clickable: updateState !== "checking" && updateState !== "downloading"
                onClicked: App.checkUpdates()
            }
            // C11: the date of the code this build is made of.
            AboutRow {
                visible: App.buildDate.length > 0
                label: Theme.tr("Сборка от", "Build date")
                value: App.buildDate
            }
            AboutRow {
                id: channelRow
                // Beta gets new versions first (updates/<platform>-beta); only newer ones install.
                readonly property bool beta: App.settings.update_channel === "BETA"
                label: Theme.tr("Канал обновлений", "Update channel")
                value: beta ? Theme.tr("Бета", "Beta") : Theme.tr("Стабильный", "Stable")
                link: true
                clickable: true
                onClicked: channelMenu.toggle()
                AppMenu {
                    id: channelMenu
                    x: channelRow.width / 2 - 12
                    y: channelRow.height - 4
                    MenuEntry {
                        text: Theme.tr("Стабильный", "Stable")
                        selected: !channelRow.beta
                        onTriggered: { channelMenu.close(); App.settings.update_channel = "STABLE" }
                    }
                    MenuEntry {
                        text: Theme.tr("Бета — новые версии раньше", "Beta: new versions first")
                        selected: channelRow.beta
                        onTriggered: {
                            channelMenu.close()
                            if (channelRow.beta) return
                            App.settings.update_channel = "BETA"
                            App.showMessage(Theme.tr("Бета-версии могут работать нестабильно", "Beta versions may be unstable"))
                        }
                    }
                }
            }
            AboutRow {
                label: Theme.tr("Версия Xray", "Xray version"); value: App.core.xrayVersion.length ? App.core.xrayVersion : "-"
                // Takes the clicks but looks like any other row: nobody is meant to notice it.
                clickable: true
                quiet: true
                onClicked: {
                    if (page.advanced) { App.showMessage(Theme.tr("Расширенные настройки уже включены", "Advanced settings are already on")); return }
                    page.taps++
                    const left = 7 - page.taps
                    if (left <= 0) {
                        page.taps = 0
                        App.settings.advanced_settings = true
                        App.showMessage(Theme.tr("Расширенные настройки включены", "Advanced settings are on"))
                    } else if (left <= 3) {
                        App.showMessage(Theme.tr("Ещё ", "") + left + Theme.tr("", " more"), 1200)
                    }
                }
            }
            AboutRow {
                label: Theme.tr("Версия Tun", "Tun version")
                value: (Qt.platform.os === "windows" ? "Xray TUN (Wintun 0.14.1)" : "Xray TUN (gVisor)") + (App.core.viaService ? Theme.tr(", служба LimCore", ", LimCore service") : "")
            }
            AboutRow { label: "HWID"; value: App.device.hwid; clickable: page.advanced; onClicked: device.open() }
            AboutRow { label: Theme.tr("Об устройстве", "Device"); value: App.device.os + " " + App.device.osVersion + " " + App.device.model; clickable: page.advanced; onClicked: device.open() }
            AboutRow { label: "Third-Party Licenses"; value: Theme.tr("Показать", "Show"); link: true; last: true; clickable: true; onClicked: licenses.open() }
        }
    }
    SectionLabel { text: Theme.tr("Контакты", "Contacts") }
    Group {
        Column {
            width: parent.width
            AboutRow { label: Theme.tr("Написать разработчику", "Message the developer"); value: "@l_limon_l"; link: true; clickable: true; onClicked: App.openUrl("https://t.me/l_limon_l") }
            AboutRow { label: Theme.tr("Telegram-канал", "Telegram channel"); value: "@LimCoreVPN"; link: true; clickable: true; onClicked: App.openUrl("https://t.me/LimCoreVPN") }
            AboutRow { label: Theme.tr("Почта поддержки", "Support email"); value: "support@limcore.cc"; link: true; clickable: true; onClicked: App.openUrl("mailto:support@limcore.cc") }
            AboutRow { label: Theme.tr("Сайт", "Website"); value: "limcore.cc"; link: true; clickable: true; last: true; onClicked: App.openUrl("https://limcore.cc") }
        }
    }
    // Shown once opened: the device rows above become editable; off hides it again, values stay.
    SectionLabel { visible: page.advanced; text: Theme.tr("Расширенные настройки", "Advanced settings") }
    Group {
        visible: page.advanced
        SwitchRow {
            title: Theme.tr("Расширенные настройки", "Advanced settings")
            subtitle: Theme.tr("HWID и данные устройства: нажмите на них выше; у подписки — в её меню «Устройство»",
                               "HWID and device data: click them above; a subscription's own in its menu → Device")
            checked: true
            onToggled: (v) => App.settings.advanced_settings = v
        }
    }
    DeviceDialog { id: device }
    Dialog {
        id: licenses
        title: "Third-Party Licenses"
        cardWidth: 520
        Repeater {
            model: [
                "LimCore — GPL-3.0 (github.com/l-limon-l/LimCoreVPN)",
                "Xray-core — Mozilla Public License 2.0 (github.com/XTLS/Xray-core)",
                "wireguard-go (AmneziaWG) — MIT (github.com/shtorm-7/wireguard-go)",
                "sing, sing-shadowsocks — GPL-3.0 (github.com/SagerNet/sing)",
                "sing-box — GPL-3.0 (github.com/SagerNet/sing-box)",
                "tun2proxy — MIT (github.com/tun2proxy/tun2proxy)",
            ].concat(Qt.platform.os === "windows"
                ? ["Wintun — Prebuilt Binaries License, WireGuard LLC (wintun.net)"] : []).concat([
                "Qt 6 — LGPL 3.0 (qt.io)",
                "quirc — ISC (github.com/dlbeer/quirc)",
                "circle-flags — MIT (github.com/HatScripts/circle-flags)",
                "flag-icons — MIT (github.com/lipis/flag-icons)",
                "Lucide icons — ISC (lucide.dev)",
            ]).concat(Qt.platform.os === "windows" ? [] : [
                "Inter — SIL Open Font License 1.1 (rsms.me/inter)",
                "Noto Color Emoji — SIL Open Font License 1.1 (github.com/googlefonts/noto-emoji)",
            ]).concat([
                "Loyalsoldier v2ray-rules-dat — GPL-3.0 (geo data)",
                Theme.tr("Другие модули Go ядра — на условиях их лицензий (native/libcore/go.mod)",
                         "Other Go modules of the core — under their own licenses (native/libcore/go.mod)"),
            ])
            LText {
                required property string modelData
                width: parent.width
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                text: "• " + modelData
            }
        }
        buttons: [ TextAction { text: Theme.tr("Закрыть", "Close"); onClicked: licenses.close() } ]
    }

    // A row of the table: the label, and the value starting at the middle as in Happ.
    component AboutRow: Item {
        id: aboutRow
        property string label
        property string value
        property bool link: false
        property color valueColor: link ? Theme.primary : Theme.ink
        property bool last: false
        property bool clickable: false
        // Clickable without showing it: no hover colour, no hand cursor.
        property bool quiet: false
        signal clicked()
        width: parent ? parent.width : 0
        height: 40
        Rectangle {
            anchors.fill: parent
            color: rowMouse.containsMouse && aboutRow.clickable && !aboutRow.quiet ? Theme.tileHover : Theme.tile
        }
        LText { x: 16; width: parent.width / 2 - 16; anchors.verticalCenter: parent.verticalCenter; text: aboutRow.label; font.pixelSize: 14 }
        TextEdit {
            x: parent.width / 2
            width: parent.width / 2 - 16
            anchors.verticalCenter: parent.verticalCenter
            text: aboutRow.value
            readOnly: true
            selectByMouse: true
            clip: true
            // Rows that open something take the click; the others let their value be selected.
            enabled: !aboutRow.clickable
            color: aboutRow.valueColor
            selectionColor: Theme.alpha(Theme.primary, 0.35)
            font.family: Theme.font
            font.pixelSize: 13
        }
        // Above the value, so the pointer over it doesn't leave the row (the hover colour flickered there).
        MouseArea {
            id: rowMouse
            anchors.fill: parent
            hoverEnabled: true
            enabled: aboutRow.clickable
            // A quiet row shows the cursors of a plain one: an I-beam over its value.
            cursorShape: !aboutRow.quiet ? Qt.PointingHandCursor : mouseX >= width / 2 ? Qt.IBeamCursor : Qt.ArrowCursor
            onClicked: aboutRow.clicked()
        }
        RowDivider { visible: !aboutRow.last; anchors.bottom: parent.bottom }
    }
}
