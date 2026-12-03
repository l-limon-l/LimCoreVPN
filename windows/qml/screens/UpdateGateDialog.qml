import QtQuick
import QtQuick.Controls.Basic
import LimCore

// C10: update.json says this version must update first (min_version) or may not be used (blocked).
// It can't be closed: the app quits, downloads the new version, or (blocked) writes to support.
// Opens when the updater finds the gate and again on every refused connect.
Dialog {
    id: dialog
    readonly property var updater: App.updater
    readonly property bool blocked: updater.gate === "blocked"
    readonly property bool canDownload: updater.state === "available" || updater.state === "failed"

    title: blocked ? Theme.tr("Версия заблокирована", "This version is blocked") : Theme.tr("Требуется обновление", "Update required")
    cardWidth: 460
    closePolicy: Popup.NoAutoClose

    function check() {
        // The download window (UpdateDialog) takes over while the new version comes.
        if (updater.gate.length > 0 && updater.state !== "downloading" && !opened) open()
        if (updater.state === "downloading" && opened) close()
    }
    Connections {
        target: dialog.updater
        function onChanged() { dialog.check() }
    }
    Connections {
        target: App.connection
        function onStatusChanged() {
            const e = App.connection.error
            if (e === "update-required" || e === "version-blocked") dialog.check()
        }
    }
    Component.onCompleted: check()

    LText {
        width: parent.width
        wrapMode: Text.Wrap
        elide: Text.ElideNone
        color: Theme.inkMuted
        font.pixelSize: 14
        text: dialog.blocked
              ? Theme.tr("Эта версия LimCore заблокирована: подключиться с ней нельзя. Установите новую версию или напишите в поддержку.",
                         "This version of LimCore is blocked and can't connect. Install the new version or write to support.")
              : Theme.tr("Эта версия LimCore больше не подходит для подключения. Обновитесь, чтобы продолжить",
                         "This version of LimCore can no longer connect. Update to continue")
                + (dialog.updater.version.length ? Theme.tr(": доступна версия ", ": version ") + dialog.updater.version + Theme.tr(".", " is available.") : ".")
    }
    buttons: [
        TextAction {
            text: Theme.tr("Выход", "Quit")
            onClicked: App.quit()
        },
        TextAction {
            visible: dialog.blocked
            text: Theme.tr("Поддержка", "Support")
            onClicked: App.openUrl("mailto:support@limcore.org")
        },
        PrimaryButton {
            text: Theme.tr("Скачать", "Download")
            enabled: dialog.canDownload
            onClicked: {
                dialog.close()
                dialog.updater.install()
            }
        }
    ]
}
