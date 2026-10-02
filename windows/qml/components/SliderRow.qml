import QtQuick
import QtQuick.Controls.Basic
import LimCore

// A value picked on a slider with the number beside it (Happ's request timeout).
SettingRow {
    id: row
    property int value
    property int from: 0
    property int to: 100
    property string suffix
    signal changed(int value)

    Slider {
        id: slider
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        width: 160
        from: row.from
        to: row.to
        stepSize: 1
        snapMode: Slider.SnapAlways
        value: row.value
        onMoved: row.changed(Math.round(value))
        background: Rectangle {
            x: slider.leftPadding
            y: slider.topPadding + slider.availableHeight / 2 - height / 2
            width: slider.availableWidth
            height: 4
            radius: 2
            color: Theme.surfaceContainerHighest
            Rectangle {
                width: slider.visualPosition * parent.width
                height: parent.height
                radius: 2
                color: Theme.primary
            }
        }
        handle: Rectangle {
            x: slider.leftPadding + slider.visualPosition * (slider.availableWidth - width)
            y: slider.topPadding + slider.availableHeight / 2 - height / 2
            width: slider.pressed ? 18 : 16
            height: width
            radius: width / 2
            color: Theme.primary
            Behavior on width { NumberAnimation { duration: 100 } }
        }
    }
    LText {
        anchors.verticalCenter: parent ? parent.verticalCenter : undefined
        width: 56
        text: row.value + " " + row.suffix
        color: Theme.inkMuted
    }
}
