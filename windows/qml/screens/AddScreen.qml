import QtQuick
import QtQuick.Controls.Basic
import LimCore

// First launch. A large pasted subscription must leave the actions in view.
Rectangle {
    id: screen
    signal submitted(string text)
    signal skipped()
    // The card stays in the scene during its exit transition. A hidden text
    // area must not receive later keystrokes or keep a pasted subscription.
    onEnabledChanged: if (!enabled && area) area.clear()

    gradient: Gradient {
        orientation: Gradient.Vertical
        GradientStop { position: 0; color: Theme.panel }
        GradientStop { position: 1; color: Theme.surfaceContainerLowest }
    }
    MouseArea { anchors.fill: parent }

    Rectangle {
        anchors.centerIn: parent
        width: Math.min(480, Math.max(0, screen.width - 32))
        height: column.implicitHeight + 44
        radius: Theme.panelRadius
        color: Theme.surfaceContainerLow
        border.color: Theme.outlineVariant

        Column {
            id: column
            anchors.centerIn: parent
            width: parent.width - 48
            spacing: 14
            LText {
                width: parent.width
                text: Theme.tr("Добавьте серверы", "Add servers")
                font.pixelSize: 24
                font.weight: Font.DemiBold
            }
            LText {
                width: parent.width
                text: Theme.tr("Вставьте ссылку на подписку, ссылки на серверы, JSON для Xray или текст .conf для AmneziaWG и WireGuard.",
                               "Paste a subscription URL, server links, Xray JSON or the contents of an AmneziaWG or WireGuard .conf file.")
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                color: Theme.inkMuted
            }
            Rectangle {
                width: parent.width
                height: Math.max(64, Math.min(152, screen.height - 310))
                radius: Theme.controlRadius
                color: Theme.surfaceContainerLowest
                border.color: area.activeFocus ? Theme.primary : Theme.outline
                ScrollView {
                    anchors.left: parent.left
                    anchors.right: paste.left
                    anchors.top: parent.top
                    anchors.bottom: parent.bottom
                    anchors.margins: 6
                    clip: true
                    ScrollBar.horizontal.policy: ScrollBar.AlwaysOff
                    TextArea {
                        id: area
                        objectName: "welcomeInput"
                        textFormat: TextEdit.PlainText
                        wrapMode: TextArea.WrapAnywhere
                        placeholderText: Theme.tr("Ссылка или конфигурация", "Link or configuration")
                        Accessible.name: placeholderText
                        placeholderTextColor: Theme.inkMuted
                        color: Theme.ink
                        selectionColor: Theme.alpha(Theme.primary, 0.35)
                        font.pixelSize: 14
                        background: null
                        focus: screen.enabled
                        Keys.onReturnPressed: (event) => {
                            if (!(event.modifiers & Qt.ShiftModifier) && area.text.trim().length) screen.submitted(area.text)
                            else event.accepted = false
                        }
                    }
                }
                IconButton {
                    id: paste
                    anchors.right: parent.right
                    anchors.top: parent.top
                    anchors.margins: 4
                    icon: "Clipboard"
                    tooltip: Theme.tr("Вставить из буфера", "Paste from clipboard")
                    onClicked: {
                        const text = App.clipboardText().trim()
                        if (text) area.text = text
                        area.forceActiveFocus()
                    }
                }
            }
            PrimaryButton {
                anchors.horizontalCenter: parent.horizontalCenter
                width: parent.width
                text: Theme.tr("Добавить", "Add")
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
