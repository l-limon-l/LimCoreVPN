import QtQuick
import LimCore

// The core couldn't open a local port because another program has it (docs/happ-spec/
// happ-desktop.md A6): who it is, and Retry / End it / Cancel.
Dialog {
    id: dialog
    property int port: 0
    property string owner: ""
    property real pid: 0
    property string path: ""
    property string failure: ""
    title: Theme.tr("Порт %1 занят", "Port %1 is taken").arg(dialog.port)
    cardWidth: 480

    Connections {
        target: App.connection
        function onPortBusy(port, name, pid, path) {
            dialog.port = port
            dialog.owner = name
            dialog.pid = pid
            dialog.path = path
            dialog.failure = ""
            dialog.open()
        }
    }

    Column {
        width: parent.width
        spacing: 10
        LText {
            width: parent.width
            text: dialog.owner.length > 0
                  ? Theme.tr("Ядро не смогло открыть этот порт. Его занимает:", "The core couldn't open this port. It's taken by:")
                  : Theme.tr("Ядро не смогло открыть этот порт. Не удалось определить, какая программа его занимает.",
                             "The core couldn't open this port. Couldn't tell which program has it.")
            color: Theme.inkMuted
            wrapMode: Text.Wrap
            elide: Text.ElideNone
        }
        LText {
            visible: dialog.owner.length > 0
            width: parent.width
            text: dialog.owner + " (PID " + dialog.pid + ")" + (dialog.path.length > 0 ? "\n" + dialog.path : "")
            font.family: Theme.mono
            wrapMode: Text.WrapAnywhere
            elide: Text.ElideNone
        }
        LText {
            visible: dialog.failure.length > 0
            width: parent.width
            text: Theme.tr("Не удалось завершить: %1", "Couldn't end it: %1").arg(dialog.failure)
            color: Theme.error
            wrapMode: Text.Wrap
            elide: Text.ElideNone
        }
    }

    buttons: [
        TextAction {
            text: Theme.tr("Отмена", "Cancel")
            onClicked: dialog.close()
        },
        TextAction {
            visible: dialog.pid > 0
            text: Theme.tr("Завершить принудительно", "End it")
            onClicked: {
                const error = App.connection.killPortOwner(dialog.pid)
                if (error.length === 0) dialog.close()
                else dialog.failure = error
            }
        },
        PrimaryButton {
            text: Theme.tr("Повторить", "Retry")
            onClicked: {
                dialog.close()
                App.connection.connectSelected()
            }
        }
    ]
}
