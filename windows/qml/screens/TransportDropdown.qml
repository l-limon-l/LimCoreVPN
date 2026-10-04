import QtQuick
import LimCore

// Happ's transport mode picker: "Прокси" and the TUN provider are switched on and off
// independently (both on is "Смешанный"), plus "Использовать локальный DNS". Picking an item
// closes the menu; a click on the box opens and closes it.
Rectangle {
    id: box
    readonly property string mode: App.settings.desktop_tunnel_mode
    readonly property bool usesTun: mode === "TUN" || mode === "MIXED"
    readonly property bool setsProxy: mode === "SYSTEM_PROXY" || mode === "MIXED"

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
            text: " - Xray TUN"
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
        onClicked: menu.toggle()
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
        MenuEntry {
            text: "Xray TUN"
            selected: box.usesTun
            onTriggered: {
                menu.close()
                App.setTunnelMode(!box.usesTun, box.setsProxy)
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
