import QtQuick
import LimCore

// B6: a strip above the servers while geo files download ("Загрузка geo-файлов: N%"), or after a
// download failed; a click opens the downloads window.
Rectangle {
    id: banner
    readonly property var items: App.geoDownloads
    readonly property var active: items.filter((d) => d.state === "downloading")
    readonly property bool failed: items.some((d) => d.state === "error")
    readonly property int percent: {
        const known = active.filter((d) => d.progress >= 0)
        return known.length ? Math.round(known.reduce((s, d) => s + d.progress, 0) / known.length) : -1
    }
    signal clicked()

    visible: active.length > 0 || failed
    height: visible ? 40 : 0
    radius: Theme.tileRadius
    color: failed && active.length === 0 ? Theme.alpha(Theme.error, 0.14) : Theme.tile

    LText {
        anchors.left: parent.left
        anchors.leftMargin: 16
        anchors.right: parent.right
        anchors.rightMargin: 16
        anchors.verticalCenter: parent.verticalCenter
        color: banner.active.length === 0 ? Theme.error : Theme.ink
        text: banner.active.length > 0
              ? Theme.tr("Загрузка geo-файлов", "Downloading geo files") + (banner.percent >= 0 ? ": " + banner.percent + "%" : "…")
              : Theme.tr("Не удалось загрузить geo-файлы", "Couldn't download the geo files")
    }
    Rectangle {
        visible: banner.active.length > 0 && banner.percent >= 0
        anchors.left: parent.left
        anchors.bottom: parent.bottom
        anchors.margins: 1
        height: 3
        radius: 2
        width: (parent.width - 2) * Math.max(0, banner.percent) / 100
        color: Theme.primary
    }
    MouseArea {
        anchors.fill: parent
        cursorShape: Qt.PointingHandCursor
        onClicked: banner.clicked()
    }
}
