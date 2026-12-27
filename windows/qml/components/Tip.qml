import QtQuick
import QtQuick.Controls.Basic
import LimCore

// The app's hover hint (Material 3's plain tooltip): a small rounded card in the inverse
// colours that fades and grows in under its item, or beside it with side "right".
ToolTip {
    id: tip
    property string side: "below"

    delay: 450
    margins: 6
    leftPadding: 10
    rightPadding: 10
    topPadding: 6
    bottomPadding: 6
    x: side === "right" ? parent.width + 8 : Math.round((parent.width - implicitWidth) / 2)
    y: side === "right" ? Math.round((parent.height - implicitHeight) / 2) : parent.height + 6

    contentItem: LText {
        objectName: "hoverTipText"
        text: tip.text
        font.pixelSize: 12
        color: Theme.inverseInk
    }
    background: Rectangle {
        radius: 8
        color: Theme.inverseSurface
    }
    enter: Transition {
        NumberAnimation { property: "opacity"; from: 0; to: 1; duration: 260; easing.type: Easing.OutCubic }
        NumberAnimation { property: "scale"; from: Theme.reduceMotion ? 1 : 0.96; to: 1; duration: 180; easing.type: Easing.OutBack; easing.overshoot: 1.2 }
    }
    exit: Transition {
        NumberAnimation { property: "opacity"; to: 0; duration: 160; easing.type: Easing.InCubic }
    }
}
