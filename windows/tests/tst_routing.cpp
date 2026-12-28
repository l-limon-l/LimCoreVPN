#include "core/RoutingManager.h"
// Routing profiles per owner (docs/happ-spec/routing.md): payloads and links of Happ, INCY and
// v2RayTun, the export format, the list editor's classification, the Xray config a profile turns
// into, the move of the older global profiles, and the geo files' protobuf lists.
#include "core/ConnectionManager.h"
#include "core/GeoData.h"
#include "data/ConnectionOptions.h"
#include "data/RoutingProfile.h"
#include "parser/ShareLinkParser.h"
#include "parser/SubscriptionParser.h"
#include "xray/XrayConfigBuilder.h"

#include <QJsonArray>
#include <QSet>
#include <QJsonDocument>
#include <QJsonObject>
#include <QRegularExpression>
#include <QTemporaryDir>
#include <QTest>

using namespace limcore;
namespace X = limcore::XrayConfigBuilder;

namespace {

QJsonObject parse(const QString &json) { return QJsonDocument::fromJson(json.toUtf8()).object(); }
QJsonArray rulesOf(const QJsonObject &config) { return config[QStringLiteral("routing")].toObject()[QStringLiteral("rules")].toArray(); }

QStringList strings(const QJsonValue &v)
{
    QStringList r;
    for (const auto &e : v.toArray()) r << e.toString();
    return r;
}

QString base64(const QString &text) { return QString::fromLatin1(text.toUtf8().toBase64()); }

/** What a rule sends where: "domain>limcore-block", "ip>proxy". */
QString describe(const QJsonObject &rule)
{
    const QString field = rule.contains(QStringLiteral("domain")) ? QStringLiteral("domain") : rule.contains(QStringLiteral("ip")) ? QStringLiteral("ip") : QStringLiteral("other");
    const QString target = rule.contains(QStringLiteral("balancerTag")) ? rule[QStringLiteral("balancerTag")].toString() : rule[QStringLiteral("outboundTag")].toString();
    return field + QLatin1Char('>') + target;
}

/** The payload hydraponique/roscomvpn-routing's HAPP/*.DEEPLINK generator sends (with its extra keys). */
const QString RoscomPayload = QStringLiteral(R"({
    "Name": "RoscomVPN", "GlobalProxy": "true", "UseChunkFiles": "true",
    "RemoteDns": "1.1.1.1", "DomesticDns": "77.88.8.8",
    "RemoteDNSType": "DoH", "RemoteDNSDomain": "https://cloudflare-dns.com/dns-query", "RemoteDNSIP": "1.1.1.1",
    "DomesticDNSType": "DoU", "DomesticDnsDomain": "", "DomesticDNSIP": "77.88.8.8",
    "Geoipurl": "https://github.com/hydraponique/roscomvpn-geoip/releases/latest/download/geoip.dat",
    "GeoSiteUrl": "https://github.com/hydraponique/roscomvpn-geosite/releases/latest/download/geosite.dat",
    "LastUpdated": "1761000000", "DnsHosts": {},
    "DirectSites": ["geosite:private", "geosite:category-ru", "domain:ya.ru"],
    "DirectIp": ["geoip:private", "geoip:ru"],
    "ProxySites": ["geosite:youtube"], "ProxyIp": [],
    "BlockSites": ["geosite:category-ads-all"], "BlockIp": [],
    "DomainStrategy": "IPIfNonMatch", "FakeDNS": "false", "RouteOrder": "block-proxy-direct"
})");

/** A share-link config with a profile applied. */
QJsonObject applied(const RoutingProfile &profile, const std::function<void(ConfigTweaks &)> &more = {})
{
    const QString config = X::fromOutbound(ShareLinkParser::parse(QStringLiteral("trojan://p@t.example.com:443#T"))->outbound);
    ConfigTweaks tweaks;
    tweaks.routing = profile;
    if (more) more(tweaks);
    return parse(X::applyTweaks(config, tweaks));
}

/** Rules the profile added: after the DNS rules, before the config's own private-networks rule. */
QStringList profileRules(const QJsonObject &config)
{
    QStringList r;
    for (const auto &v : rulesOf(config)) {
        const QJsonObject rule = v.toObject();
        if (rule.contains(QStringLiteral("ruleTag")) || rule[QStringLiteral("outboundTag")].toString() == QLatin1String("dns-out")) continue;
        if (rule[QStringLiteral("outboundTag")].toString() == QLatin1String("direct")) break;  // the config's own
        r << describe(rule);
    }
    return r;
}

}  // namespace

class Routing : public QObject {
    Q_OBJECT

private slots:
    // B6: geo download errors in words.
    void geoErrorsInWords()
    {
        using limcore::RoutingManager;
        QVERIFY(RoutingManager::errorText(QStringLiteral("geoip.dat: HTTP 404")).contains(QStringLiteral("404")));
        QVERIFY(RoutingManager::errorText(QStringLiteral("geoip.dat: HTTP 404")) != QStringLiteral("geoip.dat: HTTP 404"));
        const QString notGeo = RoutingManager::errorText(QStringLiteral("geosite.dat: not a geo file"));
        const QString timeout = RoutingManager::errorText(QStringLiteral("Get \"https://x\": context deadline exceeded"));
        QVERIFY(notGeo != timeout);
        QVERIFY(!notGeo.contains(QStringLiteral("not a geo file")));
        const auto tooLarge = RoutingManager::errorText(QStringLiteral("geosite.dat: too large (limit 256 MiB)"));
        QVERIFY(tooLarge.contains(QStringLiteral("geosite.dat")));
        QVERIFY(tooLarge.contains(QStringLiteral("256")));
        QVERIFY(!tooLarge.contains(QStringLiteral("too large")));
        QVERIFY(!RoutingManager::errorText(QStringLiteral("geoip.dat: too large")).contains(QStringLiteral("256")));
        QCOMPARE(RoutingManager::errorText(QStringLiteral("odd")), QStringLiteral("odd"));
    }
    void importsTheRoscomvpnPayloadFromEveryScheme()
    {
        for (const QString &prefix : {QStringLiteral("happ://routing/onadd/"), QStringLiteral("limcore://routing/onadd/"), QStringLiteral("INCY://routing/onadd/")}) {
            const RoutingImport imp = RoutingImport::parse(prefix + base64(RoscomPayload));
            QVERIFY2(imp.profile, qPrintable(prefix + imp.error));
            QVERIFY(imp.action == RoutingImport::Action::OnAdd);
            const RoutingProfile &p = *imp.profile;
            QCOMPARE(p.name, QStringLiteral("RoscomVPN"));
            QVERIFY(p.globalProxy);
            QCOMPARE(p.routeOrder, QStringLiteral("block-proxy-direct"));
            QCOMPARE(p.domesticDnsType, QStringLiteral("DoU"));
            QCOMPARE(p.domesticDnsIp, QStringLiteral("77.88.8.8"));
            // An empty value keeps the default; GeoSiteUrl matches Geositeurl.
            QCOMPARE(p.domesticDnsDomain, QStringLiteral("https://dns.google/dns-query"));
            QVERIFY(p.geositeUrl.contains(QLatin1String("roscomvpn-geosite")));
            QCOMPARE(p.directDomains, (QStringList{QStringLiteral("geosite:private"), QStringLiteral("geosite:category-ru"), QStringLiteral("domain:ya.ru")}));
            QCOMPARE(p.directIps, (QStringList{QStringLiteral("geoip:private"), QStringLiteral("geoip:ru")}));
            // An empty DnsHosts keeps the default hosts.
            QCOMPARE(p.dnsHosts.value(QStringLiteral("dns.google")), QStringLiteral("8.8.8.8"));
            QCOMPARE(p.lastUpdated, qint64(1761000000));
            QVERIFY(imp.hasLastUpdated);
        }
        // URL-safe base64 without padding, and the JSON as it is.
        QString urlSafe = base64(RoscomPayload).replace(QLatin1Char('+'), QLatin1Char('-')).replace(QLatin1Char('/'), QLatin1Char('_'));
        urlSafe.remove(QLatin1Char('='));
        QVERIFY(RoutingImport::parse(QStringLiteral("happ://routing/add/") + urlSafe).profile);
        const RoutingImport plain = RoutingImport::parse(RoscomPayload);
        QVERIFY(plain.profile && plain.action == RoutingImport::Action::Add);
    }

    void payloadDefaultsAndValidation()
    {
        const RoutingImport minimal = RoutingImport::parse(QStringLiteral(R"({"name": "", "globalproxy": "TRUE", "routeorder": "up-down", "fakedns": true, "directip": []})"));
        QVERIFY(minimal.profile);
        QCOMPARE(minimal.profile->name, QStringLiteral("Default"));
        QVERIFY(minimal.profile->globalProxy);
        QVERIFY(minimal.profile->fakeDns);
        QCOMPARE(minimal.profile->routeOrder, RoutingProfile::DefaultRouteOrder);
        QCOMPARE(minimal.profile->directIps, RoutingProfile::LanNetworks);
        QCOMPARE(minimal.profile->geoipUrl, RoutingProfile::DefaultGeoipUrl);
        QVERIFY(!minimal.hasLastUpdated);
        QVERIFY(minimal.profile->lastUpdated > 0);
        const RoutingImport off = RoutingImport::parse(QStringLiteral(R"({"Name": "x", "GlobalProxy": false, "LastUpdated": 1700000000})"));
        QVERIFY(off.profile && !off.profile->globalProxy && off.profile->lastUpdated == 1700000000);

        QVERIFY(!RoutingImport::parse(QStringLiteral("{}")).profile);
        QVERIFY(!RoutingImport::parse(QStringLiteral("happ://routing/add/@@@not-base64")).error.isEmpty());
        QVERIFY(!RoutingImport::parse(QStringLiteral("happ://routing/add/") + base64(QStringLiteral("[1,2]"))).profile);
        const RoutingImport longName = RoutingImport::parse(QStringLiteral("{\"Name\": \"%1\"}").arg(QString(128, QLatin1Char('n'))));
        QVERIFY(!longName.profile && !longName.error.isEmpty());

        QVERIFY(RoutingImport::parse(QStringLiteral("happ://routing/off")).action == RoutingImport::Action::Off);
        QVERIFY(RoutingImport::parse(QStringLiteral("incy://routing/off")).ok());
        QVERIFY(RoutingImport::isLink(QStringLiteral("v2rayTun://import_route/abc")));
        QVERIFY(!RoutingImport::isLink(QStringLiteral("happ://add/https://x")));
    }

    void exportKeepsHappsKeyOrderAndRoundTrips()
    {
        const RoutingImport imported = RoutingImport::parse(RoscomPayload);
        QVERIFY(imported.profile);
        const RoutingProfile p = *imported.profile;
        const QString json = RoutingProfile::exportJson(p);
        static const QRegularExpression key(QStringLiteral("^\\s*\"([A-Za-z]+)\":"), QRegularExpression::MultilineOption);
        QStringList keys;
        for (auto it = key.globalMatch(json); it.hasNext();) {
            const QString k = it.next().captured(1);
            // DnsHosts' own entries are nested deeper.
            if (k != QLatin1String("cloudflare") && !keys.contains(k)) keys << k;
        }
        const QStringList expected{
            QStringLiteral("BlockIp"), QStringLiteral("BlockSites"), QStringLiteral("DirectIp"), QStringLiteral("DirectSites"), QStringLiteral("DnsHosts"),
            QStringLiteral("DomainStrategy"), QStringLiteral("DomesticDNSDomain"), QStringLiteral("DomesticDNSIP"), QStringLiteral("DomesticDNSType"),
            QStringLiteral("FakeDNS"), QStringLiteral("Geoipurl"), QStringLiteral("Geositeurl"), QStringLiteral("GlobalProxy"), QStringLiteral("LastUpdated"),
            QStringLiteral("Name"), QStringLiteral("ProxyIp"), QStringLiteral("ProxySites"), QStringLiteral("RemoteDNSDomain"), QStringLiteral("RemoteDNSIP"),
            QStringLiteral("RemoteDNSType"), QStringLiteral("RouteOrder"),
        };
        QStringList topLevel;
        for (const QString &k : keys)
            if (expected.contains(k)) topLevel << k;
        QCOMPARE(topLevel, expected);
        const QJsonObject o = parse(json);
        QCOMPARE(o[QStringLiteral("GlobalProxy")].toString(), QStringLiteral("true"));
        QCOMPARE(o[QStringLiteral("FakeDNS")].toString(), QStringLiteral("false"));
        QVERIFY(o[QStringLiteral("LastUpdated")].isDouble());
        QVERIFY(json.contains(QLatin1String("\n")));  // pretty-printed

        const QString link = RoutingProfile::exportLink(p);
        QVERIFY(link.startsWith(QLatin1String("happ://routing/add/")));
        const RoutingImport back = RoutingImport::parse(link);
        QVERIFY(back.profile && back.profile->sameContent(p) && back.profile->name == p.name && back.profile->lastUpdated == p.lastUpdated);
    }

    void convertsV2RayTunRoutingAndCountsSkippedRules()
    {
        const QString routing = QStringLiteral(R"({"name": "RU bypass", "domainStrategy": "IPOnDemand", "domainMatcher": "hybrid", "id": "x", "balancers": [],
            "rules": [
              {"type": "field", "__name__": "ads", "domain": ["geosite:category-ads-all"], "outboundTag": "block"},
              {"type": "field", "domain": ["geosite:category-ru", "geosite:category-ru"], "ip": ["geoip:ru"], "outboundTag": "direct"},
              {"type": "field", "protocol": ["bittorrent"], "outboundTag": "direct"},
              {"type": "field", "domain": ["geosite:youtube"], "outboundTag": "proxy-1"},
              {"type": "field", "domain": ["example.com"], "outboundTag": "somewhere"},
              {"type": "field", "ip": ["1.1.1.1"], "port": "53", "outboundTag": "Freedom"}
            ]})");
        const RoutingImport imp = RoutingImport::parse(QStringLiteral("v2rayTun://import_route/") + base64(routing));
        QVERIFY(imp.profile && imp.v2rayTun);
        QCOMPARE(imp.skippedRules, 2);
        const RoutingProfile &p = *imp.profile;
        QCOMPARE(p.name, QStringLiteral("RU bypass"));
        QCOMPARE(p.domainStrategy, QStringLiteral("IPOnDemand"));
        QCOMPARE(p.routeOrder, QStringLiteral("block-direct-proxy"));
        QCOMPARE(p.directDomains, QStringList{QStringLiteral("geosite:category-ru")});
        QCOMPARE(p.directIps, (QStringList{QStringLiteral("geoip:ru"), QStringLiteral("1.1.1.1")}));
        QCOMPARE(p.proxyDomains, QStringList{QStringLiteral("geosite:youtube")});
        QCOMPARE(p.remoteDnsDomain, QStringLiteral("https://cloudflare-dns.com/dns-query"));
        QVERIFY(!imp.hasLastUpdated);
        // Proxy first in the rules: the order follows; a bare base64 header value works too.
        const QString proxyFirst = QStringLiteral(R"({"rules": [{"domain": ["a.com"], "outboundTag": "proxy"}, {"ip": ["geoip:ru"], "outboundTag": "bypass"}]})");
        const RoutingImport header = RoutingImport::parse(base64(proxyFirst));
        QVERIFY(header.profile && header.v2rayTun);
        QCOMPARE(header.profile->name, QStringLiteral("v2RayTun"));
        QCOMPARE(header.profile->routeOrder, QStringLiteral("proxy-direct-block"));
    }

    void addingLocalNetworksPreservesDraftAndSkipsExistingEntries()
    {
        const auto text = QStringLiteral("domain:qa.invalid, 10.0.0.0/8\n 192.168.0.0/16  \n");
        const auto first = RoutingProfile::addLocalNetworks(text);
        QVERIFY(first.startsWith(text));
        QCOMPARE(RoutingProfile::addLocalNetworks(first), first);
        auto ips = RoutingProfile::classify(first).second;
        auto expected = RoutingProfile::LanNetworks;
        ips.sort();
        expected.sort();
        QCOMPARE(ips, expected);
    }

    void classifiesTheListEditorText()
    {
        const auto [sites, ips] = RoutingProfile::classify(QStringLiteral(
            "geosite:ru, geoip:ru\n\n  domain:ya.ru  \nregexp:^a b$\n10.0.0.0/8,1.2.3.4\nGEOIP:CN\nfd00::/8\n::1\nexample.com\n300.1.1.1\nfull:x.org"));
        QCOMPARE(sites, (QStringList{QStringLiteral("geosite:ru"), QStringLiteral("domain:ya.ru"), QStringLiteral("regexp:^a b$"), QStringLiteral("example.com"),
                                     QStringLiteral("300.1.1.1"), QStringLiteral("full:x.org")}));
        QCOMPARE(ips, (QStringList{QStringLiteral("geoip:ru"), QStringLiteral("10.0.0.0/8"), QStringLiteral("1.2.3.4"), QStringLiteral("GEOIP:CN"),
                                   QStringLiteral("fd00::/8"), QStringLiteral("::1")}));
    }

    void ruleOrderFollowsEachRouteOrder_data()
    {
        QTest::addColumn<QString>("order");
        QTest::addColumn<QStringList>("expected");
        const QString p = QStringLiteral("proxy"), d = X::RoutingDirectTag, b = X::RoutingBlockTag;
        auto rules = [&](const QStringList &outbounds) {
            QStringList r;
            for (const QString &field : {QStringLiteral("domain"), QStringLiteral("ip")})
                for (const QString &o : outbounds) r << field + QLatin1Char('>') + o;
            return r;
        };
        QTest::newRow("block-proxy-direct") << QStringLiteral("block-proxy-direct") << rules({b, p, d});
        QTest::newRow("block-direct-proxy") << QStringLiteral("block-direct-proxy") << rules({b, d, p});
        QTest::newRow("proxy-direct-block") << QStringLiteral("proxy-direct-block") << rules({p, d, b});
        QTest::newRow("proxy-block-direct") << QStringLiteral("proxy-block-direct") << rules({p, b, d});
        QTest::newRow("direct-proxy-block") << QStringLiteral("direct-proxy-block") << rules({d, p, b});
        QTest::newRow("direct-block-proxy") << QStringLiteral("direct-block-proxy") << rules({d, b, p});
    }

    void ruleOrderFollowsEachRouteOrder()
    {
        QFETCH(QString, order);
        QFETCH(QStringList, expected);
        RoutingProfile profile = RoutingProfile::create(QStringLiteral("t"));
        profile.routeOrder = order;
        profile.proxyDomains = {QStringLiteral("domain:p.com")};
        profile.proxyIps = {QStringLiteral("8.8.4.4")};
        profile.directDomains = {QStringLiteral("domain:d.ru")};
        profile.directIps = {QStringLiteral("geoip:ru")};
        profile.blockDomains = {QStringLiteral("domain:ads.com")};
        profile.blockIps = {QStringLiteral("10.66.0.0/16")};
        const QJsonObject config = applied(profile);
        QCOMPARE(profileRules(config), expected);
        // The DNS servers' addresses come first: the remote (DoH) through the proxy, the domestic one direct.
        const QJsonArray rules = rulesOf(config);
        QCOMPARE(strings(rules[0].toObject()[QStringLiteral("ip")]), QStringList{QStringLiteral("1.1.1.1")});
        QCOMPARE(rules[0].toObject()[QStringLiteral("port")].toString(), QStringLiteral("443"));
        QCOMPARE(rules[0].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("proxy"));
        QCOMPARE(strings(rules[1].toObject()[QStringLiteral("ip")]), QStringList{QStringLiteral("8.8.8.8")});
        QCOMPARE(rules[1].toObject()[QStringLiteral("outboundTag")].toString(), X::RoutingDirectTag);
        QCOMPARE(rules[2].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("dns-out"));
        QCOMPARE(config[QStringLiteral("routing")].toObject()[QStringLiteral("domainStrategy")].toString(), QStringLiteral("IPIfNonMatch"));
    }

    void proxyFollowsTheConfigsBalancerAndOutboundsAreAdded()
    {
        const QString config = QStringLiteral(R"({"outbounds": [{"tag": "proxy", "protocol": "vless"}, {"tag": "dns-out", "protocol": "dns"}],
             "routing": {"balancers": [{"tag": "auto", "selector": ["proxy"]}],
               "rules": [{"port": 53, "outboundTag": "dns-out"}, {"network": "tcp,udp", "balancerTag": "auto"}]}})");
        RoutingProfile profile = RoutingProfile::create(QStringLiteral("t"));
        profile.proxyDomains = {QStringLiteral("domain:x.com")};
        ConfigTweaks tweaks;
        tweaks.routing = profile;
        const QJsonObject result = parse(X::applyTweaks(config, tweaks));
        const QJsonArray rules = rulesOf(result);
        QCOMPARE(rules[0].toObject()[QStringLiteral("balancerTag")].toString(), QStringLiteral("auto"));  // remote DNS
        QCOMPARE(rules[2].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("dns-out"));
        QCOMPARE(describe(rules[3].toObject()), QStringLiteral("domain>auto"));
        QCOMPARE(describe(rules[4].toObject()), QStringLiteral("ip>") + X::RoutingDirectTag);  // the LAN networks
        QCOMPARE(rules.last().toObject()[QStringLiteral("balancerTag")].toString(), QStringLiteral("auto"));
        QJsonObject direct, block;
        for (const auto &o : result[QStringLiteral("outbounds")].toArray()) {
            if (o.toObject()[QStringLiteral("tag")] == X::RoutingDirectTag) direct = o.toObject();
            if (o.toObject()[QStringLiteral("tag")] == X::RoutingBlockTag) block = o.toObject();
        }
        QCOMPARE(direct[QStringLiteral("settings")].toObject()[QStringLiteral("domainStrategy")].toString(), QStringLiteral("UseIP"));
        QCOMPARE(block[QStringLiteral("settings")].toObject()[QStringLiteral("response")].toObject()[QStringLiteral("type")].toString(), QStringLiteral("http"));
    }

    void dropsGeoTagsTheProfilesFilesLack()
    {
        RoutingProfile profile = RoutingProfile::create(QStringLiteral("t"));
        profile.directDomains = {QStringLiteral("geosite:category-ru"), QStringLiteral("geosite:typo"), QStringLiteral("domain:ya.ru"), QStringLiteral("geosite:CATEGORY-ADS-ALL@ads")};
        profile.directIps = {QStringLiteral("geoip:ru"), QStringLiteral("geoip:!cn"), QStringLiteral("geoip:xx"), QStringLiteral("10.0.0.0/8")};
        profile.proxyDomains = {QStringLiteral("geosite:nothing")};
        const QJsonObject config = applied(profile, [](ConfigTweaks &t) {
            t.geoipTags = QSet<QString>{QStringLiteral("ru"), QStringLiteral("cn")};
            t.geositeTags = QSet<QString>{QStringLiteral("category-ru"), QStringLiteral("category-ads-all")};
        });
        QStringList domains, ips;
        for (const auto &v : rulesOf(config)) {
            const QJsonObject r = v.toObject();
            if (r[QStringLiteral("outboundTag")].toString() != X::RoutingDirectTag || r.contains(QStringLiteral("ruleTag"))) continue;
            domains += strings(r[QStringLiteral("domain")]);
            ips += strings(r[QStringLiteral("ip")]);
        }
        QCOMPARE(domains, (QStringList{QStringLiteral("geosite:category-ru"), QStringLiteral("domain:ya.ru"), QStringLiteral("geosite:CATEGORY-ADS-ALL@ads")}));
        QCOMPARE(ips, (QStringList{QStringLiteral("geoip:ru"), QStringLiteral("geoip:!cn"), QStringLiteral("10.0.0.0/8")}));
        // A list left empty adds no rule, and no DNS server for it either.
        for (const auto &v : rulesOf(config)) QVERIFY(!strings(v.toObject()[QStringLiteral("domain")]).contains(QStringLiteral("geosite:nothing")));
        const QJsonArray servers = config[QStringLiteral("dns")].toObject()[QStringLiteral("servers")].toArray();
        QCOMPARE(servers.size(), 2);
        QCOMPARE(strings(servers[1].toObject()[QStringLiteral("domains")]), domains);
        // Without the files' tags nothing is dropped.
        const QJsonObject unknown = applied(profile);
        bool typo = false;
        for (const auto &v : rulesOf(unknown)) typo = typo || strings(v.toObject()[QStringLiteral("domain")]).contains(QStringLiteral("geosite:typo"));
        QVERIFY(typo);
    }

    void dnsSectionFollowsTheProfile()
    {
        RoutingProfile profile = RoutingProfile::create(QStringLiteral("t"));
        profile.proxyDomains = {QStringLiteral("geosite:youtube")};
        profile.directDomains = {QStringLiteral("domain:ya.ru")};
        profile.dnsHosts.insert(QStringLiteral("router.lan"), QStringLiteral("192.168.1.1"));
        const QJsonObject doh = applied(profile, [](ConfigTweaks &t) { t.dnsQueryStrategy = QStringLiteral("UseIPv4"); })[QStringLiteral("dns")].toObject();
        const QJsonArray servers = doh[QStringLiteral("servers")].toArray();
        QCOMPARE(servers.size(), 3);
        QCOMPARE(servers[0].toString(), QStringLiteral("https://cloudflare-dns.com/dns-query"));
        QCOMPARE(servers[1].toObject()[QStringLiteral("address")].toString(), QStringLiteral("https://cloudflare-dns.com/dns-query"));
        QCOMPARE(strings(servers[1].toObject()[QStringLiteral("domains")]), QStringList{QStringLiteral("geosite:youtube")});
        QCOMPARE(servers[2].toObject()[QStringLiteral("address")].toString(), QStringLiteral("https://dns.google/dns-query"));
        QCOMPARE(strings(servers[2].toObject()[QStringLiteral("domains")]), QStringList{QStringLiteral("domain:ya.ru")});
        const QJsonObject hosts = doh[QStringLiteral("hosts")].toObject();
        QCOMPARE(hosts[QStringLiteral("cloudflare-dns.com")].toString(), QStringLiteral("1.1.1.1"));
        QCOMPARE(hosts[QStringLiteral("dns.google")].toString(), QStringLiteral("8.8.8.8"));
        QCOMPARE(hosts[QStringLiteral("router.lan")].toString(), QStringLiteral("192.168.1.1"));
        QCOMPARE(doh[QStringLiteral("queryStrategy")].toString(), QStringLiteral("UseIPv4"));

        // DoU: the IP on port 53, and the DNS rules on port 53.
        profile.remoteDnsType = RoutingProfile::DnsDou;
        profile.domesticDnsType = RoutingProfile::DnsDou;
        profile.domesticDnsIp = QStringLiteral("77.88.8.8");
        profile.dnsHosts.clear();
        const QJsonObject config = applied(profile);
        const QJsonArray dou = config[QStringLiteral("dns")].toObject()[QStringLiteral("servers")].toArray();
        QCOMPARE(dou[0].toObject()[QStringLiteral("address")].toString(), QStringLiteral("1.1.1.1"));
        QCOMPARE(dou[0].toObject()[QStringLiteral("port")].toInt(), 53);
        QCOMPARE(dou[2].toObject()[QStringLiteral("address")].toString(), QStringLiteral("77.88.8.8"));
        QCOMPARE(dou[2].toObject()[QStringLiteral("port")].toInt(), 53);
        QVERIFY(!config[QStringLiteral("dns")].toObject()[QStringLiteral("hosts")].toObject().contains(QStringLiteral("cloudflare-dns.com")));
        const QJsonArray rules = rulesOf(config);
        QCOMPARE(rules[0].toObject()[QStringLiteral("port")].toString(), QStringLiteral("53"));
        QCOMPARE(strings(rules[1].toObject()[QStringLiteral("ip")]), QStringList{QStringLiteral("77.88.8.8")});
    }

    void dnsServerRulesHaveDistinctTags()
    {
        // Xray refuses a config where two rules share a ruleTag; the default profile has both DNS IPs.
        const QJsonObject config = applied(RoutingProfile::create(QStringLiteral("t")));
        QSet<QString> tags;
        int dnsServerRules = 0;
        for (const auto &v : rulesOf(config)) {
            const QString tag = v.toObject()[QStringLiteral("ruleTag")].toString();
            if (tag.isEmpty()) continue;
            QVERIFY2(!tags.contains(tag), qPrintable(tag));
            tags.insert(tag);
            if (tag.startsWith(QLatin1String("limcore-dns-server"))) ++dnsServerRules;
        }
        QCOMPARE(dnsServerRules, 2);
    }

    void globalProxyOffSendsTheRestDirect()
    {
        RoutingProfile profile = RoutingProfile::create(QStringLiteral("t"));
        profile.globalProxy = false;
        profile.proxyDomains = {QStringLiteral("domain:x.com")};
        const QJsonArray rules = rulesOf(applied(profile));
        const QJsonObject last = rules.last().toObject();
        QCOMPARE(last[QStringLiteral("network")].toString(), QStringLiteral("tcp,udp"));
        QCOMPARE(last[QStringLiteral("outboundTag")].toString(), X::RoutingDirectTag);
        // The profile's own proxy rule still wins: it comes first.
        int proxyRule = -1;
        for (int i = 0; i < rules.size(); ++i)
            if (strings(rules[i].toObject()[QStringLiteral("domain")]).contains(QStringLiteral("domain:x.com"))) proxyRule = i;
        QVERIFY(proxyRule >= 0 && proxyRule < rules.size() - 1);
    }

    void fakeDnsAddsThePoolAndSniffing()
    {
        RoutingProfile profile = RoutingProfile::create(QStringLiteral("t"));
        QVERIFY(!applied(profile).contains(QStringLiteral("fakedns")));
        profile.fakeDns = true;
        const QJsonObject config = applied(profile);
        const QJsonObject pool = config[QStringLiteral("fakedns")].toArray().first().toObject();
        QCOMPARE(pool[QStringLiteral("ipPool")].toString(), QStringLiteral("198.18.0.0/15"));
        QCOMPARE(pool[QStringLiteral("poolSize")].toInt(), 10000);
        const QJsonObject inbound = config[QStringLiteral("inbounds")].toArray().first().toObject();
        QCOMPARE(strings(inbound[QStringLiteral("sniffing")].toObject()[QStringLiteral("destOverride")]),
                 (QStringList{QStringLiteral("http"), QStringLiteral("tls"), QStringLiteral("quic"), QStringLiteral("fakedns")}));
    }

    void movesTheGlobalProfilesToOwners()
    {
        RoutingState old;
        RoutingProfile a = RoutingProfile::create(QStringLiteral("Home"));
        RoutingProfile b = RoutingProfile::create(QStringLiteral("Provider"));
        RoutingProfile c = RoutingProfile::create(QStringLiteral("Spare"));
        old.profiles = {a, b, c};
        old.activeId = a.id;
        StoredData data;
        auto subscription = [&](const QString &id, bool json, const QString &tied = {}, bool enabled = true) {
            Subscription s;
            s.id = id;
            s.routingProfileId = tied;
            s.routingEnabled = enabled;
            data.subscriptions << s;
            Profile p;
            p.id = id + QStringLiteral("-server");
            p.subscriptionId = id;
            if (json) p.xrayJson = QStringLiteral(R"({"outbounds": []})");
            else p.outbound = ShareLinkParser::parse(QStringLiteral("trojan://p@t.example.com:443#T"))->outbound;
            data.profiles << p;
        };
        subscription(QStringLiteral("tied"), false, b.id);
        subscription(QStringLiteral("plain"), false);
        subscription(QStringLiteral("off"), false, QString(), false);
        subscription(QStringLiteral("json"), true);
        int n = 0;
        QMap<QString, QString> copies;
        const RoutingStore store = RoutingStore::migrate(old, data, [&] { return QStringLiteral("copy-%1").arg(++n); }, &copies);

        const RoutingOwner *list = store.owner(RoutingStore::ServerList);
        QVERIFY(list);
        QCOMPARE(list->profiles.size(), 2);  // Home and Spare; Provider moved to its subscription
        QCOMPARE(list->selected, QStringLiteral("Home"));
        QVERIFY(list->enabled);
        QCOMPARE(list->find(QStringLiteral("Home"))->profile.id, a.id);

        const RoutingOwner *tied = store.owner(QStringLiteral("tied"));
        QVERIFY(tied && tied->selected == QStringLiteral("Provider") && tied->enabled);
        QCOMPARE(tied->profiles.first().profile.id, b.id);
        QVERIFY(tied->profiles.first().snapshot.has_value());

        // A subscription that used the active profile gets a copy with a folder of its own.
        const RoutingOwner *plain = store.owner(QStringLiteral("plain"));
        QVERIFY(plain && plain->selected == QStringLiteral("Home") && plain->enabled);
        QVERIFY(plain->profiles.first().profile.id != a.id);
        QCOMPARE(copies.value(plain->profiles.first().profile.id), a.id);
        const RoutingOwner *off = store.owner(QStringLiteral("off"));
        QVERIFY(off && !off->enabled);
        QVERIFY(!store.owner(QStringLiteral("json")));

        // Stored and read back.
        const RoutingStore back = RoutingStore::fromJson(store.toJson());
        QCOMPARE(back.toJson(), store.toJson());
        QVERIFY(RoutingStore::migrate({}, data, [] { return QString(); }).owners.isEmpty());
    }

    void connectionUsesTheOwnersSelectedProfile()
    {
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{});
        ConnectionOptions options(settings, repository);
        RoutingStore store;
        RoutingOwner &list = store.ensure(RoutingStore::ServerList);
        RoutingEntry e;
        e.profile = RoutingProfile::create(QStringLiteral("Home"));
        list.profiles << e;
        list.selected = QStringLiteral("Home");
        options.setRouting(&store);
        Profile server;
        server.outbound = ShareLinkParser::parse(QStringLiteral("trojan://p@t.example.com:443#T"))->outbound;

        QVERIFY(!options.routingFor(&server));  // routing off
        store.owner(RoutingStore::ServerList)->enabled = true;
        QVERIFY(options.routingFor(&server));
        QVERIFY(options.configTweaks(&server).routing.has_value());
        QVERIFY(!options.configTweaks(&server, true).routing.has_value());  // delay tests
        store.owner(RoutingStore::ServerList)->profiles.first().notAvailable = true;
        QVERIFY(!options.routingFor(&server));  // its geo files haven't arrived
        store.owner(RoutingStore::ServerList)->profiles.first().notAvailable = false;
        options.setWithoutRouting(true);
        QVERIFY(!options.routingFor(&server));
        options.setWithoutRouting(false);
        // A JSON server keeps its own routing: only the geo files and Tunnel DNS.
        Profile json;
        json.xrayJson = QStringLiteral(R"({"outbounds": [{"protocol": "freedom"}]})");
        QVERIFY(options.routingFor(&json)->restricted);
        QVERIFY(!options.configTweaks(&json).routing.has_value());
        // A subscription's server has its own owner.
        server.subscriptionId = QStringLiteral("sub");
        QVERIFY(!options.routingFor(&server));
        RoutingOwner &sub = store.ensure(QStringLiteral("sub"));
        sub.profiles << e;
        sub.selected = QStringLiteral("Home");
        options.jsonOwner = [](const QString &id) { return id == QLatin1String("sub"); };
        QVERIFY(options.routingFor(&server));  // a JSON subscription is on by itself
        store.owner(QStringLiteral("sub"))->providerDisabled = true;
        QVERIFY(!options.routingFor(&server));
    }

    void readsGeoListsAndRefusesDamagedOnes()
    {
        const QByteArray data = GeoData::make({QStringLiteral("RU"), QStringLiteral("CATEGORY-ADS-ALL"), QStringLiteral("cn")});
        QString error;
        const auto codes = GeoData::codes(data, &error);
        QVERIFY2(codes, qPrintable(error));
        QCOMPARE(*codes, (QStringList{QStringLiteral("RU"), QStringLiteral("CATEGORY-ADS-ALL"), QStringLiteral("cn")}));
        QVERIFY(!GeoData::codes(data.left(data.size() - 3)));
        QVERIFY(!GeoData::codes(QByteArray()));
        QVERIFY(!GeoData::codes(QByteArrayLiteral("<html>blocked</html>"), &error));
        QVERIFY(!error.isEmpty());
        // An entry with other fields first (a GeoIP's reverse_match varint) still reads.
        QByteArray entry = QByteArrayLiteral("\x18\x01\x0a\x02RU");
        QByteArray list = QByteArrayLiteral("\x0a") + char(entry.size()) + entry;
        QCOMPARE(*GeoData::codes(list), QStringList{QStringLiteral("RU")});

        QTemporaryDir dir;
        const QString path = dir.filePath(QStringLiteral("geosite.dat"));
        QFile f(path);
        QVERIFY(f.open(QIODevice::WriteOnly));
        f.write(data);
        f.close();
        const auto tags = GeoData::tagSet(path);
        QVERIFY(tags && tags->contains(QStringLiteral("category-ads-all")) && tags->contains(QStringLiteral("ru")));
        QVERIFY(!GeoData::tagSet(dir.filePath(QStringLiteral("missing.dat"))));
    }

    void findsRoutingLinksInSubscriptionBodies()
    {
        const QString link = QStringLiteral("happ://routing/add/") + base64(QStringLiteral("{\"Name\":\"A\"}"));
        const QString body = QStringLiteral("vless://u@h:443#one\n") + link + QStringLiteral("\nhapp://routing/off\n");
        QCOMPARE(SubscriptionParser::routingLinks(body), (QStringList{link, QStringLiteral("happ://routing/off")}));
        QCOMPARE(SubscriptionParser::routingLinks(base64(body)), (QStringList{link, QStringLiteral("happ://routing/off")}));
        QVERIFY(SubscriptionParser::routingLinks(QStringLiteral("[{\"outbounds\": []}]")).isEmpty());
    }

    void recognisesGeoErrorsAtConnect()
    {
        QCOMPARE(ConnectionManager::geoErrorText(QStringLiteral("infra/conf: failed to load geosite: category-xyz > code not found in geosite.dat: CATEGORY-XYZ")).isEmpty(), false);
        QVERIFY(ConnectionManager::geoErrorText(QStringLiteral("failed to open file: geoip.dat")).contains(QLatin1String("geoip.dat")));
        QVERIFY(!ConnectionManager::geoErrorText(QStringLiteral("proto: cannot parse invalid wire-format data")).isEmpty());
        const QString missing = ConnectionManager::geoErrorText(QStringLiteral("failed to check code TYPO from geosite.dat"));
        QVERIFY2(missing.contains(QLatin1String("TYPO")) && missing != QLatin1String("failed to check code TYPO from geosite.dat"), qPrintable(missing));
        QVERIFY(ConnectionManager::geoErrorText(QStringLiteral("dial tcp: connection refused")).isEmpty());
    }
};

QTEST_GUILESS_MAIN(Routing)
#include "tst_routing.moc"
