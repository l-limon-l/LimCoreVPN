// Ipv4RoutesTest, TrafficStatsTest, the ServerResolver part of VpnTweaksTest and the desktop
// app's DesktopConfigTest of the Kotlin apps: the configs the Windows app hands to the core.
#include "core/ConflictNotice.h"
#include "core/ConnectionManager.h"
#include "core/CoreErrors.h"
#include "data/Settings.h"
#include "data/ProviderHeaders.h"
#include "data/ImportFiles.h"
#include "data/SubscriptionChoices.h"
#include "parser/ShareLinkParser.h"
#include "parser/SubscriptionParser.h"
#include "system/SystemProxy.h"
#include "vpn/Ipv4Routes.h"
#include "xray/ServerResolver.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QTemporaryDir>
#include <QTest>
#include <QSysInfo>
#include <QFile>
#include <algorithm>
#include <memory>

using namespace limcore;
namespace X = limcore::XrayConfigBuilder;

namespace {

QJsonObject parse(const QString &json) { return QJsonDocument::fromJson(json.toUtf8()).object(); }
QJsonArray arr(const QJsonValue &v) { return v.toArray(); }
QJsonObject obj(const QJsonValue &v) { return v.toObject(); }
QString s(const QJsonValue &v) { return v.toString(); }

QStringList strings(const QJsonValue &v)
{
    QStringList r;
    for (const auto &e : v.toArray()) r << e.toString();
    return r;
}

QList<QJsonObject> objects(const QJsonValue &v)
{
    QList<QJsonObject> r;
    for (const auto &e : v.toArray()) r << e.toObject();
    return r;
}

const QString Link = QStringLiteral(
    "vless://11111111-2222-3333-4444-555555555555@srv.example.com:443"
    "?type=tcp&security=reality&sni=www.example.com&fp=chrome&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=ab#%F0%9F%87%AB%F0%9F%87%AE%20Finland");

/** Settings, repository, options and the connection manager in a temporary folder. */
struct Setup {
    QTemporaryDir dir;
    std::unique_ptr<Settings> settings;
    std::unique_ptr<ProfileRepository> repository;
    std::unique_ptr<ConnectionOptions> options;
    std::unique_ptr<TrafficStats> traffic;
    std::unique_ptr<CoreClient> core;
    std::unique_ptr<ConnectionManager> manager;

    Setup()
    {
        settings = std::make_unique<Settings>(dir.filePath(QStringLiteral("settings.json")));
        repository = std::make_unique<ProfileRepository>(dir.filePath(QStringLiteral("profiles.json")),
                                                         DeviceIdentity{QStringLiteral("h"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")});
        options = std::make_unique<ConnectionOptions>(*settings, *repository);
        traffic = std::make_unique<TrafficStats>(dir.filePath(QStringLiteral("traffic.json")));
        core = std::make_unique<CoreClient>();
        manager = std::make_unique<ConnectionManager>(*settings, *repository, *options, *traffic, *core);
    }

    QJsonObject build(TunnelMode::Value mode)
    {
        settings->set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{mode}.name());
        Profile profile;
        profile.id = QStringLiteral("p1");
        profile.name = QStringLiteral("Finland");
        profile.outbound = ShareLinkParser::parse(Link)->outbound;
        return parse(manager->buildConfig(profile, TunnelMode{mode}));
    }
};

QList<QJsonObject> inbounds(const QJsonObject &config) { return objects(config[QStringLiteral("inbounds")]); }

QJsonObject single(const QList<QJsonObject> &list, const QString &key, const QString &value)
{
    QJsonObject found;
    int count = 0;
    for (const auto &o : list)
        if (s(o[key]) == value) {
            found = o;
            ++count;
        }
    return count == 1 ? found : QJsonObject();
}

QList<QJsonObject> rules(const QJsonObject &config) { return objects(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")]); }

bool hasOutbound(const QJsonObject &config, const QString &tag)
{
    for (const auto &o : objects(config[QStringLiteral("outbounds")]))
        if (s(o[QStringLiteral("tag")]) == tag) return true;
    return false;
}

}  // namespace

class Connection : public QObject {
    Q_OBJECT

private slots:
    // Part D (Happ 4.5.6): MX/SRV/HTTPS queries in the TUN must not come back empty: our dns outbound
    // answers A/AAAA and passes the rest on through the proxy.
    void nonAddressDnsQueriesArePassedOnThroughTheProxy()
    {
        Setup setup;
        auto check = [](const QJsonObject &config, const QString &tag) {
            const QJsonObject dns = single(objects(config[QStringLiteral("outbounds")]), QStringLiteral("tag"), tag);
            const QList<QJsonObject> dnsRules = objects(obj(dns[QStringLiteral("settings")])[QStringLiteral("rules")]);
            QCOMPARE(dnsRules.size(), 2);
            QCOMPARE(s(dnsRules[0][QStringLiteral("action")]), QStringLiteral("hijack"));
            QCOMPARE(s(dnsRules[0][QStringLiteral("qType")]), QStringLiteral("1,28"));
            QCOMPARE(s(dnsRules[1][QStringLiteral("action")]), QStringLiteral("direct"));
            QCOMPARE(s(obj(obj(dns[QStringLiteral("streamSettings")])[QStringLiteral("sockopt")])[QStringLiteral("dialerProxy")]), XrayConfigBuilder::ProxyTag);
        };
        check(setup.build(TunnelMode::Tun), QStringLiteral("dns-out"));
        setup.settings->set(QStringLiteral("local_dns"), true);
        const QJsonObject config = setup.build(TunnelMode::Tun);
        QVERIFY(hasOutbound(config, QStringLiteral("dns-out")));
    }

    // Part D (Happ 4.8.3): a JSON config's domain rules need sniffing behind the tunnel.
    void tunnelInboundsAlwaysSniffNames()
    {
        Setup setup;
        auto tunSniffing = [&](const char *inboundSniffing, TunnelMode::Value mode) {
            setup.settings->set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{mode}.name());
            Profile p;
            p.id = QStringLiteral("j1");
            p.name = QStringLiteral("JSON");
            p.xrayJson = QStringLiteral(R"({"inbounds":[{"tag":"socks","port":10808,"protocol":"socks","sniffing":%1}],)"
                                        R"("outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none"}]}]},"streamSettings":{"security":"tls"}}],)"
                                        R"("routing":{"rules":[{"domain":["geosite:category-ru"],"outboundTag":"proxy"}]}})")
                             .arg(QLatin1String(inboundSniffing));
            const QJsonObject config = parse(setup.manager->buildConfig(p, TunnelMode{mode}));
            for (const auto &in : inbounds(config))
                if (s(in[QStringLiteral("tag")]) == XrayConfigBuilder::TunTag) return obj(in[QStringLiteral("sniffing")]);
            return QJsonObject();
        };
        QJsonObject sniffing = tunSniffing(R"({"enabled":false})", TunnelMode::Tun);
        QVERIFY(sniffing[QStringLiteral("enabled")].toBool());
        QVERIFY(sniffing[QStringLiteral("routeOnly")].toBool());
        QVERIFY(strings(sniffing[QStringLiteral("destOverride")]).contains(QStringLiteral("tls")));
        sniffing = tunSniffing(R"({"enabled":true,"destOverride":["http"],"metadataOnly":false})", TunnelMode::Tun);
        QCOMPARE(strings(sniffing[QStringLiteral("destOverride")]), (QStringList{QStringLiteral("http"), QStringLiteral("tls"), QStringLiteral("quic")}));
        QVERIFY(!sniffing.contains(QStringLiteral("routeOnly")));
    }

    // Part D (Happ 4.5.6, 4.1.1): a JSON config's own TUN inbound is replaced by the mode's inbound:
    // no TUN in the proxy mode, and the provider's SOCKS behind another TUN provider.
    void aJsonConfigsOwnTunFollowsTheMode()
    {
        Setup setup;
        Profile p;
        p.id = QStringLiteral("j2");
        p.name = QStringLiteral("JSON with TUN");
        p.xrayJson = QStringLiteral(R"({"inbounds":[{"tag":"tun","protocol":"tun","settings":{"name":"xray0","MTU":1500}}],)"
                                    R"("outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none"}]}]},"streamSettings":{"security":"tls"}}]})");
        for (const auto mode : {TunnelMode::SystemProxy, TunnelMode::ProxyOnly}) {
            setup.settings->set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{mode}.name());
            const QJsonObject config = parse(setup.manager->buildConfig(p, TunnelMode{mode}));
            for (const auto &in : inbounds(config)) QVERIFY2(s(in[QStringLiteral("protocol")]) != QLatin1String("tun"), qPrintable(TunnelMode{mode}.name()));
        }
        setup.settings->set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{TunnelMode::Tun}.name());
        setup.settings->set(QStringLiteral("desktop_tun_provider"), QStringLiteral("SINGBOX"));
        const QJsonObject config = parse(setup.manager->buildConfig(p, TunnelMode{TunnelMode::Tun}));
        for (const auto &in : inbounds(config)) QVERIFY(s(in[QStringLiteral("protocol")]) != QLatin1String("tun"));
    }

    // Part D (Happ 4.7.2): links without a name connect under "address:port".
    void unnamedLinksGetTheirAddressAsName()
    {
        QCOMPARE(ShareLinkParser::parse(QStringLiteral("vless://11111111-2222-3333-4444-555555555555@srv.example.com:443?security=tls#"))->name,
                 QStringLiteral("srv.example.com:443"));
        QCOMPARE(ShareLinkParser::parse(QStringLiteral("trojan://secret@srv.example.com:8443?security=tls"))->name, QStringLiteral("srv.example.com:8443"));
    }

    // Part D (Happ 4.6.0): IPv6 turned off in Windows leaves it out of the TUN.
    void windowsIpv6SwitchesAreRead()
    {
        QVERIFY(DesktopConfig::ipv6OnInterfaces(0));
        QVERIFY(DesktopConfig::ipv6OnInterfaces(0x20));  // prefer IPv4: still on
        QVERIFY(DesktopConfig::ipv6OnInterfaces(0x01));  // tunnel interfaces only (6to4, Teredo)
        QVERIFY(!DesktopConfig::ipv6OnInterfaces(0x10));
        QVERIFY(!DesktopConfig::ipv6OnInterfaces(0xFF));
    }

    // B4: reset-app=1 marks a link that asks for a reset; what gets added is the link without it.
    void aResetDemandIsFoundAndStrippedFromTheLink()
    {
        QCOMPARE(resetDemand(QStringLiteral("https://sub.example/u/abc?reset-app=1")).value_or(QString()), QStringLiteral("https://sub.example/u/abc"));
        QCOMPARE(resetDemand(QStringLiteral(" https://sub.example/u?token=x%2By&reset-app=true&lang=ru ")).value_or(QString()),
                 QStringLiteral("https://sub.example/u?token=x%2By&lang=ru"));
        QVERIFY(!resetDemand(QStringLiteral("https://sub.example/u/abc")));
        QVERIFY(!resetDemand(QStringLiteral("https://sub.example/u/abc?reset-app=0")));
        QVERIFY(!resetDemand(QStringLiteral("vless://id@host:443?reset-app=1#x")));
        QVERIFY(!resetDemand(QStringLiteral("https://a.example/?reset-app=1\nhttps://b.example/")));
        // The stripped link never asks again.
        QVERIFY(!resetDemand(*resetDemand(QStringLiteral("https://sub.example/?reset-app=yes"))));
    }

    // B12: a base64-encoded subscription link decodes itself; anything else stays as it is.
    void aBase64SubscriptionLinkDecodesItself()
    {
        const QString link = QStringLiteral("https://sub.example/u/abc?t=1");
        QCOMPARE(decodedSubscriptionLink(QString::fromLatin1(link.toUtf8().toBase64())), link);
        QCOMPARE(decodedSubscriptionLink(QString::fromLatin1(link.toUtf8().toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals))), link);
        QCOMPARE(decodedSubscriptionLink(link), link);
        for (const auto &prefix : {QStringLiteral("limcore://add/"), QStringLiteral("happ://add/"), QStringLiteral("incy://add/"), QStringLiteral("incy://import/")}) {
            QCOMPARE(decodedSubscriptionLink(prefix + link), link);
            const auto reset = decodedSubscriptionLink(prefix + QString::fromLatin1(QUrl::toPercentEncoding(link + QStringLiteral("&reset-app=1"))));
            QCOMPARE(resetDemand(reset).value_or(QString()), link);
            for (const auto &payload : {QStringLiteral("vless://id@h:443#A"), QStringLiteral("limcore://connect"), QStringLiteral("https://"), QStringLiteral("https://a/b\nhttps://c/d")})
                QCOMPARE(decodedSubscriptionLink(prefix + payload), prefix + payload);
        }
        // A base64 list of server links is a subscription body, left to the parser.
        const QString body = QString::fromLatin1(QByteArrayLiteral("vless://id@h:443#A\nvless://id@h:444#B").toBase64());
        QCOMPARE(decodedSubscriptionLink(body), body);
        QCOMPARE(decodedSubscriptionLink(QStringLiteral("hello")), QStringLiteral("hello"));
    }

    // B12: .json/.txt files are read as text, pictures go to the QR reader.
    void configurationFilesAreReadAsText()
    {
        QTemporaryDir dir;
        QFile json(dir.filePath(QStringLiteral("server.json")));
        QVERIFY(json.open(QIODevice::WriteOnly));
        json.write("\xEF\xBB\xBF{\"outbounds\":[]}");
        json.close();
        QCOMPARE(ImportFiles::text(json.fileName()).value_or(QStringLiteral("none")), QStringLiteral("{\"outbounds\":[]}"));
        QVERIFY(!ImportFiles::text(dir.filePath(QStringLiteral("code.png"))));
        QCOMPARE(ImportFiles::text(dir.filePath(QStringLiteral("missing.txt"))).value_or(QStringLiteral("none")), QString());
    }

    // C9: a subscription's own connect on open wins and picks among its servers; the app-wide one
    // takes every server; nothing without either.
    void subscriptionConnectOnOpenWinsOverTheAppWideOne()
    {
        StoredData data;
        Subscription a, b;
        a.id = QStringLiteral("a");
        b.id = QStringLiteral("b");
        data.subscriptions = {a, b};
        auto server = [](const char *id, const char *sub) {
            Profile p;
            p.id = QLatin1String(id);
            p.subscriptionId = QLatin1String(sub);
            return p;
        };
        data.profiles = {server("a1", "a"), server("b1", "b"), server("b2", "b"), server("m1", "")};
        QVERIFY(!autoConnectPlan(data, false, AutoConnectType::LastUsed));
        auto all = autoConnectPlan(data, true, AutoConnectType::Random);
        QVERIFY(all && all->subscriptionId.isEmpty());
        QCOMPARE(all->ids.size(), 4);
        QCOMPARE(all->type, AutoConnectType::Random);

        data.subscriptions[1].autoConnect = true;
        data.subscriptions[1].autoConnectType = AutoConnectType::LowestDelay;
        auto own = autoConnectPlan(data, false, AutoConnectType::Random);
        QVERIFY(own);
        QCOMPARE(own->subscriptionId, QStringLiteral("b"));
        QCOMPARE(own->ids, (QStringList{QStringLiteral("b1"), QStringLiteral("b2")}));
        QCOMPARE(own->type, AutoConnectType::LowestDelay);
        // A subscription with no servers left doesn't block the app-wide choice.
        data.profiles.removeIf([](const Profile &p) { return p.subscriptionId == QLatin1String("b"); });
        QVERIFY(!autoConnectPlan(data, false, AutoConnectType::Random));
        QCOMPARE(autoConnectPlan(data, true, AutoConnectType::Random)->ids.size(), 2);
    }

    // C9: the notice after a background update, the User-Agent the provider locks, and both kept in profiles.json.
    void subscriptionNoticeAndUserAgent()
    {
        Subscription s;
        QVERIFY(!notifiesAfterUpdate(s, false));
        QVERIFY(notifiesAfterUpdate(s, true));
        s.notifyUpdates = false;
        QVERIFY(!notifiesAfterUpdate(s, true));
        s.notifyUpdates = true;
        QVERIFY(notifiesAfterUpdate(s, false));

        s.userAgent = QStringLiteral("Mine/1.0");
        SubscriptionMeta meta;
        meta.userAgent = QStringLiteral("Provider/2.0");
        Subscription updated = ProviderHeaders::apply(s, meta, 0);
        QCOMPARE(updated.userAgent, QStringLiteral("Provider/2.0"));
        QVERIFY(updated.userAgentByProvider);
        // The header gone: the last value stays and is the user's to edit again.
        updated = ProviderHeaders::apply(updated, SubscriptionMeta{}, 0);
        QCOMPARE(updated.userAgent, QStringLiteral("Provider/2.0"));
        QVERIFY(!updated.userAgentByProvider);

        updated.userAgentByProvider = true;
        const Subscription back = Subscription::fromJson(updated.toJson());
        QVERIFY(back.userAgentByProvider);
        QCOMPARE(back.notifyUpdates, std::optional<bool>(true));
        QVERIFY(!Subscription::fromJson(Subscription{}.toJson()).notifyUpdates.has_value());
    }

    // C12: the line under «Прокси для приложений» in the main settings.
    void perAppLimitFollowsModeAndTunProvider()
    {
        const QString none;
        QCOMPARE(ConnectionOptions::perAppLimit(QStringLiteral("TUN"), QStringLiteral("XRAY"), none), QString());
        QCOMPARE(ConnectionOptions::perAppLimit(QStringLiteral("TUN"), QStringLiteral("SINGBOX"), none), QString());
        QCOMPARE(ConnectionOptions::perAppLimit(QStringLiteral("TUN"), QStringLiteral("SINGBOX"), QStringLiteral("{}")), QStringLiteral("custom"));
        QCOMPARE(ConnectionOptions::perAppLimit(QStringLiteral("MIXED"), QStringLiteral("TUN2PROXY"), none), QStringLiteral("provider"));
        // The custom sing-box configuration matters only while sing-box is the provider.
        QCOMPARE(ConnectionOptions::perAppLimit(QStringLiteral("TUN"), QStringLiteral("XRAY"), QStringLiteral("{}")), QString());
        // Without TUN the provider doesn't matter; the proxy modes reach only the apps that use them.
        QCOMPARE(ConnectionOptions::perAppLimit(QStringLiteral("SYSTEM_PROXY"), QStringLiteral("TUN2PROXY"), none), QStringLiteral("systemProxy"));
        QCOMPARE(ConnectionOptions::perAppLimit(QStringLiteral("PROXY_ONLY"), QStringLiteral("SINGBOX"), QStringLiteral("{}")), QStringLiteral("proxyOnly"));
    }

    void initTestCase()
    {
        // AppPaths: logs and the proxy backup go to a temporary APPDATA.
        static QTemporaryDir appData;
        qputenv("APPDATA", QFile::encodeName(appData.path()));
    }

    // Ipv4RoutesTest
    void parsesNetworksAndNormalizesHostBits()
    {
        QCOMPARE(Cidr::parse(QStringLiteral("10.1.2.3/8"))->toString(), QStringLiteral("10.0.0.0/8"));
        QCOMPARE(Cidr::parse(QStringLiteral(" 1.2.3.4 "))->toString(), QStringLiteral("1.2.3.4/32"));
        QVERIFY(!Cidr::parse(QStringLiteral("300.1.1.1/8")));
        QVERIFY(!Cidr::parse(QStringLiteral("10.0.0.0/33")));
        QVERIFY(!Cidr::parse(QStringLiteral("example.com")));
        QVERIFY(!Cidr::parse(QStringLiteral("+1.2.3.4")));
        QVERIFY(!Cidr::parse(QStringLiteral("1.2.0000.4/16")));
        QVERIFY(!Cidr::parse(QStringLiteral("1.2.3.4/+8")));
        QVERIFY(!Cidr6::parse(QStringLiteral("2001:db8::/+32")));
    }

    void ipv6NetworksParseAndTheirComplementCoversTheRest()
    {
        QCOMPARE(Cidr6::parse(QStringLiteral("2001:db8:1:2::5/32"))->toString(), QStringLiteral("2001:db8::/32"));
        QCOMPARE(Cidr6::parse(QStringLiteral(" 2001:db8::1 "))->toString(), QStringLiteral("2001:db8::1/128"));
        QVERIFY(!Cidr6::parse(QStringLiteral("2001:db8::/129")));
        QVERIFY(!Cidr6::parse(QStringLiteral("10.0.0.0/8")));
        QVERIFY(!Cidr6::parse(QStringLiteral("2001:zz8::/32")));
        QVERIFY(validRoute(QStringLiteral("fd00::/8")) && validRoute(QStringLiteral("10.0.0.0/8")) && !validRoute(QStringLiteral("example.com")));

        QCOMPARE(Ipv6Routes::complement({}).size(), 1);
        QCOMPARE(Ipv6Routes::complement({})[0].toString(), QStringLiteral("::/0"));
        // fd00::/8 out: one route per prefix bit, none touching the exclusion, together everything else.
        const auto fd = *Cidr6::parse(QStringLiteral("fd00::/8"));
        const auto routes = Ipv6Routes::complement({fd});
        QCOMPARE(routes.size(), 8);
        for (const auto &r : routes) QVERIFY(!r.overlaps(fd));
        QVERIFY(routes.contains(*Cidr6::parse(QStringLiteral("::/1"))));
        QVERIFY(routes.contains(*Cidr6::parse(QStringLiteral("fc00::/8"))));
        QVERIFY(routes.contains(*Cidr6::parse(QStringLiteral("fe00::/7"))));
    }

    void excludedIpv6NetworksStayOutOfTheTunnel()
    {
        const QString config = QStringLiteral(R"({"inbounds":[{"protocol":"tun","tag":"tun-in"}],"outbounds":[]})");
        const auto tun = obj(inbounds(parse(DesktopConfig::withXrayTun(config, 1500, QString(), QStringLiteral("10.0.0.0/8\nfd00::/8"), false)))[0]);
        const QStringList routes = strings(obj(tun[QStringLiteral("settings")])[QStringLiteral("autoSystemRoutingTable")]);
        QVERIFY(!routes.contains(QStringLiteral("::/0")) && !routes.contains(QStringLiteral("0.0.0.0/0")));
        QVERIFY(routes.contains(QStringLiteral("fc00::/8")) && routes.contains(QStringLiteral("8.0.0.0/7")));
        DesktopConfig::TunProvider provider;
        provider.provider = QStringLiteral("singbox");
        provider.excludedRoutes = QStringLiteral("10.0.0.0/8\nfd00::1/8\nnonsense");
        const auto options = parse(DesktopConfig::withTunProvider(config, provider, false))[DesktopConfig::TunProviderKey].toObject();
        QCOMPARE(strings(options[QStringLiteral("excluded")]), (QStringList{QStringLiteral("10.0.0.0/8"), QStringLiteral("fd00::/8")}));
    }

    void nothingExcludedRoutesEverything()
    {
        const auto routes = Ipv4Routes::complement({});
        QCOMPARE(routes.size(), 1);
        QCOMPARE(routes[0].toString(), QStringLiteral("0.0.0.0/0"));
    }

    void complementCoversExactlyEverythingOutsideTheExclusions()
    {
        QList<Cidr> excluded = Ipv4Routes::lan();
        excluded << *Cidr::parse(QStringLiteral("8.8.8.8"));
        QList<Cidr> routes = Ipv4Routes::complement(excluded);
        quint64 total = 0;
        bool has11 = false;
        for (const auto &r : routes) {
            for (const auto &e : excluded) QVERIFY2(!e.overlaps(r), qPrintable(r.toString()));
            total += r.size();
            has11 = has11 || r.toString() == QLatin1String("11.0.0.0/8");
        }
        std::sort(routes.begin(), routes.end(), [](const Cidr &a, const Cidr &b) { return a.address < b.address; });
        for (qsizetype i = 1; i < routes.size(); ++i) QVERIFY(routes[i - 1].end() < routes[i].address);
        for (const auto &e : excluded) total += e.size();
        QCOMPARE(total, quint64(1) << 32);
        QVERIFY(has11);
        QVERIFY(routes.size() < 100);
    }

    void excludedRoutesHandleUnsortedNestedNetworksAndTheLastAddress()
    {
        const auto first = Cidr{0, 32};
        const auto last = Cidr{0xffffffffu, 32};
        const auto subnet = *Cidr::parse(QStringLiteral("1.1.1.0/24"));
        const auto dns = *Cidr::parse(QStringLiteral("1.1.1.1"));
        const auto routes = Ipv4Routes::complement({last, first, dns, last, subnet, first, subnet});
        QCOMPARE(routes, Ipv4Routes::complement({first, subnet, last}));
        QVERIFY(Ipv4Routes::complement({last, subnet, Cidr{}, dns}).isEmpty());
        quint64 total = 0;
        for (const auto &r : routes) {
            QVERIFY(r.address > 0 && r.end() < last.address && !r.overlaps(subnet));
            total += r.size();
        }
        QCOMPARE(total, (quint64(1) << 32) - subnet.size() - 2);

        const auto subnet6 = *Cidr6::parse(QStringLiteral("2001:db8::/32"));
        const auto inside6 = *Cidr6::parse(QStringLiteral("2001:db8:1234::/48"));
        const auto high = *Cidr6::parse(QStringLiteral("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff/128"));
        const auto low = *Cidr6::parse(QStringLiteral("::/128"));
        const auto mixed = Ipv6Routes::complement({high, inside6, subnet6, low, inside6, low});
        QCOMPARE(mixed, Ipv6Routes::complement({low, subnet6, high}));
        QVERIFY(Ipv6Routes::complement({low, high, Cidr6{}, subnet6}).isEmpty());
        for (const auto &r : mixed) QVERIFY(!r.overlaps(low) && !r.overlaps(high) && !r.overlaps(subnet6));
        QCOMPARE(Ipv6Routes::complement({high}).size(), 128);
    }

    // TrafficStatsTest
    void accumulatesPerDaySummarizesAndPersists()
    {
        QTemporaryDir dir;
        const QString file = dir.filePath(QStringLiteral("traffic.json"));
        TrafficStats stats(file);
        stats.add(10, 100, QDate(2026, 8, 31));
        stats.add(1, 2, QDate(2026, 9, 1));
        stats.add(3, 4, QDate(2026, 9, 1));
        stats.add(-5, 0, QDate(2026, 9, 1));  // counters restarted: ignored
        const auto summary = TrafficStats::summarize(stats.days(), QDate(2026, 9, 1));
        QCOMPARE(summary.today, (TrafficAmount{4, 6}));
        QCOMPARE(summary.month, (TrafficAmount{4, 6}));
        QCOMPARE(summary.total, (TrafficAmount{14, 106}));
        QCOMPARE(summary.since, QStringLiteral("2026-08-31"));
        stats.flush();
        QCOMPARE(TrafficStats(file).days(), stats.days());
    }

    void trafficCanBeSavedAgainAfterFileFailure()
    {
        QTemporaryDir dir;
        const auto file = dir.filePath(QStringLiteral("pending/traffic.json"));
        TrafficStats stats(file);
        stats.add(11, 42);
        stats.flush();
        QVERIFY(!QFile::exists(file));
        QVERIFY(QDir(dir.path()).mkdir(QStringLiteral("pending")));
        stats.flush();
        QCOMPARE(TrafficStats(file).days(), stats.days());
    }

    void outboundDirectionsAndUserCountersAreIndependent()
    {
        const auto route = QStringLiteral("proxy"), direct = QStringLiteral("direct");
        CoreStats first;
        first.uplink = 12;
        first.downlink = 98;
        first.outbounds = {{route, 60}, {direct, 50}};
        first.outboundUplink = {{route, 12}, {direct, 0}};
        const auto sample = TrafficSample::between(first, {}, {route}, {direct});
        QCOMPARE(sample.proxy, (TrafficAmount{12, 48}));
        QCOMPARE(sample.direct, (TrafficAmount{0, 50}));
        QCOMPARE(sample.user, (TrafficAmount{12, 98}));
        auto next = first;
        next.uplink += 31;
        next.downlink += 42;
        next.outbounds[route] += 42;
        next.outbounds[direct] += 31;
        next.outboundUplink[direct] += 31;
        const auto delta = TrafficSample::between(next, first, {route}, {direct});
        QCOMPARE(delta.proxy, (TrafficAmount{0, 42}));
        QCOMPARE(delta.direct, (TrafficAmount{31, 0}));
        QCOMPARE(delta.user, (TrafficAmount{31, 42}));
        QCOMPARE(TrafficSample::between(next, next, {route}, {direct}).user.total(), 0);
        // Old core: only this interval's traffic determines its direction.
        next.outboundUplink.clear();
        next.uplink = first.uplink;
        const auto old = TrafficSample::between(next, first, {route}, {direct});
        QCOMPARE(old.proxy, (TrafficAmount{0, 42}));
        QCOMPARE(old.direct, (TrafficAmount{0, 31}));
    }

    // VpnTweaksTest (ServerResolver)
    void resolvedServersKeepTheirTlsNameAndHost()
    {
        const QString config = X::fromOutbound(ShareLinkParser::parse(QStringLiteral("vless://id@srv.example.com:443?type=ws&security=tls&path=%2Fws#WS"))->outbound);
        QCOMPARE(ServerResolver::serverDomains(config), (QSet<QString>{QStringLiteral("srv.example.com")}));
        const auto resolved = parse(ServerResolver::apply(config, {{QStringLiteral("srv.example.com"), QStringLiteral("203.0.113.7")}}));
        const auto proxy = obj(arr(resolved[QStringLiteral("outbounds")])[0]);
        QCOMPARE(s(obj(arr(obj(proxy[QStringLiteral("settings")])[QStringLiteral("vnext")])[0])[QStringLiteral("address")]), QStringLiteral("203.0.113.7"));
        const auto stream = obj(proxy[QStringLiteral("streamSettings")]);
        QCOMPARE(s(obj(stream[QStringLiteral("tlsSettings")])[QStringLiteral("serverName")]), QStringLiteral("srv.example.com"));
        QCOMPARE(s(obj(stream[QStringLiteral("wsSettings")])[QStringLiteral("host")]), QStringLiteral("srv.example.com"));
    }

    void resolvedWireGuardPeersKeepPortsKeysAndIpLiterals()
    {
        const QString config = QStringLiteral(R"({"outbounds":[
            {"protocol":"wireguard","settings":{"secretKey":"private.test","address":["10.4.0.2/32"],
                "amnezia":{"jc":3,"jmax":75,"h1":"100-120"},"peers":[
                    {"endpoint":"first.test:51820","publicKey":"first.test","preSharedKey":"psk","allowedIPs":["0.0.0.0/0"]},
                    {"endpoint":"next.test:00443","publicKey":"peer2"},
                    {"endpoint":"unresolved.test:5000"},{"endpoint":"192.0.2.1:51820"},{"endpoint":"[2001:db8::1]:51820"},
                    {"endpoint":"missing.port"},{"endpoint":"invalid.test:65536"}]}},
            {"protocol":"wireguard","settings":{"peers":[{"endpoint":"first.test:51821"}]},"streamSettings":{"sockopt":{"mark":1}}},
            {"protocol":"freedom","settings":{"peers":[{"endpoint":"not.wireguard:443"}]}}
        ]})");
        QCOMPARE(ServerResolver::serverDomains(config),
                 (QSet<QString>{QStringLiteral("first.test"), QStringLiteral("next.test"), QStringLiteral("unresolved.test")}));
        const auto resolved = ServerResolver::apply(config, {{QStringLiteral("first.test"), QStringLiteral("203.0.113.1")},
                                                            {QStringLiteral("next.test"), QStringLiteral("2001:db8::2")},
                                                            {QStringLiteral("unresolved.test"), QStringLiteral("999.9.9.9")},
                                                            {QStringLiteral("192.0.2.1"), QStringLiteral("203.0.113.3")},
                                                            {QStringLiteral("[2001:db8::1]"), QStringLiteral("203.0.113.4")}});
        QString expected = config;
        expected.replace(QStringLiteral("first.test:"), QStringLiteral("203.0.113.1:"));
        expected.replace(QStringLiteral("next.test:00443"), QStringLiteral("[2001:db8::2]:00443"));
        QCOMPARE(parse(resolved), parse(expected));
        QCOMPARE(ServerResolver::serverDomains(resolved), QSet<QString>{QStringLiteral("unresolved.test")});
    }

    void serverNameSetByTheConfigKeepsAnEmptyHostEmpty()
    {
        // Xray takes the Host from the SNI: pinning it to the address's name would change it.
        const QString config = X::fromOutbound(ShareLinkParser::parse(QStringLiteral("vless://id@srv.example.com:443?type=ws&security=tls&sni=front.example.net&path=%2Fws#WS"))->outbound);
        const auto resolved = parse(ServerResolver::apply(config, {{QStringLiteral("srv.example.com"), QStringLiteral("203.0.113.7")}}));
        const auto stream = obj(obj(arr(resolved[QStringLiteral("outbounds")])[0])[QStringLiteral("streamSettings")]);
        QCOMPARE(s(obj(stream[QStringLiteral("tlsSettings")])[QStringLiteral("serverName")]), QStringLiteral("front.example.net"));
        QVERIFY(!obj(stream[QStringLiteral("wsSettings")]).contains(QStringLiteral("host")));
    }

    void dohJsonAnswerGivesTheFirstARecord()
    {
        QCOMPARE(ServerResolver::parseAnswer(R"({"Status":0,"Answer":[{"name":"x.","type":5,"data":"y."},{"name":"y.","type":1,"data":"198.51.100.4"}]})"),
                 QStringLiteral("198.51.100.4"));
        QVERIFY(ServerResolver::parseAnswer(R"({"Status":3})").isEmpty());
    }

    // Part E: the core's start errors in words.
    void coreStartErrorsInWords()
    {
        using CoreErrors::humanize;
        const QStringList errors{
            QStringLiteral("infra/conf: failed to build outbound config > proxy/shadowsocks: unsupported cipher method: chacha20"),
            QStringLiteral("infra/conf: unknown protocol: hysteria3"),
            QStringLiteral("app/router: failed to build domain condition > code ru-blocked not found in geosite.dat"),
            QStringLiteral("infra/conf: failed to parse ID > invalid UUID length"),
            QStringLiteral("transport/internet/reality: REALITY: publicKey == nil"),
            QStringLiteral("infra/conf: failed to parse json config > invalid character '}' looking for beginning of value"),
            QStringLiteral("proxy/wireguard: AmneziaWG header ranges overlap"),
            QStringLiteral("proxy/wireguard: invalid AmneziaWG junk packet sizes"),
            QStringLiteral("proxy/wireguard: invalid AmneziaWG peer key"),
        };
        QSet<QString> texts;
        for (const QString &e : errors) {
            const QString text = humanize(e);
            QVERIFY2(text != e, qPrintable(e));
            texts.insert(text);
        }
        QCOMPARE(texts.size(), errors.size());
        QVERIFY(humanize(errors[0]).contains(QStringLiteral("chacha20")));
        QVERIFY(humanize(errors[2]).contains(QStringLiteral("ru-blocked")));
        QCOMPARE(humanize(QStringLiteral("something odd")), QStringLiteral("something odd"));
    }

    // A4: "server dead or DNS blocked" from the DNS counts of a TUN connection.
    void deadServerNeedsFiveFailedQueriesAndNoAnswerAfterTwentySeconds()
    {
        using C = ConnectionManager;
        QCOMPARE(C::dnsVerdict(5'000, 0, 50), 0);       // too early
        QCOMPARE(C::dnsVerdict(20'000, 0, 4), 0);       // too few queries
        QCOMPARE(C::dnsVerdict(20'000, 0, 5), -1);      // dead
        QCOMPARE(C::dnsVerdict(25'000, 1, 40), 1);      // one answer: the server works
        QCOMPARE(C::dnsVerdict(3'000, 1, 0), 1);
        QCOMPARE(C::dnsVerdict(60'000, 0, 2), 1);       // quiet system: the check ends
        QCOMPARE(C::dnsVerdict(45'000, 0, 3), 0);
    }

    // DesktopConfigTest
#ifdef Q_OS_LINUX
    void linuxDefaultRoutesDoNotCompeteWithTheUplink()
    {
        const auto build = [](const QString &excluded) {
            const QString config = QStringLiteral(R"({"inbounds":[{"protocol":"tun","tag":"tun-in"}],"outbounds":[]})");
            const auto tun = obj(inbounds(parse(DesktopConfig::withXrayTun(config, 1500, {}, excluded, false)))[0]);
            return strings(obj(tun[QStringLiteral("settings")])[QStringLiteral("autoSystemRoutingTable")]);
        };
        const QStringList four{QStringLiteral("0.0.0.0/1"), QStringLiteral("128.0.0.0/1")};
        const QStringList six{QStringLiteral("::/1"), QStringLiteral("8000::/1")};
        QCOMPARE(build({}), four + six);
        QCOMPARE(build(QStringLiteral("0.0.0.0/0")), six);
        QCOMPARE(build(QStringLiteral("::/0")), four);
        const auto except4 = build(QStringLiteral("203.0.113.0/24"));
        QCOMPARE(except4.size(), 24 + 2);
        QCOMPARE(except4.sliced(24), six);
        const auto except6 = build(QStringLiteral("2001:db8::/32"));
        QCOMPARE(except6.size(), 2 + 32);
        QCOMPARE(except6.sliced(0, 2), four);
    }
#endif

    void tunModeUsesXrayWithRoutesDnsAndOutboundBinding()
    {
        Setup setup;
        const auto config = setup.build(TunnelMode::Tun);
        const auto tun = single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("tun"));
        QCOMPARE(s(tun[QStringLiteral("tag")]), QStringLiteral("tun-in"));
        const auto settings = obj(tun[QStringLiteral("settings")]);
        QCOMPARE(s(settings[QStringLiteral("name")]), DesktopConfig::TunName);
        QCOMPARE(s(settings[QStringLiteral("autoOutboundsInterface")]), QStringLiteral("auto"));
        QCOMPARE(strings(settings[QStringLiteral("dns")]), QStringList{QStringLiteral("1.1.1.1")});
        // Linux leaves IPv6 out of the tunnel on a machine without it (as in build containers).
        const bool ipv6 = QSysInfo::kernelType() != QLatin1String("linux") || QFile::exists(QStringLiteral("/proc/net/if_inet6"));
#ifdef Q_OS_LINUX
        QStringList expected{QStringLiteral("0.0.0.0/1"), QStringLiteral("128.0.0.0/1")};
        if (ipv6) expected << QStringLiteral("::/1") << QStringLiteral("8000::/1");
#else
        QStringList expected{QStringLiteral("0.0.0.0/0")};
        if (ipv6) expected << QStringLiteral("::/0");
#endif
        QCOMPARE(strings(settings[QStringLiteral("autoSystemRoutingTable")]), expected);
        QCOMPARE(arr(settings[QStringLiteral("gateway")]).size(), ipv6 ? 2 : 1);
        // IPv4 only: IPv6 is routed into the tunnel and dropped, so it can't leak around it.
        QCOMPARE(s(rules(config).first()[QStringLiteral("outboundTag")]), DesktopConfig::Block6Tag);
        QVERIFY(hasOutbound(config, DesktopConfig::Block6Tag));
        QVERIFY(config[QStringLiteral("limcoreIPv4Only")].toBool());
    }

    void ipv6ModePrefersIpv6ForDirectConnections()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("ip_mode"), QStringLiteral("IPV6"));
        const auto config = setup.build(TunnelMode::Tun);
        int freedom = 0;
        for (const auto &o : objects(config[QStringLiteral("outbounds")]))
            if (s(o[QStringLiteral("protocol")]) == QLatin1String("freedom")) {
                ++freedom;
                QCOMPARE(s(obj(o[QStringLiteral("settings")])[QStringLiteral("domainStrategy")]), QStringLiteral("UseIPv6v4"));
            }
        QVERIFY(freedom > 0);
        for (const auto &r : rules(config)) QVERIFY(s(r[QStringLiteral("outboundTag")]) != DesktopConfig::Block6Tag);
    }

    void tunDnsCanBeTurnedOff()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("dns_through_vpn"), false);
        setup.settings->set(QStringLiteral("desktop_tun_dns"), false);
        const auto tun = single(inbounds(setup.build(TunnelMode::Tun)), QStringLiteral("protocol"), QStringLiteral("tun"));
        QVERIFY(!obj(tun[QStringLiteral("settings")]).contains(QStringLiteral("dns")));
    }

    void tunAnnouncesTheJsonConfigsDnsWhenAsked()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{TunnelMode::Tun}.name());
        Profile profile;
        profile.id = QStringLiteral("p1");
        profile.name = QStringLiteral("Finland");
        profile.xrayJson = QStringLiteral(
            R"({"dns":{"servers":["localhost","8.8.8.8"]},"outbounds":[{"tag":"proxy","protocol":"vless"},{"tag":"direct","protocol":"freedom"}]})");
        auto dns = [&] {
            const auto config = parse(setup.manager->buildConfig(profile, TunnelMode{TunnelMode::Tun}));
            return strings(obj(single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("tun"))[QStringLiteral("settings")])[QStringLiteral("dns")]);
        };
        QCOMPARE(dns(), QStringList{QStringLiteral("1.1.1.1")});
        setup.settings->set(QStringLiteral("dns_from_json"), true);
        QCOMPARE(dns(), QStringList{QStringLiteral("8.8.8.8")});
        // A config without an IPv4 DNS server keeps the VPN DNS.
        profile.xrayJson = QStringLiteral(R"({"outbounds":[{"tag":"proxy","protocol":"vless"},{"tag":"direct","protocol":"freedom"}]})");
        setup.settings->set(QStringLiteral("vpn_dns"), QStringLiteral("9.9.9.9"));
        QCOMPARE(dns(), QStringList{QStringLiteral("9.9.9.9")});
    }

    void dnsThroughVpnFromVersion269IsTurnedOffOnce()
    {
        QTemporaryDir dir;
        const QString file = dir.filePath(QStringLiteral("settings.json"));
        auto write = [&](const QByteArray &json) {
            QFile f(file);
            QVERIFY(f.open(QIODevice::WriteOnly));
            f.write(json);
        };
        write(R"({"dns_through_vpn":true,"sniffing":true})");
        QVERIFY(!Settings(file).flag(QStringLiteral("dns_through_vpn")));
        // Turned on again afterwards: it stays on.
        Settings(file).set(QStringLiteral("dns_through_vpn"), true);
        QVERIFY(Settings(file).flag(QStringLiteral("dns_through_vpn")));
    }

    void protectedDnsOverridesDisabledAdapterDnsAndExcludedRoute()
    {
        Setup setup;
        QVERIFY(!setup.settings->flag(QStringLiteral("dns_through_vpn")));  // off unless turned on
        setup.settings->set(QStringLiteral("dns_through_vpn"), true);
        setup.settings->set(QStringLiteral("desktop_tun_dns"), false);
        setup.settings->set(QStringLiteral("excluded_routes"), QStringLiteral("1.0.0.0/8"));
        const auto config = setup.build(TunnelMode::Tun);
        QVERIFY(config[QStringLiteral("limcoreDnsThroughVpn")].toBool());
        const auto tun = obj(single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("tun"))[QStringLiteral("settings")]);
        QCOMPARE(strings(tun[QStringLiteral("dns")]), QStringList{QStringLiteral("1.1.1.1")});
        QVERIFY(strings(tun[QStringLiteral("autoSystemRoutingTable")]).contains(QStringLiteral("1.1.1.1/32")));
        QVERIFY(!setup.options->configTweaks(nullptr, true).dnsThroughVpn);
    }

    void excludedRoutesAndIpv6ChangeTheTunRoutes()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("excluded_routes"), QStringLiteral("192.168.0.0/16\n10.0.0.0/8"));
        setup.settings->set(QStringLiteral("ip_mode"), QStringLiteral("IPV4_IPV6"));
        const auto config = setup.build(TunnelMode::Tun);
        const auto tun = single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("tun"));
        const QStringList routes = strings(obj(tun[QStringLiteral("settings")])[QStringLiteral("autoSystemRoutingTable")]);
        QVERIFY(!routes.contains(QStringLiteral("0.0.0.0/0")));
        for (const auto &r : routes) QVERIFY(!r.startsWith(QLatin1String("192.168.")) && !r.startsWith(QLatin1String("10.")));
        for (const auto &r : rules(config)) QVERIFY(s(r[QStringLiteral("outboundTag")]) != DesktopConfig::Block6Tag);
    }

    void dualStackRestoresIpv6NamesOnlyForLinuxTun()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("ip_mode"), QStringLiteral("IPV4_IPV6"));
        for (const auto mode : {TunnelMode::Tun, TunnelMode::Mixed, TunnelMode::SystemProxy, TunnelMode::ProxyOnly}) {
            const auto config = setup.build(mode);
#ifdef Q_OS_LINUX
            const bool expected = mode == TunnelMode::Tun || mode == TunnelMode::Mixed;
#else
            const bool expected = false;
#endif
            QCOMPARE(config[QStringLiteral("limcoreRestoreIPv6Names")].toBool(), expected);
            QVERIFY(!config[QStringLiteral("limcoreIPv4Only")].toBool());
        }
        for (const auto &ipMode : {QStringLiteral("IPV4"), QStringLiteral("IPV6")}) {
            setup.settings->set(QStringLiteral("ip_mode"), ipMode);
            QVERIFY(!setup.build(TunnelMode::Tun)[QStringLiteral("limcoreRestoreIPv6Names")].toBool());
        }
    }

    void systemProxyModeServesSocksAndAnHttpInboundWithoutAuthorization()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("local_http"), false);
        setup.settings->set(QStringLiteral("http_auth"), QStringLiteral("MANUAL"));
        setup.settings->set(QStringLiteral("http_user"), QStringLiteral("u"));
        setup.settings->set(QStringLiteral("http_password"), QStringLiteral("p"));
        const auto config = setup.build(TunnelMode::SystemProxy);
        const auto socks = single(inbounds(config), QStringLiteral("tag"), QStringLiteral("tun-in"));
        QCOMPARE(s(socks[QStringLiteral("protocol")]), QStringLiteral("socks"));
        QCOMPARE(socks[QStringLiteral("port")].toInt(), 10808);
        const auto http = single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("http"));
        QCOMPARE(http[QStringLiteral("port")].toInt(), 10809);
        // WinINet can't authenticate to the proxy it is pointed at.
        QVERIFY(!obj(http[QStringLiteral("settings")]).contains(QStringLiteral("accounts")));
        QVERIFY(single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("tun")).isEmpty());
    }

    void localProxyOnlyModeHasNoHttpInboundUnlessEnabled()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("local_http"), false);
        const auto list = inbounds(setup.build(TunnelMode::ProxyOnly));
        QCOMPARE(list.size(), 1);
        QCOMPARE(s(list[0][QStringLiteral("protocol")]), QStringLiteral("socks"));
        QCOMPARE(s(list[0][QStringLiteral("listen")]), QStringLiteral("127.0.0.1"));
    }

    void mixedModeRunsTheTunAndTheHttpInboundForTheSystemProxy()
    {
        Setup setup;
        const auto config = setup.build(TunnelMode::Mixed);
        QVERIFY(!single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("tun")).isEmpty());
        const auto http = single(inbounds(config), QStringLiteral("protocol"), QStringLiteral("http"));
        QVERIFY(!http.isEmpty());
        QVERIFY(!obj(http[QStringLiteral("settings")]).contains(QStringLiteral("accounts")));
    }

    void presetsValidateBeforeChangingSettings()
    {
        Setup setup;
        auto &settings = *setup.settings;
        const auto original = settings.connectionSnapshot();
        QVERIFY(!original.contains(QStringLiteral("local_proxy_password")));
        QVERIFY(!original.contains(QStringLiteral("kill_switch_active")));
        auto invalid = original;
        invalid.insert(QStringLiteral("language"), QStringLiteral("ENGLISH"));
        QVERIFY(!settings.restoreConnectionSnapshot(invalid));
        invalid = original;
        invalid.insert(QStringLiteral("local_dns_port"), 0);
        QVERIFY(!settings.restoreConnectionSnapshot(invalid));
        QCOMPARE(settings.connectionSnapshot(), original);
        auto changed = original;
        changed.insert(QStringLiteral("auto_switch"), true);
        QVERIFY(settings.restoreConnectionSnapshot(QJsonObject::fromVariantMap(changed).toVariantMap()));
        QVERIFY(settings.flag(QStringLiteral("auto_switch")));
        QVERIFY(settings.restoreConnectionSnapshot(original));
        QCOMPARE(settings.connectionSnapshot(), original);
    }

    void secondaryServerIsIsolated()
    {
        const auto primary = QStringLiteral(R"({"outbounds":[{"protocol":"vless","tag":"proxy"}],"dns":{"tag":"main"}})");
        const auto secondary = QStringLiteral(R"({"outbounds":[{"protocol":"vmess","tag":"proxy","proxySettings":{"tag":"hop"}},{"protocol":"socks","tag":"hop"}],"dns":{"tag":"ignored"},"inbounds":[{"port":1234}]})");
        const auto merged = DesktopConfig::withAppServer(primary, secondary, {QStringLiteral("browser")}, 1);
        const auto doc = QJsonDocument::fromJson(merged.toUtf8()).object();
        const auto out = doc.value(QStringLiteral("outbounds")).toArray();
        QCOMPARE(out.at(1).toObject().value(QStringLiteral("tag")).toString(), QStringLiteral("app-1-proxy"));
        QCOMPARE(out.at(1).toObject().value(QStringLiteral("proxySettings")).toObject().value(QStringLiteral("tag")).toString(), QStringLiteral("app-1-hop"));
        QCOMPARE(doc.value(QStringLiteral("dns")).toObject().value(QStringLiteral("tag")).toString(), QStringLiteral("main"));
        QVERIFY(!doc.contains(QStringLiteral("inbounds")));
        QCOMPARE(rules(doc).first().value(QStringLiteral("outboundTag")).toString(), QStringLiteral("app-1-proxy"));
        QCOMPARE(DesktopConfig::withAppServer(merged, secondary, {QStringLiteral("other")}, 1), merged);
    }

    void secondaryBalancerPrefixesSelectors()
    {
        const auto secondary = QStringLiteral(R"({"outbounds":[{"protocol":"vless","tag":"node"}],"routing":{"balancers":[{"tag":"pool","selector":["node"]}]},"observatory":{"subjectSelector":["node"]}})");
        const auto merged = DesktopConfig::withAppServer(QStringLiteral("{}"), secondary, {QStringLiteral("test")}, 2);
        QCOMPARE(rules(QJsonDocument::fromJson(merged.toUtf8()).object()).first().value(QStringLiteral("balancerTag")).toString(), QStringLiteral("app-2-pool"));
        const auto doc = QJsonDocument::fromJson(merged.toUtf8()).object();
        QCOMPARE(doc.value(QStringLiteral("observatory")).toObject().value(QStringLiteral("subjectSelector")).toArray().first().toString(),
                 QStringLiteral("app-2-node"));
    }

    void perAppBypassSendsTheChosenProgramsDirectBeforeTheConfigsRules()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("per_app_mode"), QStringLiteral("BYPASS"));
        setup.settings->set(QStringLiteral("per_app_packages"), QStringList{QStringLiteral("chrome.exe")});
        for (const auto &r : rules(setup.build(TunnelMode::Tun))) {
            if (!r.contains(QStringLiteral("process"))) continue;
            QCOMPARE(strings(r[QStringLiteral("process")]), QStringList{QStringLiteral("chrome.exe")});
            QCOMPARE(s(r[QStringLiteral("outboundTag")]), DesktopConfig::PerAppDirectTag);
            return;
        }
        QFAIL("no process rule");
    }

    // B7: the block list's programs go to a blackhole by the first rule, in every mode.
    void blockListComesFirstInEveryMode()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("per_app_block"), QStringList{QStringLiteral("evil.exe"), QStringLiteral("C:/Games/cheat.exe")});
        for (const auto &mode : {QStringLiteral("OFF"), QStringLiteral("BYPASS"), QStringLiteral("ON")}) {
            setup.settings->set(QStringLiteral("per_app_mode"), mode);
            setup.settings->set(QStringLiteral("per_app_packages"), QStringList{QStringLiteral("chrome.exe")});
            for (const auto tunnel : {TunnelMode::Tun, TunnelMode::SystemProxy}) {
                const auto config = setup.build(tunnel);
                const auto first = rules(config).first();
                QCOMPARE(s(first[QStringLiteral("outboundTag")]), DesktopConfig::BlockAppsTag);
                QCOMPARE(strings(first[QStringLiteral("process")]), (QStringList{QStringLiteral("evil.exe"), QStringLiteral("C:/Games/cheat.exe")}));
                QVERIFY(hasOutbound(config, DesktopConfig::BlockAppsTag));
            }
        }
        // Nothing listed: no rule.
        setup.settings->set(QStringLiteral("per_app_block"), QStringList());
        QVERIFY(!hasOutbound(setup.build(TunnelMode::Tun), DesktopConfig::BlockAppsTag));
    }

    void blockListGoesToSingBox()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("desktop_tun_provider"), QStringLiteral("SINGBOX"));
        setup.settings->set(QStringLiteral("per_app_block"), QStringList{QStringLiteral("evil.exe")});
        const auto config = setup.build(TunnelMode::Tun);
        const auto perApp = obj(obj(config[DesktopConfig::TunProviderKey])[QStringLiteral("perApp")]);
        QCOMPARE(strings(perApp[QStringLiteral("block")]), QStringList{QStringLiteral("evil.exe")});
        // Xray sees one SOCKS client there: no process rule of its own.
        QVERIFY(!hasOutbound(config, DesktopConfig::BlockAppsTag));
    }

    void perAppOnlyProxiesTheChosenProgramsAndSendsTheRestDirect()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("per_app_mode"), QStringLiteral("ON"));
        setup.settings->set(QStringLiteral("per_app_packages"), QStringList{QStringLiteral("telegram.exe")});
        const auto config = setup.build(TunnelMode::Tun);
        const auto list = rules(config);
        bool found = false;
        for (const auto &r : list)
            if (r.contains(QStringLiteral("process"))) {
                QCOMPARE(s(r[QStringLiteral("outboundTag")]), QStringLiteral("proxy"));
                found = true;
                break;
            }
        QVERIFY(found);
        QCOMPARE(s(list.last()[QStringLiteral("outboundTag")]), DesktopConfig::PerAppDirectTag);
        QVERIFY(hasOutbound(config, DesktopConfig::PerAppDirectTag));
    }

    void perAppKeepsTheConfigsDnsRulesFirstWhereverTheyWere()
    {
        // A chosen app's lookups go to the dns outbound, not through the proxy to the local
        // network's resolver, also when the config's DNS rule isn't its first.
        const QString config = QStringLiteral(
            R"({"outbounds":[{"tag":"proxy","protocol":"vless"},{"tag":"direct","protocol":"freedom"},{"tag":"dns-out","protocol":"dns"}],)"
            R"("routing":{"rules":[{"ip":["geoip:private"],"outboundTag":"direct"},{"port":"53","outboundTag":"dns-out"},{"network":"tcp,udp","outboundTag":"proxy"}]}})");
        for (const char *mode : {"ON", "BYPASS"}) {
            const auto doc = QJsonDocument::fromJson(DesktopConfig::withPerApp(config, QLatin1String(mode), {QStringLiteral("curl")}).toUtf8()).object();
            const auto list = doc[QStringLiteral("routing")].toObject()[QStringLiteral("rules")].toArray();
            QCOMPARE(list.at(0).toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("dns-out"));
            QVERIFY(list.at(1).toObject().contains(QStringLiteral("process")));
        }
    }

    void perAppRulesLeaveLoopbackTrafficToTheConfig()
    {
        // A loopback's traffic is still the chosen app's: the process rule would return it there forever.
        const QString config = QStringLiteral(
            R"({"inbounds":[{"tag":"tun-in","protocol":"tun"}],)"
            R"("outbounds":[{"tag":"chain","protocol":"loopback","settings":{"inboundTag":"chain-in"}},{"tag":"proxy","protocol":"vless"}],)"
            R"("routing":{"rules":[{"inboundTag":["chain-in"],"outboundTag":"proxy"},{"network":"tcp,udp","outboundTag":"chain"}]}})");
        const auto doc = QJsonDocument::fromJson(DesktopConfig::withPerApp(config, QStringLiteral("ON"), {QStringLiteral("curl")}).toUtf8()).object();
        const auto list = doc[QStringLiteral("routing")].toObject()[QStringLiteral("rules")].toArray();
        QCOMPARE(list.size(), 4);
        for (int i = 0; i < 2; ++i) QCOMPARE(list.at(i).toObject()[QStringLiteral("inboundTag")].toArray(), QJsonArray{QStringLiteral("tun-in")});
        QCOMPARE(list.at(0).toObject()[QStringLiteral("outboundTag")].toString(), QStringLiteral("proxy"));
        QCOMPARE(list.at(1).toObject()[QStringLiteral("outboundTag")].toString(), DesktopConfig::PerAppDirectTag);
        QCOMPARE(list.at(2).toObject()[QStringLiteral("inboundTag")].toArray(), QJsonArray{QStringLiteral("chain-in")});
    }

    void logsGoToFilesTheLogsScreenReads()
    {
        Setup setup;
        const auto log = obj(setup.build(TunnelMode::ProxyOnly)[QStringLiteral("log")]);
        QVERIFY(s(log[QStringLiteral("error")]).endsWith(QLatin1String("xray-error.log")));
        QVERIFY(s(log[QStringLiteral("access")]).endsWith(QLatin1String("xray-access.log")));
    }

    void settingsSurviveARestart()
    {
        QTemporaryDir dir;
        const QString file = dir.filePath(QStringLiteral("settings.json"));
        {
            Settings settings(file);
            settings.set(QStringLiteral("desktop_tunnel_mode"), QStringLiteral("TUN"));
            settings.set(QStringLiteral("desktop_proxy_exceptions"), QStringLiteral("*.example.com"));
            settings.set(QStringLiteral("excluded_routes"), QStringLiteral("10.0.0.0/8"));
        }
        Settings reloaded(file);
        QCOMPARE(reloaded.text(QStringLiteral("desktop_tunnel_mode")), QStringLiteral("TUN"));
        QCOMPARE(reloaded.text(QStringLiteral("desktop_proxy_exceptions")), QStringLiteral("*.example.com"));
        reloaded.set(QStringLiteral("desktop_tunnel_mode"), QStringLiteral("SYSTEM_PROXY"));
        QCOMPARE(Settings(file).text(QStringLiteral("desktop_tunnel_mode")), QStringLiteral("SYSTEM_PROXY"));
    }

    void tunProviderOptionsGoToTheCore()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("desktop_tun_provider"), QStringLiteral("SINGBOX"));
        setup.settings->set(QStringLiteral("desktop_tun_stack"), QStringLiteral("GVISOR"));
        setup.settings->set(QStringLiteral("excluded_routes"), QStringLiteral("10.0.0.0/8\nnot a route\n192.168.1.0/24"));
        setup.settings->set(QStringLiteral("per_app_mode"), QStringLiteral("BYPASS"));
        setup.settings->set(QStringLiteral("per_app_packages"), QStringList{QStringLiteral("game.exe")});
        setup.settings->set(QStringLiteral("ip_mode"), QStringLiteral("IPV4"));
        const auto config = setup.build(TunnelMode::Tun);
        // Xray listens on a loopback SOCKS inbound with an account; no tun inbound of its own.
        const auto in = single(inbounds(config), QStringLiteral("tag"), QStringLiteral("tun-in"));
        QCOMPARE(s(in[QStringLiteral("protocol")]), QStringLiteral("socks"));
        QCOMPARE(s(in[QStringLiteral("listen")]), QStringLiteral("127.0.0.1"));
        QVERIFY(in[QStringLiteral("port")].toInt() > 0);
        QCOMPARE(arr(obj(in[QStringLiteral("settings")])[QStringLiteral("accounts")]).size(), 1);
        const auto options = obj(config[DesktopConfig::TunProviderKey]);
        QCOMPARE(s(options[QStringLiteral("provider")]), QStringLiteral("singbox"));
        QVERIFY(config[QStringLiteral("limcoreIPv4Only")].toBool());
        QCOMPARE(s(options[QStringLiteral("stack")]), QStringLiteral("gvisor"));
        QCOMPARE(s(options[QStringLiteral("name")]), DesktopConfig::TunName);
        QCOMPARE(arr(options[QStringLiteral("excluded")]).size(), 2);
        QCOMPARE(strings(obj(options[QStringLiteral("perApp")])[QStringLiteral("apps")]), QStringList{QStringLiteral("game.exe")});
        // Per-app goes to sing-box, not to Xray's process rules (Xray sees one SOCKS client).
        for (const auto &r : rules(config)) QVERIFY(!r.contains(QStringLiteral("process")));
        // IPv4 only: Xray drops what the provider routes in over IPv6.
        QVERIFY(hasOutbound(config, DesktopConfig::Block6Tag));

        // Not connected: every connection gets a fresh account (a running one keeps its own, A5).
        const auto again = single(inbounds(setup.build(TunnelMode::Tun)), QStringLiteral("tag"), QStringLiteral("tun-in"));
        QVERIFY(obj(again[QStringLiteral("settings")]) != obj(in[QStringLiteral("settings")]));

        setup.settings->set(QStringLiteral("desktop_tun_provider"), QStringLiteral("TUN2PROXY"));
        const auto t2p = obj(setup.build(TunnelMode::Tun)[DesktopConfig::TunProviderKey]);
        QCOMPARE(s(t2p[QStringLiteral("provider")]), QStringLiteral("tun2proxy"));
        QVERIFY(!t2p.contains(QStringLiteral("perApp")));

        setup.settings->set(QStringLiteral("desktop_tun_provider"), QStringLiteral("XRAY"));
        const auto own = setup.build(TunnelMode::Tun);
        QVERIFY(!own.contains(DesktopConfig::TunProviderKey));
        QCOMPARE(s(single(inbounds(own), QStringLiteral("tag"), QStringLiteral("tun-in"))[QStringLiteral("protocol")]), QStringLiteral("tun"));
    }

    void desktopProviderHeaders()
    {
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
#ifdef Q_OS_WIN
        const QString system = QStringLiteral("windows");
#else
        const QString system = QStringLiteral("linux");
#endif
        // Android's per-app headers (package ids) don't touch the desktop list.
        QVERIFY(!ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("per-app-proxy-mode"), QStringLiteral("on")},
                                                              {QStringLiteral("per-app-proxy-list"), QStringLiteral("com.whatsapp")}}));
        QCOMPARE(settings.text(QStringLiteral("per_app_mode")), QStringLiteral("OFF"));
        QVERIFY(settings.list(QStringLiteral("per_app_packages")).isEmpty());

        QVERIFY(ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("per-app-proxy-mode-") + system, QStringLiteral("bypass")},
                                                             {QStringLiteral("per-app-proxy-list-") + system + QStringLiteral("-add"), QStringLiteral("game.exe, launcher.exe")}}));
        QCOMPARE(settings.text(QStringLiteral("per_app_mode")), QStringLiteral("BYPASS"));
        QCOMPARE(settings.list(QStringLiteral("per_app_packages")), (QStringList{QStringLiteral("game.exe"), QStringLiteral("launcher.exe")}));
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("per-app-proxy-list-") + system + QStringLiteral("-set"), QStringLiteral("only.exe")}});
        QCOMPARE(settings.list(QStringLiteral("per_app_packages")), QStringList{QStringLiteral("only.exe")});

        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("proxy-enable"), QStringLiteral("1")}});
        QCOMPARE(settings.text(QStringLiteral("desktop_tunnel_mode")), QStringLiteral("SYSTEM_PROXY"));
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("tun-enable"), QStringLiteral("true")}});
        QCOMPARE(settings.text(QStringLiteral("desktop_tunnel_mode")), QStringLiteral("TUN"));
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("tun-enable"), QStringLiteral("1")}, {QStringLiteral("proxy-enable"), QStringLiteral("1")}});
        QCOMPARE(settings.text(QStringLiteral("desktop_tunnel_mode")), QStringLiteral("MIXED"));
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("tun-type"), QStringLiteral("singbox")}, {QStringLiteral("tun-mode"), QStringLiteral("gvisor")}});
        QCOMPARE(settings.text(QStringLiteral("desktop_tun_provider")), QStringLiteral("SINGBOX"));
        QCOMPARE(settings.text(QStringLiteral("desktop_tun_stack")), QStringLiteral("GVISOR"));
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("tun-type"), QStringLiteral("default")}});
        QCOMPARE(settings.text(QStringLiteral("desktop_tun_provider")), QStringLiteral("XRAY"));
        // A provider's ping-result belongs to its subscription; the user's own choice isn't touched.
        settings.set(QStringLiteral("ping_result_user"), QStringLiteral("TIME"));
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("ping-result"), QStringLiteral("icon")}});
        QCOMPARE(settings.text(QStringLiteral("ping_result_user")), QStringLiteral("TIME"));
        Subscription sub;
        sub.id = QStringLiteral("s");
        const Subscription icon = ProviderHeaders::apply(sub, SubscriptionParser::parseMeta({{QStringLiteral("Ping-Result"), QStringLiteral("Icon")}}), 0);
        QCOMPARE(icon.pingResult, QStringLiteral("ICON"));
        // An update without the header keeps it; another value replaces it.
        QCOMPARE(ProviderHeaders::apply(icon, SubscriptionParser::parseMeta({}), 0).pingResult, QStringLiteral("ICON"));
        QCOMPARE(ProviderHeaders::apply(icon, SubscriptionParser::parseMeta({{QStringLiteral("ping-result"), QStringLiteral("time")}}), 0).pingResult,
                 QStringLiteral("TIME"));
        // ping-color the same way.
        const Subscription green = ProviderHeaders::apply(sub, SubscriptionParser::parseMeta({{QStringLiteral("Ping-Color"), QStringLiteral("Availability")}}), 0);
        QCOMPARE(green.pingColor, QStringLiteral("AVAILABILITY"));
        QCOMPARE(ProviderHeaders::apply(green, SubscriptionParser::parseMeta({}), 0).pingColor, QStringLiteral("AVAILABILITY"));
        QCOMPARE(Subscription::fromJson(green.toJson()).pingColor, QStringLiteral("AVAILABILITY"));
        QCOMPARE(settings.text(QStringLiteral("ping_color_user")), QStringLiteral("PROVIDER"));
    }

    void advancedSettingsMigrationAndSubscriptionDevice()
    {
        QTemporaryDir dir;
        auto opened = [&](const QByteArray &json, const QString &name) {
            const QString file = dir.filePath(name);
            QFile f(file);
            f.open(QIODevice::WriteOnly);
            f.write(json);
            f.close();
            return Settings(file).value(QStringLiteral("advanced_settings")).toBool();
        };
        QVERIFY(opened("{\"device_model\": \"SM-S928B\"}", QStringLiteral("a.json")));
        QVERIFY(!opened("{\"device_model\": \"\"}", QStringLiteral("b.json")));
        // Once only: turned off later, it stays off.
        QVERIFY(!opened("{\"device_hwid\": \"2222222222222222\", \"advanced_settings\": false, \"advanced_settings_v1\": true}", QStringLiteral("c.json")));

        Subscription sub;
        sub.id = QStringLiteral("s");
        sub.deviceHwid = QStringLiteral("2222222222222222");
        sub.deviceModel = QStringLiteral("SM-S928B");
        const Subscription again = Subscription::fromJson(sub.toJson());
        QCOMPARE(again.deviceHwid, sub.deviceHwid);
        QCOMPARE(again.deviceModel, sub.deviceModel);
        QVERIFY(again.deviceOs.isEmpty());
        const DeviceIdentity real{QStringLiteral("00000000deadbeef"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")};
        const DeviceIdentity sent = real.overriddenBy({QStringLiteral("1111111111111111"), QStringLiteral("WinOS"), QString(), QString()})
                                        .overriddenBy({again.deviceHwid, again.deviceOs, again.deviceOsVersion, again.deviceModel});
        QCOMPARE(sent.hwid, QStringLiteral("2222222222222222"));
        QCOMPARE(sent.os, QStringLiteral("WinOS"));
        QCOMPARE(sent.osVersion, QStringLiteral("11"));
        QCOMPARE(sent.model, QStringLiteral("SM-S928B"));
    }

    void deviceEditorHandlesPastedSpaces()
    {
        QCOMPARE(DeviceIdentity::invalidPosition(QStringLiteral("Andr\u043eid")), 5);
        QCOMPARE(DeviceIdentity::invalidPosition(QStringLiteral("Pixel 7 Pro")), 0);
        QCOMPARE(DeviceIdentity::invalidPosition(QStringLiteral("Pixel 7\nPro")), 8);
        const DeviceIdentity real{QStringLiteral("h"), QStringLiteral("Android"), QStringLiteral("17"), QStringLiteral("Local")};
        for (const auto &model : {QStringLiteral("Pixel 7 Pro"), QStringLiteral("Pixel\u00a07\u202fPro"),
                                  QStringLiteral("\ufeffPixel\u20097 Pro\u200b"), QStringLiteral("Pixel 7 Pro\u2060")}) {
            QVERIFY(DeviceIdentity::isValidValue(model));
            QCOMPARE(real.overriddenBy({{}, {}, {}, model}).model, QStringLiteral("Pixel 7 Pro"));
        }
        QCOMPARE(real.overriddenBy({{}, {}, {}, QStringLiteral("\u00a0\u200b")}).model, real.model);
        QCOMPARE(real.overriddenBy({{}, {}, {}, QStringLiteral("  Pixel  7 Pro  ")}).model, QStringLiteral("Pixel  7 Pro"));
        for (const auto &invalid : {QStringLiteral("Andr\u043eid"), QStringLiteral("Pixel\t7"), QStringLiteral("a\rb"),
                                    QStringLiteral("a\nb"), QStringLiteral("a\u2028b"), QStringLiteral("Pixel 7\0")})
            QVERIFY(!DeviceIdentity::isValidValue(invalid));
    }

    void pingResultMigration()
    {
        QTemporaryDir dir;
        auto migrated = [&](const char *old, const QString &name) {
            const QString file = dir.filePath(name);
            QFile f(file);
            f.open(QIODevice::WriteOnly);
            f.write(QByteArray("{\"ping_result\": \"") + old + "\"}");
            f.close();
            return Settings(file).text(QStringLiteral("ping_result_user"));
        };
        QCOMPARE(migrated("ICON", QStringLiteral("a.json")), QStringLiteral("ICON"));
        QCOMPARE(migrated("TIME", QStringLiteral("b.json")), QStringLiteral("PROVIDER"));
        QCOMPARE(Settings(dir.filePath(QStringLiteral("new.json"))).text(QStringLiteral("ping_result_user")), QStringLiteral("PROVIDER"));
    }

    void systemProxyBypassList()
    {
        QCOMPARE(SystemProxy::bypassList(false, QStringLiteral(" a.com; b.com,\na.com")), QStringLiteral("a.com;b.com"));
        QVERIFY(SystemProxy::bypassList(true, {}).endsWith(QLatin1String("192.168.*;<local>")));
    }

    // A change of the per-app list reconnects the VPN: the conflicting software window stays closed.
    void conflictWindowOpensOncePerConnection()
    {
        using State = ConnectionManager::State;
        using Reason = ConflictNotice::Reason;
        ConflictNotice notice;
        QVERIFY(!notice.onState(State::Connecting));
        QCOMPARE(notice.onState(State::Connected), std::optional(Reason::NewConnection));
        QVERIFY(!notice.onState(State::Connected));
        for (int edit = 0; edit < 3; ++edit) {
            QVERIFY(!notice.onState(State::Connecting));
            QCOMPARE(notice.onState(State::Connected), std::optional(Reason::Reconnect));
        }
        // Switched off and on by the user, or a reconnect that failed: a new connection again.
        QVERIFY(!notice.onState(State::Disconnecting));
        QVERIFY(!notice.onState(State::Disconnected));
        QVERIFY(!notice.onState(State::Connecting));
        QCOMPARE(notice.onState(State::Connected), std::optional(Reason::NewConnection));
        QVERIFY(!notice.onState(State::Connecting));
        QVERIFY(!notice.onState(State::Disconnected));
        QVERIFY(!notice.onState(State::Connecting));
        QCOMPARE(notice.onState(State::Connected), std::optional(Reason::NewConnection));

        const QStringList zapret{QStringLiteral("zapret (winws.exe)")};
        const QStringList both = zapret + QStringList{QStringLiteral("GoodbyeDPI (goodbyedpi.exe)")};
        QVERIFY(ConflictNotice::shows(Reason::NewConnection, zapret, zapret));
        QVERIFY(!ConflictNotice::shows(Reason::NewConnection, {}, zapret));
        QVERIFY(!ConflictNotice::shows(Reason::Reconnect, zapret, zapret));
        QVERIFY(!ConflictNotice::shows(Reason::Reconnect, {}, zapret));
        QVERIFY(!ConflictNotice::shows(Reason::Reconnect, zapret, both));
        QVERIFY(ConflictNotice::shows(Reason::Reconnect, both, zapret));
        QVERIFY(ConflictNotice::shows(Reason::Reconnect, zapret, {}));
    }

    void autoCredentialsAreGeneratedOnceAndKept()
    {
        Setup setup;
        setup.settings->set(QStringLiteral("socks_auth"), QStringLiteral("AUTO"));
        const auto first = setup.options->autoProxyCredentials();
        QVERIFY(first.first.startsWith(QLatin1String("limcore_")));
        QCOMPARE(first.second.size(), 20);
        QCOMPARE(setup.options->autoProxyCredentials(), first);
        QCOMPARE(setup.options->proxyModeInbound(nullptr).username, first.first);
    }
};

QTEST_GUILESS_MAIN(Connection)
#include "tst_connection.moc"
