import QtQuick
import QtQuick.Controls.Basic
import LimCore

// The routing dialogs, wherever the question comes from (a page, a link, a connection): the owner
// picker, the name of a new profile, replacing a profile of the same name, copying one from
// another subscription, and Xray refusing the geo files at connect (spec 2.6, 2.7, 2.9, 3.6, 5.2).
Item {
    id: dialogs

    Connections {
        target: App
        function onRoutingAsked(kind, args) {
            switch (kind) {
            case "owner": ownerPicker.ask(args.purpose || "import"); break
            case "name": nameDialog.ask(args.ownerId); break
            case "replace": replaceDialog.open(); break
            case "copy": copyDialog.ask(args.ownerId); break
            case "geoError": geoDialog.ask(args.text || ""); break
            }
        }
    }

    // «В какую подписку добавить данный профиль?»: the server list, then subscriptions that aren't JSON.
    Dialog {
        id: ownerPicker
        objectName: "routingOwnerPicker"
        property string purpose: "import"
        property var choices: []
        title: Theme.tr("В какую подписку добавить данный профиль?", "Which subscription should this profile be added to?")
        function ask(why) {
            purpose = why
            choices = App.routingOwnerChoices()
            open()
        }
        // Closed without a choice: the import waiting for it is dropped.
        onClosed: if (purpose === "import") App.confirmRoutingReplace(false)
        Rectangle {
            width: parent.width
            // At most six rows show, then the list scrolls.
            height: Math.min(ownerPicker.choices.length, 6) * Theme.rowHeight
            radius: Theme.cardRadius
            color: Theme.tile
            clip: true
            ListView {
                anchors.fill: parent
                model: ownerPicker.choices
                boundsBehavior: Flickable.StopAtBounds
                ScrollBar.vertical: ScrollBar {}
                delegate: NavRow {
                    required property var modelData
                    width: ListView.view.width
                    title: modelData.name
                    onClicked: {
                        const purpose = ownerPicker.purpose
                        ownerPicker.purpose = ""
                        ownerPicker.close()
                        if (purpose === "create") nameDialog.ask(modelData.id)
                        else App.chooseRoutingOwner(modelData.id)
                    }
                }
            }
        }
        buttons: [ TextAction { text: Theme.tr("Отмена", "Cancel"); onClicked: ownerPicker.close() } ]
    }

    // «Пожалуйста, введите имя»: a new default profile in the owner.
    Dialog {
        id: nameDialog
        objectName: "routingNameDialog"
        property string ownerId
        property string error
        title: Theme.tr("Пожалуйста, введите имя", "Please enter a name")
        function ask(owner) {
            ownerId = owner
            error = ""
            nameField.input.text = ""
            open()
            nameField.input.forceActiveFocus()
        }
        function create() {
            if (nameField.input.text.trim().length === 0) return
            error = App.createRoutingProfile(ownerId, nameField.input.text)
            if (error.length === 0) close()
        }
        InlineField {
            id: nameField
            objectName: "routingNameField"
            width: parent.width
            placeholder: Theme.tr("Заголовок", "Title")
            input.maximumLength: 127
            onEdited: nameDialog.error = ""
            onAccepted: nameDialog.create()
        }
        LText {
            width: parent.width
            horizontalAlignment: Text.AlignRight
            text: nameField.input.text.length + "/127"
            font.pixelSize: 11
            color: Theme.inkMuted
        }
        LText {
            visible: nameDialog.error.length > 0
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            text: nameDialog.error
            color: Theme.error
        }
        buttons: [
            TextAction { text: Theme.tr("Отмена", "Cancel"); onClicked: nameDialog.close() },
            PrimaryButton {
                text: Theme.tr("Создать", "Create")
                enabled: nameField.input.text.trim().length > 0
                onClicked: nameDialog.create()
            }
        ]
    }

    // A profile of that name is there already: replace it?
    Dialog {
        id: replaceDialog
        objectName: "routingReplaceDialog"
        property bool answered: false
        title: Theme.tr("Профиль маршрутизации", "Routing profile")
        onAboutToShow: answered = false
        onClosed: if (!answered) App.confirmRoutingReplace(false)
        LText {
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: Theme.inkMuted
            font.pixelSize: 14
            text: Theme.tr("Профиль маршрутизации с таким именем уже есть. Вы хотите его заменить?", "A routing profile with this name already exists. Do you want to replace it?")
        }
        buttons: [
            TextAction { text: Theme.tr("Отмена", "Cancel"); onClicked: replaceDialog.close() },
            PrimaryButton {
                text: Theme.tr("Заменить", "Replace")
                onClicked: {
                    replaceDialog.answered = true
                    replaceDialog.close()
                    App.confirmRoutingReplace(true)
                }
            }
        ]
    }

    // «Скопировать из другой подписки»: profiles of the other owners, except damaged or not downloaded ones.
    Dialog {
        id: copyDialog
        objectName: "routingCopyDialog"
        property string ownerId
        property var sources: []
        property int chosen: -1
        title: Theme.tr("Скопировать из другой подписки", "Copy from another subscription")
        function ask(owner) {
            ownerId = owner
            sources = App.routingCopySources(owner)
            chosen = -1
            open()
        }
        LText {
            visible: copyDialog.sources.length === 0
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            color: Theme.inkMuted
            text: Theme.tr("Нет профилей маршрутизации, доступных для копирования", "No routing profiles available to copy")
        }
        Group {
            visible: copyDialog.sources.length > 0
            Repeater {
                model: copyDialog.sources
                RadioRow {
                    required property var modelData
                    required property int index
                    title: modelData.label
                    selected: copyDialog.chosen === index
                    onClicked: copyDialog.chosen = index
                }
            }
        }
        buttons: [
            TextAction { text: Theme.tr("Закрыть", "Close"); onClicked: copyDialog.close() },
            PrimaryButton {
                text: "OK"
                enabled: copyDialog.chosen >= 0
                onClicked: {
                    const source = copyDialog.sources[copyDialog.chosen]
                    copyDialog.close()
                    App.copyRouting(source.ownerId, source.name, copyDialog.ownerId)
                }
            }
        ]
    }

    // «Ошибка Geo файлов»: Xray refused the profile's files. Update them, or connect without the profile.
    Dialog {
        id: geoDialog
        objectName: "routingGeoDialog"
        property string error
        property bool updating: false
        property var profile: ({})
        readonly property var info: { App.routingRevision; return App.routingProfileInfo(profile.ownerId || "", profile.name || "") }
        title: Theme.tr("Ошибка Geo файлов", "Geo file error")
        cardWidth: 520
        function ask(text) {
            error = text
            profile = App.failedGeoProfile()
            updating = false
            open()
        }
        Connections {
            target: App
            // Both files are in: the dialog has done its job.
            function onGeoChanged() { if (geoDialog.opened && geoDialog.updating && geoDialog.info.downloading !== true) geoDialog.close() }
        }
        LText {
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            text: geoDialog.error
            color: Theme.error
            font.family: Theme.mono
        }
        LText {
            width: parent.width
            wrapMode: Text.Wrap
            elide: Text.ElideNone
            textFormat: Text.StyledText
            color: Theme.inkMuted
            text: Theme.tr("Вы можете обновить geo файлы текущего профиля, нажав кнопку <b>Обновить</b>, а затем перезапустить VPN. Или вы можете запустить VPN без профиля маршрутизации, нажав кнопку <b>Запустить</b>",
                           "You can update the current profile's geo files with <b>Update</b> and then restart the VPN. Or you can start the VPN without the routing profile with <b>Start</b>")
        }
        Row {
            visible: geoDialog.updating
            spacing: 8
            MorphIcon {
                width: 16; height: 16
                anchors.verticalCenter: parent.verticalCenter
                icon: "LoaderCircle"
                color: Theme.inkMuted
                RotationAnimation on rotation { running: geoDialog.updating; loops: Animation.Infinite; from: 0; to: 360; duration: 900 }
            }
            LText {
                anchors.verticalCenter: parent.verticalCenter
                text: Theme.tr("Загрузка geo файлов: ", "Downloading geo files: ") + (geoDialog.info.progress || 0) + "%"
            }
        }
        buttons: [
            SecondaryButton {
                text: Theme.tr("Обновить", "Update")
                onClicked: {
                    geoDialog.updating = true
                    App.updateFailedGeo()
                }
            },
            PrimaryButton {
                text: Theme.tr("Запустить", "Start")
                onClicked: {
                    geoDialog.close()
                    App.connectWithoutRouting()
                }
            }
        ]
    }
}
