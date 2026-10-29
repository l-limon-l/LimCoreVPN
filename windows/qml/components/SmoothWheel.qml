import QtQuick

// Mouse-wheel scrolling for a Flickable: every notch glides on towards one target that further
// notches move on, instead of Qt's own per-notch flick, which starts and stops abruptly.
// Touchpads (pixel deltas) move the content directly. Put it inside the Flickable it scrolls.
WheelHandler {
    id: wheel
    required property Flickable flickable
    // Pixels per wheel notch.
    property real step: 110
    readonly property bool moving: glide.running
    property real goal: 0
    target: null
    acceptedDevices: PointerDevice.Mouse | PointerDevice.TouchPad

    function bottom() { return flickable.originY + Math.max(0, flickable.contentHeight - flickable.height) }

    onWheel: (event) => {
        const f = flickable
        const dy = event.pixelDelta.y !== 0 ? event.pixelDelta.y : event.angleDelta.y / 120 * step
        const top = f.originY
        const end = bottom()
        // Nothing to scroll here, or a sideways turn: let whatever is under it have the wheel.
        if (dy === 0 || !f.interactive || end <= top) { event.accepted = false; return }
        const from = glide.running ? goal : f.contentY
        const to = Math.max(top, Math.min(end, from - dy))
        if (to === from && !glide.running) { event.accepted = false; return }
        if (event.pixelDelta.y !== 0) {
            glide.stop()
            f.contentY = to
            return
        }
        goal = to
        glide.stop()
        glide.from = f.contentY
        glide.to = to
        glide.start()
    }

    // A drag or a flick of its own takes over from a glide.
    property Connections drag: Connections {
        target: wheel.flickable
        function onMovementStarted() { glide.stop() }
    }

    property NumberAnimation glide: NumberAnimation {
        target: wheel.flickable
        property: "contentY"
        duration: 280
        easing.type: Easing.OutCubic
    }
}
