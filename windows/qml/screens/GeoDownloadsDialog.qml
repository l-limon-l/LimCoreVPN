import QtQuick
import LimCore
import "../Format.js" as Format

// B6: every geo download of the routing profiles, a card each: profile and owner, the file,
// progress (a running stripe when the size is unknown), downloaded/total, or the error with
// Retry and Open the profile. Finished cards leave by themselves after a few seconds.
Dialog {
    id: dialog
    title: Theme.tr("Менеджер загрузок", "Downloads")
    cardWidth: 520

    LText {
        visible: App.geoDownloads.length === 0
        width: parent.width
        text: Theme.tr("Нет активных загрузок geo-файлов", "No geo file downloads")
        color: Theme.inkMuted
    }
    Repeater {
        model: App.geoDownloads
        delegate: Rectangle {
            id: card
            required property var modelData
            width: parent ? parent.width : 0
            height: column.implicitHeight + 24
            radius: Theme.tileRadius
            color: modelData.state === "error" ? Theme.alpha(Theme.error, 0.10) : Theme.tile
            Column {
                id: column
                x: 14
                y: 12
                width: parent.width - 28
                spacing: 6
                LText {
                    width: parent.width
                    text: (card.modelData.profile || "") + " · " + (card.modelData.owner || "")
                    font.weight: Font.DemiBold
                }
                LText {
                    width: parent.width
                    color: Theme.inkMuted
                    text: card.modelData.state === "done" ? card.modelData.file + " — " + Theme.tr("загружено", "downloaded")
                          : card.modelData.state === "error" ? card.modelData.error
                          : card.modelData.file + (card.modelData.total > 0
                                ? "  " + Format.bytes(card.modelData.done, Theme.ru) + " / " + Format.bytes(card.modelData.total, Theme.ru) + "  " + card.modelData.progress + "%"
                                : "")
                    wrapMode: Text.Wrap
                    elide: Text.ElideNone
                }
                // Progress: a bar, or a stripe running back and forth while the size is unknown.
                Rectangle {
                    visible: card.modelData.state === "downloading"
                    width: parent.width
                    height: 4
                    radius: 2
                    color: Theme.outlineVariant
                    clip: true
                    Rectangle {
                        id: bar
                        height: parent.height
                        radius: 2
                        color: Theme.primary
                        width: card.modelData.progress >= 0 ? parent.width * card.modelData.progress / 100 : parent.width / 4
                        SequentialAnimation on x {
                            running: !Theme.reduceMotion && card.modelData.state === "downloading" && card.modelData.progress < 0
                            loops: Animation.Infinite
                            NumberAnimation { from: 0; to: bar.parent.width * 3 / 4; duration: 900; easing.type: Easing.InOutQuad }
                            NumberAnimation { from: bar.parent.width * 3 / 4; to: 0; duration: 900; easing.type: Easing.InOutQuad }
                        }
                    }
                }
                Flow {
                    width: parent.width
                    visible: card.modelData.state === "error"
                    spacing: 16
                    TextAction {
                        text: Theme.tr("Повторить", "Retry")
                        onClicked: App.retryGeo(card.modelData.profileId)
                    }
                    TextAction {
                        text: Theme.tr("Открыть профиль", "Open the profile")
                        onClicked: {
                            dialog.close()
                            App.openRoutingProfile(card.modelData.profileId)
                        }
                    }
                    TextAction {
                        text: Theme.tr("Скрыть", "Dismiss")
                        onClicked: App.dismissGeo(card.modelData.profileId)
                    }
                }
            }
        }
    }

    buttons: [
        PrimaryButton {
            text: Theme.tr("Закрыть", "Close")
            onClicked: dialog.close()
        }
    ]
}
