import QtQuick
import QtQuick.Dialogs
import LimCore
import "../../Routing.js" as Routing

// Settings → «Правила маршрутизации», Happ's library of routing profiles: adding, importing
// (clipboard, QR code), the User-Agent of geo file downloads, then every owner's profiles (the
// server list, then subscriptions). Profiles are selected on their owner's page, not here.
Page {
    id: page
    title: Theme.tr("Правила маршрутизации", "Routing rules")
    parentTitle: Theme.tr("Настройки", "Settings")
    readonly property var s: App.settings
    readonly property var library: { App.routingRevision; return App.routingLibrary() }
    signal navigate(string route)

    ReconnectHint {}

    SectionLabel {
        text: Theme.tr("Правила маршрутизации", "Routing rules")
        IconButton {
            id: more
            icon: "MoreHorizontal"
            tooltip: Theme.tr("Ещё", "More")
            onClicked: menu.toggle()
            AppMenu {
                id: menu
                x: more.width - width
                MenuEntry {
                    text: Theme.tr("Добавить профиль маршрутизации", "Add a routing profile")
                    icon: "RoutePlus"
                    onTriggered: { menu.close(); App.askRouting("owner", { purpose: "create" }) }
                }
                MenuEntry {
                    text: Theme.tr("Импортировать профиль из буфера обмена", "Import a profile from the clipboard")
                    icon: "RouteImport"
                    onTriggered: { menu.close(); App.importRouting(App.clipboardText()) }
                }
                MenuEntry {
                    text: Theme.tr("QR-Код", "QR code")
                    icon: "QrCode"
                    onTriggered: {
                        menu.close()
                        // The self-test can't answer a system file dialog.
                        if (App.isTestMode()) App.showMessage("self-test: would pick a QR image")
                        else qrPicker.open()
                    }
                }
            }
        }
    }
    Group {
        DropdownRow {
            title: "User Agent"
            options: ["chrome-win", "safari-mac", "safari-ios", "firefox", "chrome-android"]
            current: page.s.geo_user_agent
            labelOf: (v) => ({ "chrome-win": "Chrome (Windows)", "safari-mac": "Safari (macOS)", "safari-ios": "Safari (iOS)",
                               "firefox": "Firefox (Windows)", "chrome-android": "Chrome (Android)", "limcore": "LimCore" })[v] || v
            onPicked: (v) => page.s.geo_user_agent = v
        }
    }
    Hint {
        textFormat: Text.StyledText
        linkColor: Theme.primary
        text: Theme.tr("Правила маршрутизации обеспечивают гибкое управление трафиком с использованием настроек Proxy, Direct и Block. Подробную информацию см. в разделе <a href=\"faq\">Часто задаваемые вопросы.</a>",
                       "Routing rules give flexible control over traffic with Proxy, Direct and Block. See <a href=\"faq\">Frequently asked questions.</a> for details.")
        onLinkActivated: App.openUrl("https://limcore.cc/docs/routing/")
        HoverHandler { cursorShape: parent.hoveredLink.length ? Qt.PointingHandCursor : Qt.ArrowCursor }
    }

    Repeater {
        model: page.library
        Column {
            id: group
            required property var modelData
            width: parent ? parent.width : 0
            SectionLabel { text: group.modelData.ownerName }
            Group {
                Repeater {
                    model: group.modelData.profiles
                    Column {
                        id: entry
                        required property var modelData
                        required property int index
                        width: parent ? parent.width : 0
                        RowDivider { visible: entry.index > 0 }
                        RoutingProfileRow {
                            title: entry.modelData.name
                            downloading: entry.modelData.downloading
                            failed: entry.modelData.error
                            deletable: !group.modelData.json && !entry.modelData.downloading
                            onOpenRequested: page.navigate(Routing.route("routingProfile", ["lib", group.modelData.ownerId, entry.modelData.name]))
                            onDeleteRequested: App.deleteRoutingProfile(group.modelData.ownerId, entry.modelData.name)
                        }
                    }
                }
            }
        }
    }

    FileDialog {
        objectName: "importFilePicker"
        id: qrPicker
        title: Theme.tr("Выберите изображение с QR-кодом", "Choose an image with a QR code")
        nameFilters: [Theme.tr("Изображения (*.jpg *.jpeg *.png *.tif *.tiff *.bmp *.gif)", "Images (*.jpg *.jpeg *.png *.tif *.tiff *.bmp *.gif)")]
        onAccepted: App.importRoutingQr(selectedFile)
    }
}
