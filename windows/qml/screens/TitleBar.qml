import QtQuick
import QtQuick.Window
import LimCore

// The window's own title strip (the system caption is off, WindowChrome): the window colour,
// the logo over the rail's column at the left, minimize / maximize / close at the right. The rest of the strip drags the
// window and maximizes it on a double click (Windows does that, Chrome.titleHeight high).
Item {
    id: bar
    readonly property var win: Window.window
    readonly property bool maximized: win && win.visibility === Window.Maximized
    height: Chrome.titleHeight

    // The app's own icon (its dark tile and shield, as on the desktop shortcut) and its name,
    // in the window's corner where Windows puts an app's icon.
    Row {
        x: 12
        anchors.verticalCenter: parent.verticalCenter
        spacing: 9
        Image {
            anchors.verticalCenter: parent.verticalCenter
            width: 20; height: 20
            source: "qrc:/qt/qml/LimCore/resources/limcore.png"
            sourceSize: Qt.size(64, 64)
            mipmap: true
            smooth: true
        }
        LText {
            anchors.verticalCenter: parent.verticalCenter
            text: "LimCore"
            // Windows 11's display face for the name (Segoe UI where it's missing).
            font.family: Qt.fontFamilies().indexOf("Segoe UI Variable Display") >= 0 ? "Segoe UI Variable Display" : Theme.font
            font.pixelSize: 13
            font.weight: Font.DemiBold
            font.letterSpacing: 0.4
        }
    }

    // Linux: the strip moves the window through the window manager (on Windows WindowChrome
    // answers Windows' own hit tests) and maximizes it on a double click.
    Item {
        anchors.fill: parent
        enabled: Qt.platform.os !== "windows" && !App.gameMode
        DragHandler {
            target: null
            grabPermissions: PointerHandler.CanTakeOverFromAnything
            onActiveChanged: if (active) bar.win.startSystemMove()
        }
        TapHandler {
            gesturePolicy: TapHandler.DragThreshold
            onDoubleTapped: bar.maximized ? bar.win.showNormal() : bar.win.showMaximized()
        }
    }

    Row {
        anchors.right: parent.right
        height: parent.height
        // Game Mode: one full-screen window, closed with the cross.
        WindowButton { visible: !App.gameMode; glyph: "minimize"; onClicked: bar.win.showMinimized() }
        WindowButton { visible: !App.gameMode; glyph: bar.maximized ? "restore" : "maximize"; onClicked: bar.maximized ? bar.win.showNormal() : bar.win.showMaximized() }
        WindowButton { glyph: "close"; onClicked: bar.win.close() }
    }

    component WindowButton: Rectangle {
        id: button
        property string glyph
        signal clicked()
        width: Chrome.buttonWidth
        height: parent.height
        // Close turns red under the pointer, as everywhere on Windows.
        readonly property bool danger: glyph === "close"
        color: mouse.pressed ? (danger ? "#A52A1D" : Theme.alpha(Theme.ink, 0.14))
             : mouse.containsMouse ? (danger ? "#C42B1C" : Theme.alpha(Theme.ink, 0.08)) : "transparent"
        Behavior on color { ColorAnimation { duration: 120 } }
        readonly property color ink: danger && mouse.containsMouse ? "#FFFFFF" : Theme.ink

        // 10 px glyphs drawn with 1 px lines, like the system's.
        Item {
            anchors.centerIn: parent
            width: 10; height: 10
            Rectangle {
                visible: button.glyph === "minimize"
                anchors.verticalCenter: parent.verticalCenter
                width: 10; height: 1
                color: button.ink
            }
            Rectangle {
                visible: button.glyph === "maximize"
                anchors.fill: parent
                color: "transparent"
                border.width: 1
                border.color: button.ink
                radius: 1.5
            }
            Item {
                visible: button.glyph === "restore"
                anchors.fill: parent
                Rectangle {
                    x: 2; y: 0; width: 8; height: 8
                    color: "transparent"
                    border.width: 1
                    border.color: button.ink
                    radius: 1.5
                }
                Rectangle {
                    x: 0; y: 2; width: 8; height: 8
                    color: button.color.a > 0 ? Qt.tint(Theme.window, button.color) : Theme.window
                    border.width: 1
                    border.color: button.ink
                    radius: 1.5
                }
            }
            Repeater {
                model: button.glyph === "close" ? [45, -45] : []
                Rectangle {
                    required property int modelData
                    anchors.centerIn: parent
                    width: 13; height: 1
                    antialiasing: true
                    rotation: modelData
                    color: button.ink
                }
            }
        }
        MouseArea {
            id: mouse
            anchors.fill: parent
            hoverEnabled: true
            onClicked: button.clicked()
        }
    }
}
