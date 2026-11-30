import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Happ's "Редактирование конфигурации сервера": the server's Xray JSON in an editor and
// "Сохранить"; the config is checked by Xray before it replaces the server. Ctrl+S saves.
Popup {
    id: dialog
    property string profileId
    property string error
    property bool saving: false
    // B3: the core won't run this server unencrypted; said up front.
    property string plaintext

    function openFor(id) {
        profileId = id
        error = ""
        plaintext = App.plaintextReason(id)
        saving = false
        editor.text = App.editableJson(id)
        open()
        editor.forceActiveFocus()
        editor.cursorPosition = 0
    }
    function save() {
        if (saving) return
        saving = true
        App.saveProfileJson(profileId, App.profileName(profileId), editor.text)
    }
    Connections {
        target: App
        function onProfileSaved(id, error) {
            if (id !== dialog.profileId) return
            dialog.saving = false
            dialog.error = error
            if (error.length === 0) {
                App.showMessage(Theme.tr("Конфигурация сохранена", "Configuration saved"))
                dialog.close()
            }
        }
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: Math.min(820, parent.width * 0.86)
    height: parent.height * 0.86
    modal: true
    focus: true
    padding: 24
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside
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
    }

    Shortcut {
        sequence: "Ctrl+S"
        enabled: dialog.opened
        onActivated: dialog.save()
    }

    contentItem: Item {
        Item {
            id: top
            width: parent.width
            height: Math.max(36, heading.implicitHeight)
            LText {
                id: heading
                width: parent.width - 40
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                anchors.verticalCenter: parent.verticalCenter
                text: Theme.tr("Редактирование конфигурации сервера", "Edit server configuration")
                font.pixelSize: 20
                font.weight: Font.DemiBold
            }
            IconButton {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                icon: "X"
                iconSize: 20
                onClicked: dialog.close()
            }
        }
        LText {
            id: jsonLabel
            anchors.top: top.bottom
            anchors.topMargin: 12
            text: "JSON"
            font.pixelSize: 12
            color: Theme.inkMuted
        }
        Rectangle {
            id: box
            anchors.top: jsonLabel.bottom
            anchors.topMargin: 6
            anchors.bottom: bottomRow.top
            anchors.bottomMargin: 12
            width: parent.width
            radius: 8
            color: Theme.surfaceContainerLowest
            border.color: Theme.outlineVariant
            // Long lines scroll sideways instead of wrapping, as in a code editor.
            ScrollView {
                anchors.fill: parent
                anchors.margins: 2
                TextArea {
                    id: editor
                    wrapMode: TextArea.NoWrap
                    textFormat: TextEdit.PlainText
                    color: Theme.ink
                    selectionColor: Theme.alpha(Theme.primary, 0.35)
                    font.family: Theme.mono
                    font.pixelSize: 13
                    leftPadding: 14
                    topPadding: 12
                    background: null
                    onTextChanged: dialog.error = ""
                }
            }
        }
        Item {
            id: bottomRow
            anchors.bottom: parent.bottom
            width: parent.width
            height: Math.max(Theme.buttonHeight, message.implicitHeight)
            LText {
                id: message
                anchors.left: parent.left
                anchors.right: saveButton.left
                anchors.rightMargin: 16
                anchors.verticalCenter: parent.verticalCenter
                wrapMode: Text.Wrap
                elide: Text.ElideNone
                maximumLineCount: 4
                color: dialog.error.length || dialog.plaintext.length ? Theme.error : Theme.inkMuted
                text: dialog.error.length ? dialog.error
                      : dialog.plaintext.length ? dialog.plaintext
                      : Theme.tr("Изменения применятся после сохранения. Обновление подписки заменит эту конфигурацию.",
                                 "Changes apply once saved. Updating the subscription replaces this configuration.")
            }
            PrimaryButton {
                id: saveButton
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                width: 160
                enabled: !dialog.saving
                text: dialog.saving ? Theme.tr("Проверка…", "Checking…") : Theme.tr("Сохранить", "Save")
                onClicked: dialog.save()
            }
        }
    }
}
