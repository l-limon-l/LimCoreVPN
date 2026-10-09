import QtQuick
import LimCore

// A DPI bypass (zapret, GoodbyeDPI) found on opening the app or connecting: its resent packets miss the VPN's binding
// and loop through the tunnel. As in Happ, a window lists the programs and unloads them.
Dialog {
    id: dialog
    title: Theme.tr("Обнаружено конфликтующее ПО", "Conflicting software detected")
    cardWidth: 480

    Connections {
        target: App
        function onInterceptorFound() { dialog.open() }
        function onInterceptorChanged() { if (App.interceptor.length === 0) dialog.close() }
    }

    LText {
        width: parent.width
        text: Theme.tr("Эти программы перехватывают трафик и мешают VPN, соединение может пропадать:",
                       "These programs intercept traffic and interfere with the VPN, the connection may drop:")
        color: Theme.inkMuted
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }
    Repeater {
        model: App.interceptorPrograms
        LText {
            width: parent.width
            leftPadding: 8
            text: "•  " + modelData
        }
    }
    LText {
        width: parent.width
        text: Theme.tr("Рекомендуем выгрузить их перед использованием LimCore.", "We recommend unloading them before using LimCore.")
        color: Theme.inkMuted
        wrapMode: Text.Wrap
        elide: Text.ElideNone
    }

    buttons: [
        TextAction {
            text: Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        },
        PrimaryButton {
            text: Theme.tr("Выгрузить процессы", "Unload processes")
            onClicked: {
                dialog.close()
                App.stopInterceptors()
            }
        }
    ]
}
