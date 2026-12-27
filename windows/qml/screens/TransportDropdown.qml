import QtQuick
import LimCore

// Happ's transport mode picker: "Прокси" and the TUN provider are switched on and off
// independently (both on is "Смешанный"), plus "Использовать локальный DNS". Picking an item
// closes the menu; a click on the box opens and closes it.
ActionControl {
    id: box
    accessibleLabel: Theme.tr("Режим подключения", "Connection mode") + ", " + modeLabel.text + (usesTun ? ", " + providerName(provider) : "")
    Accessible.role: Accessible.ComboBox
    onClicked: menu.toggle()
    Keys.onDownPressed: menu.open()
    readonly property string mode: App.settings.desktop_tunnel_mode
    readonly property bool usesTun: mode === "TUN" || mode === "MIXED"
    readonly property bool setsProxy: mode === "SYSTEM_PROXY" || mode === "MIXED"
    readonly property string provider: App.settings.desktop_tun_provider || "XRAY"
    readonly property var providers: [["XRAY", "Xray TUN"], ["SINGBOX", "Sing-box"], ["TUN2PROXY", "tun2proxy"]]
    function providerName(p) { return p === "SINGBOX" ? "Sing-box" : p === "TUN2PROXY" ? "tun2proxy" : "Xray TUN" }

    implicitHeight: Theme.controlHeight
    radius: Theme.controlRadius
    color: Theme.surfaceContainerHighest

    Row {
        anchors.left: parent.left
        anchors.leftMargin: 12
        anchors.right: chevron.left
        anchors.verticalCenter: parent.verticalCenter
        spacing: 0
        LText {
            id: modeLabel
            text: {
                switch (box.mode) {
                case "TUN": return "TUN"
                case "MIXED": return Theme.tr("Смешанный", "Mixed")
                case "SYSTEM_PROXY": return Theme.tr("Прокси", "Proxy")
                default: return Theme.tr("Только локальный прокси", "Local proxy only")
                }
            }
            font.weight: box.mode === "TUN" ? Font.DemiBold : Font.Normal
            color: box.mode === "PROXY_ONLY" ? Theme.inkMuted : Theme.ink
        }
        // Happ: "TUN" stands out, the provider follows it.
        LText {
            visible: box.mode === "TUN"
            text: " - " + box.providerName(box.provider)
            color: Theme.inkMuted
        }
    }
    MorphIcon {
        id: chevron
        anchors.right: parent.right
        anchors.rightMargin: 10
        anchors.verticalCenter: parent.verticalCenter
        width: 14; height: 14
        icon: menu.opened ? "ChevronUp" : "ChevronDown"
        color: Theme.inkMuted
    }
    MouseArea {
        anchors.fill: parent
        cursorShape: Qt.PointingHandCursor
        onClicked: box.clicked()
    }

    AppMenu {
        id: menu
        minWidth: 260
        MenuEntry {
            text: Theme.tr("Прокси", "Proxy")
            selected: box.setsProxy
            onTriggered: {
                menu.close()
                App.setTunnelMode(box.usesTun, !box.setsProxy)
            }
        }
        LText {
            leftPadding: 23
            topPadding: 6
            bottomPadding: 2
            text: "TUN"
            font.weight: Font.Bold
        }
        // Happ's TUN providers: picking the one in use turns the TUN off, another one switches to it (and the TUN on).
        Repeater {
            model: box.providers
            MenuEntry {
                required property var modelData
                text: modelData[1]
                selected: box.usesTun && box.provider === modelData[0]
                onTriggered: {
                    menu.close()
                    if (box.usesTun && box.provider === modelData[0]) {
                        App.setTunnelMode(false, box.setsProxy)
                    } else {
                        App.settings.desktop_tun_provider = modelData[0]
                        if (!box.usesTun) App.setTunnelMode(true, box.setsProxy)
                    }
                }
            }
        }
        MenuEntry {
            text: Theme.tr("Использовать локальный DNS", "Use local DNS")
            selected: App.settings.local_dns
            onTriggered: {
                menu.close()
                App.settings.local_dns = !App.settings.local_dns
            }
        }
    }
}
