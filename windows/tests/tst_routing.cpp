// RoutingProfileTest and RoutingProfileHappTest of the Kotlin apps.
#include "data/RoutingProfile.h"
#include "parser/ShareLinkParser.h"
#include "xray/XrayConfigBuilder.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QTest>

using namespace limcore;
namespace X = limcore::XrayConfigBuilder;

namespace {

QJsonObject parse(const QString &json) { return QJsonDocument::fromJson(json.toUtf8()).object(); }

RoutingProfile withoutId(RoutingProfile p)
{
    p.id.clear();
    return p;
}

bool same(const RoutingProfile &a, const RoutingProfile &b) { return withoutId(a).toJson() == withoutId(b).toJson(); }

const QString HappProfile = QStringLiteral("{\"Name\":\"Happ RU\",\"GlobalProxy\":\"false\",\"RemoteDNSType\":\"DoH\",\n"
        "        \"RemoteDNSDomain\":\"https://cloudflare-dns.com/dns-query\",\"RemoteDNSIP\":\"1.1.1.1\",\"DomesticDNSType\":\"DoU\",\n"
        "        \"DomesticDNSDomain\":\"\",\"DomesticDNSIP\":\"77.88.8.8\",\"Geoipurl\":\"https://example.com/geoip.dat\",\n"
        "        \"Geositeurl\":\"\",\"LastUpdated\":\"1700000000\",\"DnsHosts\":{\"router.lan\":\"192.168.1.1\"},\n"
        "        \"DirectSites\":[\"geosite:category-ru\"],\"DirectIp\":[\"geoip:ru\"],\"ProxySites\":[\"domain:youtube.com\"],\"ProxyIp\":[],\n"
        "        \"BlockSites\":[],\"BlockIp\":[],\"DomainStrategy\":\"IPIfNonMatch\",\"FakeDNS\":\"false\"}");

QStringList strings(const QJsonValue &v)
{
    QStringList r;
    for (const auto &e : v.toArray()) r << e.toString();
    return r;
}

}  // namespace

class Routing : public QObject {
    Q_OBJECT

private slots:
    void importsHappStyleProfilePlainAndBase64()
    {
        const QString json = QStringLiteral(R"({"Name": "RU direct", "DirectSites": ["geosite:category-ru"], "DirectIp": ["geoip:ru"],
            "BlockSites": ["geosite:category-ads-all"], "DomainStrategy": "IPIfNonMatch", "GlobalProxy": "true"})");
        const auto plain = RoutingProfile::import(json);
        QVERIFY(plain);
        QCOMPARE(plain->name, QStringLiteral("RU direct"));
        QCOMPARE(plain->directDomains, QStringList{QStringLiteral("geosite:category-ru")});
        QCOMPARE(plain->directIps, QStringList{QStringLiteral("geoip:ru")});
        QCOMPARE(plain->blockDomains, QStringList{QStringLiteral("geosite:category-ads-all")});
        const auto encoded = RoutingProfile::import(QString::fromLatin1(json.toUtf8().toBase64()));
        QVERIFY(encoded && same(*plain, *encoded));
        QVERIFY(!RoutingProfile::import(QStringLiteral("not a profile")));
        // Round trip through our own export.
        QVERIFY(same(*plain, *RoutingProfile::import(RoutingProfile::exportJson(*plain))));
    }

    void profileRulesGoAfterDnsRulesAndProxyFollowsTheBalancer()
    {
        const QString config = QStringLiteral(R"({"outbounds": [{"tag": "proxy", "protocol": "vless"}, {"tag": "dns-out", "protocol": "dns"}],
             "routing": {"balancers": [{"tag": "auto", "selector": ["proxy"]}],
               "rules": [{"port": 53, "outboundTag": "dns-out"}, {"network": "tcp,udp", "balancerTag": "auto"}]}})");
        RoutingProfile profile;
        profile.name = QStringLiteral("t");
        profile.directIps = {QStringLiteral("geoip:ru")};
        profile.proxyDomains = {QStringLiteral("domain:x.com")};
        profile.blockDomains = {QStringLiteral("domain:ads.com")};
        ConfigTweaks tweaks;
        tweaks.routing = profile;
        const auto result = parse(X::applyTweaks(config, tweaks));
        const auto rules = result[QStringLiteral("routing")].toObject()[QStringLiteral("rules")].toArray();
        QCOMPARE(rules[0].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("dns-out"));
        QCOMPARE(rules[1].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("limcore-block"));
        QCOMPARE(rules[2].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("limcore-direct"));
        QCOMPARE(rules[3].toObject()[QStringLiteral("balancerTag")].toString(), QStringLiteral("auto"));
        QCOMPARE(rules[4].toObject()[QStringLiteral("balancerTag")].toString(), QStringLiteral("auto"));
        QStringList tags;
        for (const auto &o : result[QStringLiteral("outbounds")].toArray()) tags << o.toObject()[QStringLiteral("tag")].toString();
        QCOMPARE(tags, (QStringList{QStringLiteral("proxy"), QStringLiteral("dns-out"), QStringLiteral("limcore-direct"), QStringLiteral("limcore-block")}));
    }

    void happProfileKeepsDnsHostsGeoFilesAndGlobalProxyThroughExport()
    {
        const auto profile = RoutingProfile::import(HappProfile);
        QVERIFY(profile);
        QVERIFY(!profile->globalProxy);
        QCOMPARE(profile->remoteDnsDomain, QStringLiteral("https://cloudflare-dns.com/dns-query"));
        QCOMPARE(profile->domesticDnsIp, QStringLiteral("77.88.8.8"));
        QCOMPARE(profile->dnsHosts, (QMap<QString, QString>{{QStringLiteral("router.lan"), QStringLiteral("192.168.1.1")}}));
        QCOMPARE(profile->geoipUrl, QStringLiteral("https://example.com/geoip.dat"));
        const QString link = RoutingProfile::exportLink(*profile);
        QVERIFY(link.startsWith(QLatin1String("happ://routing/add/")));
        QVERIFY(same(*profile, *RoutingProfile::import(link)));
    }

    void globalProxyOffSendsTheRestDirectAndDnsFollowsTheProfile()
    {
        const QString config = X::fromOutbound(ShareLinkParser::parse(QStringLiteral("trojan://p@t.example.com:443#T"))->outbound);
        ConfigTweaks tweaks;
        tweaks.routing = *RoutingProfile::import(HappProfile);
        const auto result = parse(X::applyTweaks(config, tweaks));
        const auto rules = result[QStringLiteral("routing")].toObject()[QStringLiteral("rules")].toArray();
        // Domestic DNS direct, remote DNS through the proxy, then the config's DNS rule.
        QCOMPARE(strings(rules[0].toObject()[QStringLiteral("ip")]), QStringList{QStringLiteral("77.88.8.8")});
        QCOMPARE(rules[0].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("limcore-direct"));
        QCOMPARE(rules[1].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("proxy"));
        QCOMPARE(rules[2].toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("dns-out"));
        const auto last = rules.last().toObject();
        QCOMPARE(last[QStringLiteral("network")].toString(), QStringLiteral("tcp,udp"));
        QCOMPARE(last[QStringLiteral("outboundTag")].toString(), QStringLiteral("limcore-direct"));

        const auto dns = result[QStringLiteral("dns")].toObject();
        QCOMPARE(dns[QStringLiteral("tag")].toString(), QStringLiteral("limcore-dns"));
        const auto servers = dns[QStringLiteral("servers")].toArray();
        QCOMPARE(servers[0].toObject()[QStringLiteral("address")].toString(), QStringLiteral("77.88.8.8"));
        QCOMPARE(strings(servers[0].toObject()[QStringLiteral("domains")]), QStringList{QStringLiteral("geosite:category-ru")});
        QCOMPARE(servers[1].toString(), QStringLiteral("https://cloudflare-dns.com/dns-query"));
        const auto hosts = dns[QStringLiteral("hosts")].toObject();
        QCOMPARE(hosts[QStringLiteral("cloudflare-dns.com")].toString(), QStringLiteral("1.1.1.1"));
        QCOMPARE(hosts[QStringLiteral("router.lan")].toString(), QStringLiteral("192.168.1.1"));
    }
};

QTEST_GUILESS_MAIN(Routing)
#include "tst_routing.moc"
