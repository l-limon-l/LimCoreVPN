import QtQuick
import LimCore

// Rows a switch reveals right under it, unfolding with the switch (Happ's fragmentation, mux).
Item {
    id: unfold
    property bool shown: false
    default property alias rows: column.data
    width: parent ? parent.width : 0
    height: shown ? column.implicitHeight : 0
    clip: true
    visible: height > 0
    Behavior on height {
        enabled: !Theme.reduceMotion
        NumberAnimation { duration: unfold.shown ? 320 : 220; easing.type: unfold.shown ? Easing.OutQuint : Easing.InCubic }
    }

    Column {
        id: column
        width: parent.width
        opacity: unfold.shown ? 1 : 0
        Behavior on opacity { NumberAnimation { duration: unfold.shown ? 220 : 120 } }
    }
}
