import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Happ's "Вставить" card, the very first screen: one field for anything that adds servers
// (subscription URL, share links, Xray JSON, happ:// / limcore:// links).
Rectangle {
    id: screen
    signal submitted(string text)
    signal skipped()

    gradient: Gradient {
        orientation: Gradient.Vertical
        GradientStop { position: 0; color: Theme.background }
        GradientStop { position: 1; color: Theme.surfaceContainerLowest }
    }
    MouseArea { anchors.fill: parent }

    Rectangle {
        anchors.centerIn: parent
        width: 440
        height: column.implicitHeight + 52
        radius: 10
        color: Theme.surfaceContainerLow
        border.color: Theme.outlineVariant

        Column {
            id: column
            anchors.centerIn: parent
            width: parent.width - 48
            spacing: 18
            LText {
                anchors.horizontalCenter: parent.horizontalCenter
                text: Theme.tr("Вставить", "Paste")
                font.pixelSize: 24
            }
            Rectangle {
                width: parent.width
                height: Math.max(38, area.implicitHeight + 4)
                radius: 6
                color: Theme.surfaceContainerLowest
                border.color: Theme.alpha(Theme.outline, 0.6)
                TextArea {
                    id: area
                    anchors.left: parent.left
                    anchors.right: paste.left
                    anchors.verticalCenter: parent.verticalCenter
                    wrapMode: TextArea.Wrap
                    placeholderText: Theme.tr("Подписка или VLESS, VMess, Trojan, Shadowsocks…", "Subscription or VLESS, VMess, Trojan, Shadowsocks…")
                    placeholderTextColor: Theme.inkMuted
                    color: Theme.ink
                    selectionColor: Theme.alpha(Theme.primary, 0.35)
                    font.pixelSize: 13
                    background: null
                    focus: true
                    Keys.onReturnPressed: (event) => {
                        if (!(event.modifiers & Qt.ShiftModifier) && area.text.trim().length) screen.submitted(area.text)
                        else event.accepted = false
                    }
                }
                IconButton {
                    id: paste
                    anchors.right: parent.right
                    anchors.verticalCenter: parent.verticalCenter
                    icon: "Clipboard"
                    tooltip: Theme.tr("Вставить из буфера", "Paste from clipboard")
                    onClicked: area.text = App.clipboardText().trim()
                }
            }
            PrimaryButton {
                anchors.horizontalCenter: parent.horizontalCenter
                text: Theme.tr("Поехали", "Let's go")
                enabled: area.text.trim().length > 0
                onClicked: screen.submitted(area.text)
            }
            TextAction {
                anchors.horizontalCenter: parent.horizontalCenter
                text: Theme.tr("Пропустить", "Skip")
                onClicked: screen.skipped()
            }
        }
    }
}
