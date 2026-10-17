import QtQuick
import QtQuick.Controls.Basic
import LimCore

// Updates install by themselves (AppController): while a new version downloads, this window
// shows what changed and how far along it is. It can't be put off, but on a slow connection it
// can be hidden while the download goes on (About shows the progress); the installer then
// restarts the app as usual. A failed download shows again and can be closed (the next hourly
// check tries again) or retried.
Dialog {
    id: dialog
    readonly property var updater: App.updater
    readonly property bool busy: updater.state === "downloading"
    readonly property bool failed: updater.state === "failed" && opened
    // Hidden by the user until this download ends.
    property bool hidden: false
    readonly property string notes: (Theme.ru ? updater.notes.ru : updater.notes.en) || updater.notes.en || ""

    title: Theme.tr("Обновление ", "Update ") + updater.version
    cardWidth: 480
    closePolicy: failed ? Popup.CloseOnEscape : Popup.NoAutoClose

    Connections {
        target: dialog.updater
        function onChanged() {
            if (dialog.updater.state === "failed" && dialog.hidden && !dialog.opened) dialog.open()
            if (!dialog.busy) dialog.hidden = false
            if (dialog.busy && !dialog.opened && !dialog.hidden) dialog.open()
        }
    }

    LText {
        width: parent.width
        text: Theme.tr("Устанавливается новая версия LimCore. Что изменилось:", "A new version of LimCore is being installed. What's new:")
        color: Theme.inkMuted
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }
    Flickable {
        width: parent.width
        height: Math.min(notesText.implicitHeight, 260)
        contentHeight: notesText.implicitHeight
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        visible: dialog.notes.length > 0
        ScrollBar.vertical: ScrollBar { policy: notesText.implicitHeight > 260 ? ScrollBar.AsNeeded : ScrollBar.AlwaysOff }
        LText {
            id: notesText
            width: parent.width
            text: dialog.notes
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            lineHeight: 1.25
        }
    }
    // Downloading: a bar and the percentage; the installer then closes and reopens the app.
    Column {
        width: parent.width
        spacing: 6
        visible: dialog.busy || dialog.failed
        Rectangle {
            visible: dialog.busy
            width: parent.width
            height: 4
            radius: 2
            color: Theme.surfaceContainerHighest
            Rectangle {
                width: parent.width * dialog.updater.progress
                height: parent.height
                radius: 2
                color: Theme.primary
                Behavior on width { NumberAnimation { duration: 200 } }
            }
        }
        LText {
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            font.pixelSize: 12
            color: dialog.failed ? Theme.error : Theme.inkMuted
            text: dialog.busy ? Theme.tr("Загрузка… ", "Downloading… ") + Math.round(dialog.updater.progress * 100) + "%"
                                + Theme.tr(" После загрузки LimCore перезапустится.", " LimCore restarts once it's downloaded.")
                              : Theme.tr("Не удалось обновить: ", "Couldn't update: ") + dialog.updater.error
        }
    }

    buttons: [
        TextAction {
            visible: dialog.busy
            text: Theme.tr("Скрыть", "Hide")
            onClicked: {
                dialog.hidden = true
                dialog.close()
            }
        },
        TextAction {
            visible: dialog.failed
            text: Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            visible: dialog.failed
            text: Theme.tr("Повторить", "Retry")
            onClicked: dialog.updater.install()
        }
    ]
}
