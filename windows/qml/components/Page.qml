import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Effects
import LimCore

// A page: its title (with the parent as a breadcrumb, as in Happ) above content that scrolls
// unless [scroll] is off. The content fades in when the page opens (where from is the
// section's or the settings page's own move). Scrolling content is cut along the cards' rounded
// corners at the top and the bottom, as the server list is, not along a straight line.
Item {
    id: page
    property string title
    property string parentTitle
    property bool scroll: true
    default property alias content: column.data
    property alias actions: actionsRow.data
    readonly property real contentWidth: width - 56
    signal parentClicked()

    Item {
        id: header
        x: 28
        y: 22
        width: parent.width - 56
        readonly property bool stacked: width < 700 && parentLabel.visible
        height: Math.max(40, titleLabel.y + titleLabel.implicitHeight, actionsRow.implicitHeight)
        LText {
            id: parentLabel
            visible: page.parentTitle.length > 0
            width: Math.min(implicitWidth, header.stacked ? header.width : header.width / 2)
            y: header.stacked ? 0 : 4
            text: page.parentTitle
            font.pixelSize: header.stacked ? 14 : 26
            font.weight: Font.DemiBold
            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                onClicked: page.parentClicked()
            }
        }
        LText {
            id: separator
            visible: parentLabel.visible && !header.stacked
            x: parentLabel.width
            y: 4
            text: "  ›  "
            font.pixelSize: 24
            color: Theme.inkMuted
        }
        LText {
            id: titleLabel
            x: parentLabel.visible && !header.stacked ? parentLabel.width + separator.implicitWidth : 0
            y: header.stacked ? parentLabel.height + 6 : 4
            width: Math.max(0, header.width - x - actionsRow.width)
            text: page.title
            font.pixelSize: 26
            font.weight: Font.DemiBold
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: parentLabel.visible ? Theme.inkMuted : Theme.ink
        }
        Row {
            id: actionsRow
            anchors.right: parent.right
            anchors.top: parent.top
            spacing: 4
        }
    }

    Item {
        id: viewport
        anchors.top: header.bottom
        anchors.topMargin: 14
        anchors.bottom: parent.bottom
        // Content scrolls out short of the panel's rounded edge.
        anchors.bottomMargin: page.scroll ? 14 : 0
        anchors.left: parent.left
        anchors.right: parent.right
        layer.enabled: page.scroll && GraphicsInfo.api !== GraphicsInfo.Software
        layer.textureSize: Qt.size(Math.ceil(width * Theme.uiScale * Screen.devicePixelRatio), Math.ceil(height * Theme.uiScale * Screen.devicePixelRatio))
        layer.effect: MultiEffect {
            maskEnabled: true
            maskSource: viewportShape
            maskThresholdMin: 0.5
            maskSpreadAtMin: 1.0
        }
        // The content's column with the cards' corners; the mask's texture spans the whole viewport.
        Item {
            id: viewportShape
            anchors.fill: parent
            visible: false
            layer.enabled: true
            layer.textureSize: Qt.size(Math.ceil(width * Theme.uiScale * Screen.devicePixelRatio), Math.ceil(height * Theme.uiScale * Screen.devicePixelRatio))
            Rectangle {
                x: 28
                width: parent.width - 56
                height: parent.height
                radius: Theme.cardRadius
                color: "black"
            }
        }

    Flickable {
        id: flick
        anchors.fill: parent
        contentWidth: width
        contentHeight: page.scroll ? column.implicitHeight + 10 : height
        interactive: page.scroll
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        SmoothWheel { id: wheel; flickable: flick }
        // Beside the content at the panel's edge, outside the rounded cut.
        ScrollBar.vertical: ScrollBar {
            parent: page
            x: page.width - width - 4
            y: viewport.y
            height: viewport.height
            policy: page.scroll && flick.contentHeight > flick.height ? ScrollBar.AsNeeded : ScrollBar.AlwaysOff
            contentItem: Rectangle {
                implicitWidth: 4
                radius: 2
                color: Theme.alpha(Theme.ink, parent.hovered || parent.pressed ? 0.4 : 0.22)
                // Shown while scrolling or pointed at.
                opacity: parent.active || parent.hovered || wheel.moving ? 1 : 0
                Behavior on opacity { NumberAnimation { duration: 250 } }
            }
        }

        Column {
            id: column
            x: 28
            width: flick.width - 56
            height: page.scroll ? implicitHeight : flick.height
            opacity: 0
        }
    }
    }

    NumberAnimation { running: true; target: column; property: "opacity"; from: 0; to: 1; duration: 260; easing.type: Easing.OutCubic }
}
