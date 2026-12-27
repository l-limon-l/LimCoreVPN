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
    readonly property real contentWidth: Math.max(0, width - gutter * 2)
    readonly property int gutter: width < 550 ? 16 : 28
    signal parentClicked()

    Item {
        id: header
        x: page.gutter
        y: page.width < 550 ? 14 : 22
        width: page.contentWidth
        readonly property bool stacked: width < 700 && parentLabel.visible
        height: Math.max(40, titleLabel.y + titleLabel.implicitHeight, actionsRow.implicitHeight)
        LText {
            id: parentLabel
            visible: page.parentTitle.length > 0
            width: Math.min(implicitWidth, header.stacked ? Math.max(0, header.width - actionsRow.width) : header.width / 2)
            y: header.stacked ? 0 : titleLabel.y + Math.round((titleLabel.font.pixelSize - font.pixelSize) * 0.7)
            text: page.parentTitle
            color: activeFocus ? Theme.primary : Theme.inkMuted
            font.pixelSize: header.stacked ? 14 : 18
            font.underline: activeFocus || crumbMouse.containsMouse
            activeFocusOnTab: visible
            Accessible.role: Accessible.Link
            Accessible.name: page.parentTitle
            Accessible.onPressAction: page.parentClicked()
            Keys.onReturnPressed: page.parentClicked()
            Keys.onEnterPressed: page.parentClicked()
            Keys.onSpacePressed: page.parentClicked()
            font.weight: Font.DemiBold
            MouseArea {
                id: crumbMouse
                anchors.fill: parent
                anchors.margins: -4
                hoverEnabled: true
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
            y: header.stacked ? Math.max(parentLabel.height + 6, actionsRow.height) : 4
            width: Math.max(0, header.width - x - (header.stacked ? 0 : actionsRow.width))
            text: page.title
            font.pixelSize: page.width < 550 ? 22 : 26
            font.weight: Font.DemiBold
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: Theme.ink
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
        anchors.topMargin: page.width < 550 ? 4 : 10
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
                x: page.gutter
                width: page.contentWidth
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
            x: page.gutter
            width: page.contentWidth
            height: page.scroll ? implicitHeight : flick.height
            opacity: 0
        }
    }
    }

    NumberAnimation { running: true; target: column; property: "opacity"; from: 0; to: 1; duration: 260; easing.type: Easing.OutCubic }
}
