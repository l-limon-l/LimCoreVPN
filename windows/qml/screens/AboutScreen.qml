import QtQuick
import LimCore

// Happ's About: a two-column table, then the update card.
Page {
    id: page
    title: Theme.tr("О программе", "About")
    readonly property var updater: App.updater
    readonly property bool advanced: App.settings.advanced_settings
    // Clicks on the Xray version that open the advanced settings; nothing shows for the first ones.
    property int taps: 0

    Group {
        Column {
            id: table
            width: parent.width
            AboutRow { label: Theme.tr("Версия программы", "App version"); value: App.version }
            AboutRow {
                label: Theme.tr("Версия Xray", "Xray version"); value: App.core.xrayVersion.length ? App.core.xrayVersion : "-"
                clickable: true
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
            AboutRow {
                readonly property string repo: Qt.platform.os === "linux" ? "github.com/l-limon-l/LimCore-Linux" : "github.com/l-limon-l/LimCore-Desktop"
                label: "GitHub"; value: repo; link: true; clickable: true; onClicked: App.openUrl("https://" + repo)
            }
            AboutRow { label: "Third-Party Licenses"; value: Theme.tr("Показать", "Show"); link: true; last: true; clickable: true; onClicked: licenses.open() }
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
    Item { width: 1; height: 16 }
    // The update status and the button that acts on it.
    Rectangle {
        width: parent.width
        height: card.implicitHeight + 52
        radius: Theme.cardRadius
        color: Theme.tile
        Column {
            id: card
            anchors.centerIn: parent
            width: parent.width - 48
            spacing: 12
            MorphIcon {
                anchors.horizontalCenter: parent.horizontalCenter
                width: 40; height: 40
                icon: ({ checking: "Refresh", upToDate: "CircleCheck", failed: "Info" })[page.updater.state] || "Download"
                color: Theme.inkMuted
            }
            LText {
                anchors.horizontalCenter: parent.horizontalCenter
                font.pixelSize: 17
                font.weight: Font.DemiBold
                text: {
                    switch (page.updater.state) {
                    case "checking": return Theme.tr("Проверка обновлений…", "Checking for updates…")
                    case "upToDate": return Theme.tr("У вас установлена последняя версия", "You have the latest version")
                    case "available": return Theme.tr("Доступна версия " + page.updater.version, "Version " + page.updater.version + " is available")
                    case "downloading": return Theme.tr("Загрузка ", "Downloading ") + Math.round(page.updater.progress * 100) + "%"
                    case "failed": return Theme.tr("Не удалось проверить обновления", "Couldn't check for updates")
                    default: return Theme.tr("Проверьте, вышла ли новая версия", "Check for a new version")
                    }
                }
            }
            LText {
                visible: page.updater.state === "available" && text.length > 0
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                color: Theme.inkMuted
                text: (Theme.ru ? page.updater.notes.ru : page.updater.notes.en) || page.updater.notes.en || ""
            }
            PrimaryButton {
                anchors.horizontalCenter: parent.horizontalCenter
                width: 210
                enabled: page.updater.state !== "checking" && page.updater.state !== "downloading"
                text: page.updater.state === "available" ? Theme.tr("Обновить", "Update") : Theme.tr("Проверить обновления", "Check for updates")
                onClicked: page.updater.state === "available" ? page.updater.install() : page.updater.check()
            }
        }
    }

    DeviceDialog { id: device }
    Dialog {
        id: licenses
        title: "Third-Party Licenses"
        cardWidth: 520
        Repeater {
            model: [
                "Xray-core — Mozilla Public License 2.0 (github.com/XTLS/Xray-core)",
                "Wintun — Prebuilt Binaries License, WireGuard LLC (wintun.net)",
                "Qt 6 — LGPL 3.0 (qt.io)",
                "flag-icons — MIT (github.com/lipis/flag-icons)",
                "Lucide icons — ISC (lucide.dev)",
                "Loyalsoldier v2ray-rules-dat — GPL-3.0 (geo data)",
            ]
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
        property bool last: false
        property bool clickable: false
        signal clicked()
        width: parent ? parent.width : 0
        height: 40
        Rectangle {
            anchors.fill: parent
            color: rowMouse.containsMouse && aboutRow.clickable ? Theme.tileHover : Theme.tile
        }
        MouseArea {
            id: rowMouse
            anchors.fill: parent
            hoverEnabled: true
            enabled: aboutRow.clickable
            cursorShape: Qt.PointingHandCursor
            onClicked: aboutRow.clicked()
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
            color: aboutRow.link ? Theme.primary : Theme.ink
            selectionColor: Theme.alpha(Theme.primary, 0.35)
            font.family: Theme.font
            font.pixelSize: 13
        }
        RowDivider { visible: !aboutRow.last; anchors.bottom: parent.bottom }
    }
}
