import QtQuick
import QtQuick.Controls.Basic
import LimCore

// A routing profile in Happ's layout: its title, the proxy settings (global proxy, domain
// strategy), the DNS servers, its own geo files, and the Proxy / Direct / Block rules.
Page {
    id: page
    property string profileId
    property var fields: App.routingProfile(profileId)
    property string error
    title: profileId.length ? (fields.name || "") : Theme.tr("Новый профиль", "New profile")
    parentTitle: Theme.tr("Правила маршрутизации", "Routing rules")
    signal done()

    function set(key, value) {
        const f = Object.assign({}, fields)
        f[key] = value
        fields = f
        error = ""
    }
    function save() {
        error = App.saveRoutingProfile(fields)
        if (error.length === 0) {
            App.showMessage(Theme.tr("Профиль сохранён", "Profile saved"))
            done()
        }
    }

    actions: [
        PrimaryButton {
            width: 140
            text: Theme.tr("Сохранить", "Save")
            onClicked: page.save()
        }
    ]

    LText {
        visible: page.error.length > 0
        width: parent.width
        topPadding: 4
        text: page.error
        color: Theme.error
    }
    SectionLabel { text: Theme.tr("Основные", "General") }
    Group {
        TextRow { title: Theme.tr("Название", "Title"); fieldWidth: 280; value: page.fields.name; onEdited: (v) => page.set("name", v) }
    }

    SectionLabel { text: Theme.tr("Настройки прокси", "Proxy settings") }
    Group {
        SwitchRow {
            title: Theme.tr("Глобальный прокси", "Global proxy")
            subtitle: Theme.tr("Если выключить, весь трафик пойдёт в обход прокси, кроме указанного в правилах Proxy.",
                               "When off, all traffic bypasses the proxy except what the Proxy rules list.")
            checked: page.fields.globalProxy === true
            onToggled: (v) => page.set("globalProxy", v)
        }
        RowDivider {}
        DropdownRow {
            title: Theme.tr("Стратегия доменов", "Domain strategy")
            options: App.domainStrategies()
            current: page.fields.domainStrategy
            onPicked: (v) => page.set("domainStrategy", v)
        }
        RowDivider {}
        SwitchRow { title: Theme.tr("Включить fake DNS", "Enable fake DNS"); checked: page.fields.fakeDns === true; onToggled: (v) => page.set("fakeDns", v) }
    }

    SectionLabel { text: Theme.tr("Удалённый DNS (через прокси)", "Remote DNS (through the proxy)") }
    Group {
        DropdownRow { title: Theme.tr("Тип", "Type"); options: ["DoH", "DoU"]; current: page.fields.remoteDnsType; onPicked: (v) => page.set("remoteDnsType", v) }
        RowDivider {}
        TextRow { title: Theme.tr("Домен (URL)", "Domain (URL)"); fieldWidth: 320; value: page.fields.remoteDnsDomain; placeholder: "https://cloudflare-dns.com/dns-query"; onEdited: (v) => page.set("remoteDnsDomain", v) }
        RowDivider {}
        TextRow { title: "IP"; fieldWidth: 180; value: page.fields.remoteDnsIp; placeholder: "1.1.1.1"; onEdited: (v) => page.set("remoteDnsIp", v) }
    }
    SectionLabel { text: Theme.tr("Внутренний DNS (напрямую)", "Domestic DNS (direct)") }
    Group {
        DropdownRow { title: Theme.tr("Тип", "Type"); options: ["DoH", "DoU"]; current: page.fields.domesticDnsType; onPicked: (v) => page.set("domesticDnsType", v) }
        RowDivider {}
        TextRow { title: Theme.tr("Домен (URL)", "Domain (URL)"); fieldWidth: 320; value: page.fields.domesticDnsDomain; onEdited: (v) => page.set("domesticDnsDomain", v) }
        RowDivider {}
        TextRow { title: "IP"; fieldWidth: 180; value: page.fields.domesticDnsIp; placeholder: "77.88.8.8"; onEdited: (v) => page.set("domesticDnsIp", v) }
    }
    Hint { text: Theme.tr("DNS профиля применяется к серверам из ссылок; JSON-конфигурации сохраняют свой DNS.", "The profile's DNS applies to servers from links; JSON configs keep their own DNS.") }
    RuleBox { title: Theme.tr("Статические записи DNS (хост IP, по одной на строку)", "Static DNS hosts (host IP, one per line)"); key: "dnsHosts" }

    SectionLabel { text: Theme.tr("Geo-файлы", "Geo files") }
    Group {
        TextRow { title: "geoip URL"; fieldWidth: 360; value: page.fields.geoipUrl; onEdited: (v) => page.set("geoipUrl", v) }
        RowDivider {}
        TextRow { title: "geosite URL"; fieldWidth: 360; value: page.fields.geositeUrl; onEdited: (v) => page.set("geositeUrl", v) }
    }

    SectionLabel { text: Theme.tr("Правила", "Rules") }
    Hint { text: Theme.tr("По одному на строку: домены (domain:, full:, keyword:, regexp:, geosite:) и IP (CIDR, geoip:).",
                          "One per line: domains (domain:, full:, keyword:, regexp:, geosite:) and IPs (CIDR, geoip:).") }
    RuleBox { title: "Proxy — " + Theme.tr("домены", "domains"); key: "proxyDomains" }
    RuleBox { title: "Proxy — IP"; key: "proxyIps" }
    RuleBox { title: "Direct — " + Theme.tr("домены", "domains"); key: "directDomains" }
    RuleBox { title: "Direct — IP"; key: "directIps" }
    RuleBox { title: "Block — " + Theme.tr("домены", "domains"); key: "blockDomains" }
    RuleBox { title: "Block — IP"; key: "blockIps" }

    component RuleBox: Column {
        id: box
        property string title
        property string key
        width: parent ? parent.width : 0
        spacing: 6
        topPadding: 12
        LText { text: box.title; font.weight: Font.DemiBold }
        Rectangle {
            width: parent.width
            height: 110
            radius: Theme.controlRadius
            color: Theme.surfaceContainerLowest
            border.color: area.activeFocus ? Theme.alpha(Theme.primary, 0.6) : Theme.outlineVariant
            ScrollView {
                anchors.fill: parent
                anchors.margins: 2
                TextArea {
                    id: area
                    text: page.fields[box.key] || ""
                    wrapMode: TextArea.NoWrap
                    color: Theme.ink
                    selectionColor: Theme.alpha(Theme.primary, 0.35)
                    font.family: Theme.mono
                    font.pixelSize: 12
                    background: null
                    onTextChanged: if (activeFocus) page.set(box.key, text)
                }
            }
        }
    }
}
