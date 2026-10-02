import QtQuick
import QtQuick.Controls.Basic
import LimCore

// A new version found by the check on start, as on Android: its notes, then Skip (this version
// is not offered again on start), Later and Update with the download progress. About still
// offers a skipped version when checked by hand.
Dialog {
    id: dialog
    readonly property var updater: App.updater
    readonly property bool busy: updater.state === "downloading"
    readonly property string notes: (Theme.ru ? updater.notes.ru : updater.notes.en) || updater.notes.en || ""
    // Once per run: the window comes up for the first check that finds a version not skipped.
    property bool shown: false

    title: Theme.tr("Обновление ", "Update ") + updater.version
    cardWidth: 480
    closePolicy: busy ? Popup.NoAutoClose : Popup.CloseOnEscape | Popup.CloseOnPressOutside

    Connections {
        target: dialog.updater
        function onChanged() {
            if (dialog.shown || dialog.updater.state !== "available") return
            if (dialog.updater.version === App.settings.update_skipped_version) return
            dialog.shown = true
            dialog.open()
        }
    }

    LText {
        width: parent.width
        text: Theme.tr("Доступна новая версия LimCore. Что изменилось:", "A new version of LimCore is available. What's new:")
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
        visible: dialog.busy || dialog.updater.state === "failed"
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
            color: dialog.updater.state === "failed" ? Theme.error : Theme.inkMuted
            text: dialog.busy ? Theme.tr("Загрузка… ", "Downloading… ") + Math.round(dialog.updater.progress * 100) + "%"
                              : Theme.tr("Не удалось обновить: ", "Couldn't update: ") + dialog.updater.error
        }
    }

    buttons: [
        TextAction {
            visible: !dialog.busy
            text: Theme.tr("Пропустить", "Skip")
            onClicked: {
                App.settings.update_skipped_version = dialog.updater.version
                dialog.close()
            }
        },
        TextAction {
            visible: !dialog.busy
            text: Theme.tr("Позже", "Later")
            onClicked: dialog.close()
        },
        PrimaryButton {
            visible: !dialog.busy
            text: dialog.updater.state === "failed" ? Theme.tr("Повторить", "Retry") : Theme.tr("Обновить", "Update")
            onClicked: dialog.updater.install()
        }
    ]
}
