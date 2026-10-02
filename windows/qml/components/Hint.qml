import QtQuick
import LimCore

// A note under a group.
LText {
    width: parent ? parent.width : 0
    topPadding: 8
    leftPadding: 2
    font.pixelSize: 13
    lineHeight: 1.3
    wrapMode: Text.Wrap
    elide: Text.ElideNone
    color: Theme.inkMuted
}
