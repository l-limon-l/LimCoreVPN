import QtQuick
import LimCore

// A notice that springs up from the bottom edge and sinks back (App.message).
Item {
    id: toast
    property string message: App.message
    property string shown
    readonly property bool visibleNow: message.length > 0
    onMessageChanged: if (message.length > 0) shown = message

    width: card.width
    height: card.height
    visible: card.opacity > 0

    Rectangle {
        id: card
        width: Math.min(label.implicitWidth + 40, 560)
        height: label.implicitHeight + 22
        radius: 10
        color: Theme.inverseSurface
        y: toast.visibleNow ? 0 : 90
        opacity: toast.visibleNow ? 1 : 0
        Behavior on y { SpringAnimation { spring: 3.2; damping: 0.28; epsilon: 0.2 } }
        Behavior on opacity { NumberAnimation { duration: 180 } }

        LText {
            id: label
            anchors.centerIn: parent
            width: Math.min(implicitWidth, 520)
            text: toast.shown
            color: Theme.inverseInk
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            horizontalAlignment: Text.AlignHCenter
        }
        // Only while it's shown: a notice sinking away mustn't catch clicks meant for the page.
        MouseArea {
            anchors.fill: parent
            enabled: toast.visibleNow
            onClicked: App.consumeMessage()
        }
    }
}
