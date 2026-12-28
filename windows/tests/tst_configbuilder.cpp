// XrayConfigBuilderTest and VpnTweaksTest of the Kotlin apps.
#include "parser/ShareLinkParser.h"
#include "parser/SubscriptionParser.h"
#include "xray/XrayConfigBuilder.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QTest>

using namespace limcore;
namespace X = limcore::XrayConfigBuilder;

namespace {

QJsonObject parse(const QString &json) { return QJsonDocument::fromJson(json.toUtf8()).object(); }
QJsonObject obj(const QJsonValue &v) { return v.toObject(); }
QJsonArray arr(const QJsonValue &v) { return v.toArray(); }
QString s(const QJsonValue &v) { return v.isString() ? v.toString() : (v.isBool() ? (v.toBool() ? QStringLiteral("true") : QStringLiteral("false")) : QString::number(v.toDouble())); }

QStringList tags(const QJsonArray &a, const QString &key = QStringLiteral("tag"))
{
    QStringList r;
    for (const auto &v : a) r << (v.isString() ? v.toString() : v.toObject().value(key).toString());
    return r;
}

Outbound link(const QString &l) { return ShareLinkParser::parse(l)->outbound; }

Profile jsonProfile(const QString &json, const QString &name = QStringLiteral("n"))
{
    Profile p;
    p.id = QStringLiteral("id");
    p.name = name;
    p.xrayJson = json;
    return p;
}

const QString RealityLink = QStringLiteral("vless://uuid@r.example.com:443?security=reality&sni=www.microsoft.com&fp=chrome"
                                           "&pbk=KEY&sid=abcd&flow=xtls-rprx-vision&type=tcp#R");

}  // namespace

class ConfigBuilder : public QObject {
    Q_OBJECT

private slots:
    // B3: plaintext servers the new core refuses.
    void plaintextServersAreNamed()
    {
        auto reason = [](const char *json) { return X::plaintextReason(QJsonDocument::fromJson(json).object()); };
        const QString ss = reason(R"({"protocol":"shadowsocks","settings":{"servers":[{"address":"1.2.3.4","port":8388,"method":"none","password":"x"}]}})");
        QVERIFY(!ss.isEmpty());
        QVERIFY(reason(R"({"protocol":"shadowsocks","settings":{"servers":[{"address":"1.2.3.4","method":"2022-blake3-aes-128-gcm"}]}})").isEmpty());
        const QString vless = reason(R"({"protocol":"vless","settings":{"vnext":[{"address":"example.com","port":80,"users":[{"id":"x"}]}]},"streamSettings":{"network":"ws"}})");
        QVERIFY(!vless.isEmpty());
        QVERIFY(vless != ss);
        QVERIFY(reason(R"({"protocol":"vless","settings":{"vnext":[{"address":"example.com"}]},"streamSettings":{"security":"reality"}})").isEmpty());
        QCOMPARE(reason(R"({"protocol":"trojan","settings":{"servers":[{"address":"8.8.8.8"}]},"streamSettings":{"security":"none"}})"), vless);
        // VMess encrypts by itself unless its users say none/zero.
        QVERIFY(reason(R"({"protocol":"vmess","settings":{"vnext":[{"address":"8.8.8.8","users":[{"id":"x","security":"auto"}]}]}})").isEmpty());
        QCOMPARE(reason(R"({"protocol":"vmess","settings":{"vnext":[{"address":"8.8.8.8","users":[{"id":"x","security":"zero"}]}]}})"), vless);
        // Private addresses still may be plaintext.
        QVERIFY(reason(R"({"protocol":"vless","settings":{"vnext":[{"address":"192.168.1.10"}]}})").isEmpty());
        QVERIFY(reason(R"({"protocol":"freedom"})").isEmpty());
    }

    void protectedDnsIsRuntimePolicyAndOptOutPreservesProviderDns()
    {
        const QString original = QStringLiteral(R"({"dns":{"servers":["localhost"]},"outbounds":[{"tag":"proxy","protocol":"vless"}]})");
        ConfigTweaks tweaks;
        tweaks.dnsThroughVpn = true;
        const auto config = parse(X::applyTweaks(original, tweaks));
        QVERIFY(config[QStringLiteral("limcoreDnsThroughVpn")].toBool());
        QCOMPARE(config[QStringLiteral("dns")], parse(original)[QStringLiteral("dns")]);
        tweaks.dnsThroughVpn = false;
        QCOMPARE(X::applyTweaks(original, tweaks), original);
    }

    void pinnedCertificateGoesIntoTlsSettingsAndReplacesAllowInsecure()
    {
        const auto config = parse(X::fromOutbound(link(QStringLiteral(
            "vless://uuid@199.232.78.160:443?security=tls&type=ws&sni=firefox.com&allowInsecure=1"
            "&pcs=CD6E838B9BFE31CAB8B3D5C858B0D6223FE84ECE236C1FDB281BE93C302E1E6E&vcn=edge.example.com#P"))));
        const auto tls = obj(obj(arr(config[QStringLiteral("outbounds")]).first()[QStringLiteral("streamSettings")])[QStringLiteral("tlsSettings")]);
        QCOMPARE(s(tls[QStringLiteral("pinnedPeerCertSha256")]), QStringLiteral("CD6E838B9BFE31CAB8B3D5C858B0D6223FE84ECE236C1FDB281BE93C302E1E6E"));
        QCOMPARE(s(tls[QStringLiteral("verifyPeerCertByName")]), QStringLiteral("edge.example.com"));
        QCOMPARE(s(tls[QStringLiteral("serverName")]), QStringLiteral("firefox.com"));
        // This Xray rejects the whole config when allowInsecure is set.
        QVERIFY(!tls.contains(QStringLiteral("allowInsecure")));
    }

    void buildsRealityOutboundBehindTunInbound()
    {
        const auto config = parse(X::fromOutbound(link(RealityLink)));
        const auto inbounds = arr(config[QStringLiteral("inbounds")]);
        QCOMPARE(inbounds.size(), 1);
        QCOMPARE(s(obj(inbounds[0])[QStringLiteral("protocol")]), QStringLiteral("tun"));
        QCOMPARE(s(obj(inbounds[0])[QStringLiteral("tag")]), X::TunTag);
        const auto proxy = obj(arr(config[QStringLiteral("outbounds")]).first());
        QCOMPARE(s(proxy[QStringLiteral("tag")]), QStringLiteral("proxy"));
        const auto user = obj(arr(obj(arr(obj(proxy[QStringLiteral("settings")])[QStringLiteral("vnext")])[0])[QStringLiteral("users")])[0]);
        QCOMPARE(s(user[QStringLiteral("flow")]), QStringLiteral("xtls-rprx-vision"));
        const auto reality = obj(obj(proxy[QStringLiteral("streamSettings")])[QStringLiteral("realitySettings")]);
        QCOMPARE(s(reality[QStringLiteral("publicKey")]), QStringLiteral("KEY"));
        QCOMPARE(s(reality[QStringLiteral("serverName")]), QStringLiteral("www.microsoft.com"));
    }

    void adaptsSubscriptionJsonConfig()
    {
        const QString original = QStringLiteral(R"({"remarks": "⚡ Автовыбор",
             "inbounds": [
               {"tag": "socks", "protocol": "socks", "port": 10808, "settings": {"userLevel": 8},
                "sniffing": {"enabled": true, "destOverride": ["http", "tls"], "routeOnly": false}},
               {"tag": "http", "protocol": "http", "port": 10809}],
             "outbounds": [{"tag": "proxy-1", "protocol": "freedom"}, {"tag": "proxy-2", "protocol": "freedom"}],
             "observatory": {"subjectSelector": ["proxy-"]},
             "policy": {"levels": {"8": {"handshake": 4}}, "system": {"statsOutboundUplink": true}},
             "routing": {
               "balancers": [{"tag": "auto", "selector": ["proxy-"], "strategy": {"type": "leastPing"}}],
               "rules": [
                 {"inboundTag": ["socks", "http"], "balancerTag": "auto"},
                 {"inboundTag": ["api"], "outboundTag": "api"},
                 {"ip": ["geoip:private"], "outboundTag": "direct"}]}})");
        const auto config = parse(X::adaptJson(original));
        const auto inbound = obj(arr(config[QStringLiteral("inbounds")]).first());
        QCOMPARE(arr(config[QStringLiteral("inbounds")]).size(), 1);
        QCOMPARE(s(inbound[QStringLiteral("protocol")]), QStringLiteral("tun"));
        QCOMPARE(s(obj(inbound[QStringLiteral("sniffing")])[QStringLiteral("routeOnly")]), QStringLiteral("false"));
        QCOMPARE(s(obj(inbound[QStringLiteral("settings")])[QStringLiteral("userLevel")]), QStringLiteral("8"));
        QVERIFY(!config.contains(QStringLiteral("remarks")));
        QVERIFY(config.contains(QStringLiteral("observatory")));
        const auto rules = arr(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")]);
        QCOMPARE(tags(arr(obj(rules[0])[QStringLiteral("inboundTag")])), QStringList{QStringLiteral("tun-in")});
        QCOMPARE(tags(arr(obj(rules[1])[QStringLiteral("inboundTag")])), QStringList{QStringLiteral("api")});
        QCOMPARE(arr(obj(config[QStringLiteral("routing")])[QStringLiteral("balancers")]).size(), 1);
        const auto policy = obj(config[QStringLiteral("policy")]);
        QVERIFY(policy.contains(QStringLiteral("levels")));
        QCOMPARE(s(obj(policy[QStringLiteral("system")])[QStringLiteral("statsInboundUplink")]), QStringLiteral("true"));
        QCOMPARE(s(obj(policy[QStringLiteral("system")])[QStringLiteral("statsOutboundUplink")]), QStringLiteral("true"));
    }

    void delayTestConfigHasNoInbounds()
    {
        const auto config = parse(X::buildForDelayTest(jsonProfile(QStringLiteral(R"({"inbounds": [{"protocol": "socks"}], "outbounds": [], "burstObservatory": {}})"))));
        QCOMPARE(arr(config[QStringLiteral("inbounds")]).size(), 0);
    }

    void amneziaWireGuardIsTheProxyForRulesDnsAndDelayTests()
    {
        const auto profile = jsonProfile(QStringLiteral(R"({"outbounds":[
            {"tag":"direct","protocol":"freedom"},
            {"tag":"awg","protocol":"wireguard","settings":{"peers":[{"endpoint":"[2001:db8::1]:51820"}],"amnezia":{"jc":3}}},
            {"tag":"other","protocol":"socks","settings":{"servers":[{"address":"other.example","port":1080}]}}
        ]})"));
        QVERIFY(X::isUdpServer(profile));
        QCOMPARE(X::serverOf(profile), qMakePair(QStringLiteral("2001:db8::1"), 51820));
        const auto delay = parse(X::buildForDelayTest(profile));
        const auto key = QStringLiteral("outboundTag");
        QCOMPARE(tags(delay[QStringLiteral("routing")][QStringLiteral("rules")].toArray(), key), QStringList{QStringLiteral("awg")});

        ConfigTweaks tweaks;
        tweaks.fragment.enabled = true;
        tweaks.mux.enabled = true;
        tweaks.routing.emplace();
        tweaks.routing->globalProxy = false;
        tweaks.routing->proxyDomains << QStringLiteral("domain:example.org");
        tweaks.routing->remoteDnsIp = QStringLiteral("1.1.1.1");
        const auto config = parse(X::applyTweaks(X::build(profile), tweaks));
        QCOMPARE(tags(config[QStringLiteral("routing")][QStringLiteral("rules")].toArray(), key),
                 (QStringList{QStringLiteral("awg"), QStringLiteral("awg"), X::RoutingDirectTag}));
        const auto outbounds = arr(config[QStringLiteral("outbounds")]);
        QCOMPARE(outbounds.at(1), parse(profile.xrayJson)[QStringLiteral("outbounds")][1]);
        QVERIFY(outbounds.at(2)[QStringLiteral("mux")][QStringLiteral("enabled")].toBool());
    }

    void socksInboundForHevRequiresTheGeneratedCredentials()
    {
        const QString original = QStringLiteral(R"({"inbounds": [{"tag": "socks", "protocol": "socks", "port": 10808, "settings": {"userLevel": 8}}],
            "outbounds": [{"protocol": "freedom"}], "routing": {"rules": [{"inboundTag": ["socks"], "outboundTag": "direct"}]}})");
        const auto config = parse(X::adaptJson(original, LocalInbound::socks(40123, QStringLiteral("user"), QStringLiteral("secret"))));
        const auto inbound = obj(arr(config[QStringLiteral("inbounds")]).first());
        QCOMPARE(s(inbound[QStringLiteral("protocol")]), QStringLiteral("socks"));
        QCOMPARE(s(inbound[QStringLiteral("tag")]), QStringLiteral("tun-in"));
        QCOMPARE(s(inbound[QStringLiteral("listen")]), QStringLiteral("127.0.0.1"));
        QCOMPARE(s(inbound[QStringLiteral("port")]), QStringLiteral("40123"));
        const auto settings = obj(inbound[QStringLiteral("settings")]);
        QCOMPARE(s(settings[QStringLiteral("auth")]), QStringLiteral("password"));
        QCOMPARE(s(obj(arr(settings[QStringLiteral("accounts")])[0])[QStringLiteral("pass")]), QStringLiteral("secret"));
        QCOMPARE(s(settings[QStringLiteral("userLevel")]), QStringLiteral("8"));
        const auto rule = obj(arr(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")])[0]);
        QCOMPARE(tags(arr(rule[QStringLiteral("inboundTag")])), QStringList{QStringLiteral("tun-in")});
    }

    void noisesOnePerLineAndRandRangeAsHex()
    {
        // C5: several packets, and randrange (a byte range Xray lacks) drawn into a hex packet.
        FragmentSettings f;
        f.noises = true;
        f.noiseType = QStringLiteral("str");
        f.noisePacket = QStringLiteral("hello\n\n  world  \n");
        QJsonArray noises = X::noiseEntries(f);
        QCOMPARE(noises.size(), 2);
        QCOMPARE(noises[1].toObject().value(QStringLiteral("packet")).toString(), QStringLiteral("world"));
        QCOMPARE(noises[0].toObject().value(QStringLiteral("type")).toString(), QStringLiteral("str"));
        QCOMPARE(noises[0].toObject().value(QStringLiteral("delay")).toString(), f.noiseDelay);

        f.noiseType = QStringLiteral("randrange");
        f.noisePacket = QStringLiteral("5-8\n3\nbad");
        f.noiseRange = QStringLiteral("65-70");
        noises = X::noiseEntries(f);
        QCOMPARE(noises.size(), 2);
        for (int i = 0; i < noises.size(); ++i) {
            const QJsonObject noise = noises[i].toObject();
            QCOMPARE(noise.value(QStringLiteral("type")).toString(), QStringLiteral("hex"));
            const QByteArray bytes = QByteArray::fromHex(noise.value(QStringLiteral("packet")).toString().toLatin1());
            QVERIFY(i == 0 ? bytes.size() >= 5 && bytes.size() <= 8 : bytes.size() == 3);
            for (char c : bytes) QVERIFY(c >= 65 && c <= 70);
        }
        f.noiseRange = QStringLiteral("300-400");
        QVERIFY(X::noiseEntries(f).isEmpty());
    }

    void fragmentationRoutesProxyOutboundsThroughTheFragmentOutbound()
    {
        const QString base = X::fromOutbound(link(QStringLiteral("vless://uuid@r.example.com:443?security=reality&sni=a.com&pbk=K&sid=1&flow=xtls-rprx-vision&type=tcp#R")));
        ConfigTweaks tweaks;
        tweaks.fragment.enabled = true;
        tweaks.fragment.noises = true;
        tweaks.mux.enabled = true;
        const auto outbounds = arr(parse(X::applyTweaks(base, tweaks))[QStringLiteral("outbounds")]);
        QJsonObject proxy, fragment, direct;
        int fragments = 0;
        for (const auto &v : outbounds) {
            const QString tag = v.toObject().value(QStringLiteral("tag")).toString();
            if (tag == QLatin1String("proxy") && proxy.isEmpty()) proxy = v.toObject();
            if (tag == QLatin1String("fragment")) {
                fragment = v.toObject();
                ++fragments;
            }
            if (tag == QLatin1String("direct")) direct = v.toObject();
        }
        QCOMPARE(s(obj(obj(proxy[QStringLiteral("streamSettings")])[QStringLiteral("sockopt")])[QStringLiteral("dialerProxy")]), QStringLiteral("fragment"));
        // Vision can't be multiplexed.
        QVERIFY(!proxy.contains(QStringLiteral("mux")));
        QCOMPARE(fragments, 1);
        QCOMPARE(s(obj(obj(fragment[QStringLiteral("settings")])[QStringLiteral("fragment")])[QStringLiteral("packets")]), QStringLiteral("tlshello"));
        QCOMPARE(arr(obj(fragment[QStringLiteral("settings")])[QStringLiteral("noises")]).size(), 1);
        // direct/freedom outbounds are left alone.
        QVERIFY(!direct.contains(QStringLiteral("streamSettings")));
    }

    void muxIsAddedWhereCompatibleAndTweaksOffChangeNothing()
    {
        const QString base = X::fromOutbound(link(QStringLiteral("vless://uuid@g.example.com:443?security=tls&type=grpc&serviceName=s#G")));
        QCOMPARE(X::applyTweaks(base, ConfigTweaks()), base);
        ConfigTweaks tweaks;
        tweaks.mux.enabled = true;
        const auto proxy = obj(arr(parse(X::applyTweaks(base, tweaks))[QStringLiteral("outbounds")])[0]);
        QCOMPARE(s(obj(proxy[QStringLiteral("mux")])[QStringLiteral("enabled")]), QStringLiteral("true"));
    }

    void balancerDelayTestsTargetEachMemberDirectly()
    {
        const auto profile = jsonProfile(QStringLiteral(R"({"outbounds": [{"tag": "proxy", "protocol": "vless"}, {"tag": "proxy-2", "protocol": "vless"},
                           {"tag": "wl", "protocol": "vless"}, {"tag": "direct", "protocol": "freedom"}],
             "burstObservatory": {"subjectSelector": ["proxy", "wl"]},
             "routing": {"balancers": [{"tag": "auto", "selector": ["proxy", "wl"], "strategy": {"type": "leastLoad"}}],
               "rules": [{"ip": ["10.0.0.0/8"], "outboundTag": "direct"}, {"network": "tcp,udp", "balancerTag": "auto"}]}})"),
                                         QStringLiteral("Auto"));
        QCOMPARE(X::balancerMembers(profile), (QStringList{QStringLiteral("proxy"), QStringLiteral("proxy-2"), QStringLiteral("wl")}));
        const auto config = parse(X::buildForDelayTest(profile, QStringLiteral("proxy-2")));
        QVERIFY(!config.contains(QStringLiteral("burstObservatory")));
        QVERIFY(!config.contains(QStringLiteral("dns")));
        const auto routing = obj(config[QStringLiteral("routing")]);
        QVERIFY(!routing.contains(QStringLiteral("balancers")));
        const auto rules = arr(routing[QStringLiteral("rules")]);
        // Everything goes straight to the member under test.
        QCOMPARE(rules.size(), 1);
        QCOMPARE(s(obj(rules[0])[QStringLiteral("outboundTag")]), QStringLiteral("proxy-2"));
        QCOMPARE(arr(config[QStringLiteral("outbounds")]).size(), 4);
    }

    void delayTestsKeepWhereLoopbackTrafficGoes()
    {
        const auto profile = jsonProfile(QStringLiteral(R"({"inbounds": [{"tag": "socks", "protocol": "socks"}],
             "outbounds": [{"tag": "fragment20", "protocol": "vless"}, {"tag": "fragment20-legacy-chain", "protocol": "loopback", "settings": {"inboundTag": "legacy-in"}},
                           {"tag": "wl", "protocol": "vless"}],
             "routing": {"balancers": [{"tag": "auto", "selector": ["fragment20"]}, {"tag": "legacy", "selector": ["wl"]}],
               "rules": [{"inboundTag": ["legacy-in"], "domain": ["geosite:x"], "outboundTag": "fragment20"}, {"inboundTag": ["legacy-in"], "balancerTag": "legacy"},
                         {"inboundTag": ["socks"], "balancerTag": "auto"}, {"network": "tcp,udp", "outboundTag": "fragment20-legacy-chain"}]}})"),
                                         QStringLiteral("Auto"));
        const auto config = parse(X::buildForDelayTest(profile, QStringLiteral("fragment20-legacy-chain")));
        const auto rules = arr(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")]);
        QCOMPARE(rules.size(), 3);
        QCOMPARE(tags(arr(obj(rules[0])[QStringLiteral("inboundTag")])), QStringList{QStringLiteral("legacy-in")});
        QCOMPARE(s(obj(rules[0])[QStringLiteral("outboundTag")]), QStringLiteral("wl"));
        QVERIFY(!obj(rules[0]).contains(QStringLiteral("balancerTag")));
        QCOMPARE(tags(arr(obj(rules[1])[QStringLiteral("inboundTag")])), QStringList{QStringLiteral("legacy-in")});
        QCOMPARE(s(obj(rules[1])[QStringLiteral("outboundTag")]), QStringLiteral("fragment20"));
        QVERIFY(!obj(rules[2]).contains(QStringLiteral("inboundTag")));
        QCOMPARE(s(obj(rules[2])[QStringLiteral("outboundTag")]), QStringLiteral("fragment20-legacy-chain"));
    }

    void rulesKeepALoopbacksTagThatAnInboundHadToo()
    {
        const auto config = parse(X::adaptJson(QStringLiteral(R"({"inbounds": [{"tag": "chain", "protocol": "socks"}],
            "outbounds": [{"tag": "loop", "protocol": "loopback", "settings": {"inboundTag": "chain"}}, {"tag": "proxy", "protocol": "vless"}],
            "routing": {"rules": [{"inboundTag": ["chain"], "outboundTag": "proxy"}, {"outboundTag": "loop", "network": "tcp"}]}})")));
        const auto rule = obj(arr(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")])[0]);
        QCOMPARE(tags(arr(rule[QStringLiteral("inboundTag")])), (QStringList{QStringLiteral("chain"), QStringLiteral("tun-in")}));
    }

    void localProxyAddsSocksAndHttpInboundsThatFollowTunRules()
    {
        const QString adapted = X::adaptJson(QStringLiteral(R"({"inbounds": [{"tag": "socks", "protocol": "socks", "port": 10808}],
            "outbounds": [{"tag": "proxy", "protocol": "freedom"}],
            "routing": {"rules": [{"inboundTag": ["socks"], "outboundTag": "proxy"}]}})"));
        ConfigTweaks tweaks;
        tweaks.localProxy = LocalProxy{ProxyInbound{10808, QStringLiteral("u"), QStringLiteral("p")}, ProxyInbound{10809, QStringLiteral("u"), QStringLiteral("p")}, true};
        const auto config = parse(X::applyTweaks(adapted, tweaks));
        const auto inbounds = arr(config[QStringLiteral("inbounds")]);
        QCOMPARE(tags(inbounds), (QStringList{QStringLiteral("tun-in"), QStringLiteral("local-socks"), QStringLiteral("local-http")}));
        const auto socks = obj(inbounds[1]);
        QCOMPARE(s(socks[QStringLiteral("listen")]), QStringLiteral("0.0.0.0"));
        QCOMPARE(s(obj(socks[QStringLiteral("settings")])[QStringLiteral("auth")]), QStringLiteral("password"));
        const auto rule = obj(arr(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")])[0]);
        QCOMPARE(tags(arr(rule[QStringLiteral("inboundTag")])), (QStringList{QStringLiteral("tun-in"), QStringLiteral("local-socks"), QStringLiteral("local-http")}));
    }

    void editorShowsALinkServerAsAStandaloneConfigThatAdaptsBackToTheTunnel()
    {
        Profile profile;
        profile.id = QStringLiteral("p");
        profile.name = QStringLiteral("Edited");
        profile.outbound = link(RealityLink);
        const QString editable = X::editableJson(profile);
        QVERIFY(editable.contains(QLatin1String("\n  \"remarks\": \"Edited\"")));
        const auto config = parse(editable);
        const auto inbounds = arr(config[QStringLiteral("inbounds")]);
        QCOMPARE(tags(inbounds), (QStringList{QStringLiteral("socks"), QStringLiteral("http")}));
        QCOMPARE(obj(inbounds[0])[QStringLiteral("port")].toInt(), X::EditorSocksPort);
        // Saved as JSON, the server runs through the tunnel like any subscription config.
        const auto servers = SubscriptionParser::parse(editable);
        QCOMPARE(servers.size(), 1);
        QCOMPARE(servers[0].address, QStringLiteral("r.example.com"));
        const auto adapted = parse(X::adaptJson(servers[0].json));
        QCOMPARE(s(obj(arr(adapted[QStringLiteral("inbounds")]).first())[QStringLiteral("tag")]), X::TunTag);
        // The DNS rule (port 53 from the tunnel) still points at the tunnel.
        bool dnsRule = false;
        for (const auto &r : arr(obj(adapted[QStringLiteral("routing")])[QStringLiteral("rules")])) {
            if (s(r.toObject()[QStringLiteral("outboundTag")]) == QLatin1String("dns-out"))
                dnsRule = tags(arr(r.toObject()[QStringLiteral("inboundTag")])) == QStringList{X::TunTag};
        }
        QVERIFY(dnsRule);
    }

    void editorKeepsAJsonProfileAsItIsPrettyPrinted()
    {
        const QString json = QStringLiteral(R"({"remarks":"A","outbounds":[{"protocol":"freedom","tag":"direct"}]})");
        const QString editable = X::editableJson(jsonProfile(json, QStringLiteral("A")));
        QCOMPARE(parse(editable), parse(json));
        QVERIFY(editable.split(QLatin1Char('\n')).size() > 3);
    }

    void renamedJsonProfileKeepsItsNameInQrAndClipboard()
    {
        const auto json = QStringLiteral(R"({"remarks":"old","outbounds":[{"protocol":"freedom"}],"unknown":42})");
        const auto profile = jsonProfile(json, QStringLiteral("Стокгольм №2 🇸🇪"));
        const auto compact = X::shareJson(profile);
        QVERIFY(!compact.contains(QLatin1Char('\n')));
        QCOMPARE(parse(compact), parse(X::editableJson(profile)));
        QCOMPARE(parse(compact).value(QStringLiteral("unknown")).toInt(), 42);
        const auto servers = SubscriptionParser::parse(compact);
        QCOMPARE(servers.size(), 1);
        QCOMPARE(servers.first().name, profile.name);
        QCOMPARE(profile.xrayJson, json);
    }

    void httpInboundAloneGetsItsOwnAuthorization()
    {
        const QString adapted = X::fromOutbound(link(QStringLiteral("trojan://p@t.example.com:443#T")));
        ConfigTweaks tweaks;
        tweaks.localProxy = LocalProxy{std::nullopt, ProxyInbound{8080, {}, {}}, false};
        const auto inbounds = arr(parse(X::applyTweaks(adapted, tweaks))[QStringLiteral("inbounds")]);
        QCOMPARE(tags(inbounds), (QStringList{QStringLiteral("tun-in"), QStringLiteral("local-http")}));
        QCOMPARE(s(obj(inbounds[1])[QStringLiteral("listen")]), QStringLiteral("127.0.0.1"));
        QVERIFY(!obj(obj(inbounds[1])[QStringLiteral("settings")]).contains(QStringLiteral("accounts")));
    }

    void credentialsAreTakenFromTheJsonConfigsOwnInbound()
    {
        const QString json = QStringLiteral(R"({"inbounds":[{"protocol":"http","port":1},{"protocol":"socks","settings":{"auth":"password",
            "accounts":[{"user":"a","pass":"b"}]}}],"outbounds":[]})");
        QCOMPARE(X::jsonInboundAccount(json, QStringLiteral("socks")), std::optional(qMakePair(QStringLiteral("a"), QStringLiteral("b"))));
        QVERIFY(!X::jsonInboundAccount(json, QStringLiteral("http")));
    }

    void proxyOnlyModeListensOnTheSocksPortWithOptionalAuth()
    {
        const Outbound outbound = link(QStringLiteral("trojan://p@t.example.com:443#T"));
        const auto open = obj(arr(parse(X::fromOutbound(outbound, LocalInbound::proxy(10808, false)))[QStringLiteral("inbounds")]).first());
        QCOMPARE(s(open[QStringLiteral("tag")]), X::TunTag);
        QCOMPARE(s(open[QStringLiteral("listen")]), QStringLiteral("127.0.0.1"));
        QCOMPARE(s(obj(open[QStringLiteral("settings")])[QStringLiteral("auth")]), QStringLiteral("noauth"));
        const auto locked = obj(arr(parse(X::fromOutbound(outbound, LocalInbound::proxy(1080, true, QStringLiteral("u"), QStringLiteral("p"))))[QStringLiteral("inbounds")]).first());
        QCOMPARE(s(locked[QStringLiteral("listen")]), QStringLiteral("0.0.0.0"));
        QCOMPARE(s(obj(arr(obj(locked[QStringLiteral("settings")])[QStringLiteral("accounts")])[0])[QStringLiteral("user")]), QStringLiteral("u"));
    }

    // VpnTweaksTest
    void localDnsListensOnItsPortAndTakesTheTunnelsDnsQueries()
    {
        const Outbound ws = link(QStringLiteral("vless://id@srv.example.com:443?type=ws&security=tls&path=%2Fws#WS"));
        ConfigTweaks tweaks;
        tweaks.localDnsPort = 10853;
        const auto config = parse(X::applyTweaks(X::fromOutbound(ws), tweaks));
        QJsonObject inbound;
        for (const auto &v : arr(config[QStringLiteral("inbounds")]))
            if (v.toObject().value(QStringLiteral("tag")).toString() == QLatin1String("dns-in")) inbound = v.toObject();
        QCOMPARE(inbound[QStringLiteral("port")].toInt(), 10853);
        const auto first = obj(arr(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")])[0]);
        QCOMPARE(tags(arr(first[QStringLiteral("inboundTag")])), (QStringList{QStringLiteral("dns-in"), QStringLiteral("tun-in")}));
        QCOMPARE(s(first[QStringLiteral("outboundTag")]), QStringLiteral("dns-out"));
    }

    void sniffingOffDisablesItOnTheTunnelInboundOnly()
    {
        const Outbound ws = link(QStringLiteral("vless://id@srv.example.com:443?type=ws&security=tls&path=%2Fws#WS"));
        ConfigTweaks tweaks;
        tweaks.sniffing = false;
        const auto tun = obj(arr(parse(X::applyTweaks(X::fromOutbound(ws), tweaks))[QStringLiteral("inbounds")]).first());
        QCOMPARE(s(obj(tun[QStringLiteral("sniffing")])[QStringLiteral("enabled")]), QStringLiteral("false"));
    }

    void torrentBypassGoesDirectAheadOfTheConfigsOwnRulesButAfterItsDnsOnes()
    {
        const QString json = QStringLiteral(
            R"({"outbounds":[{"tag":"proxy","protocol":"vless"},{"tag":"dns-out","protocol":"dns"},{"tag":"block","protocol":"blackhole"}],)"
            R"("routing":{"rules":[{"port":"53","outboundTag":"dns-out"},{"protocol":["bittorrent"],"outboundTag":"block"},{"network":"tcp,udp","outboundTag":"proxy"}]}})");
        ConfigTweaks tweaks;
        tweaks.torrentBypass = true;
        tweaks.torrentProcesses = {QStringLiteral("qbittorrent.exe")};
        const auto config = parse(X::applyTweaks(json, tweaks));
        const auto rules = arr(obj(config[QStringLiteral("routing")])[QStringLiteral("rules")]);
        QCOMPARE(tags(rules, QStringLiteral("outboundTag")),
                 (QStringList{QStringLiteral("dns-out"), X::RoutingDirectTag, X::RoutingDirectTag, X::RoutingDirectTag, QStringLiteral("block"), QStringLiteral("proxy")}));
        QCOMPARE(tags(arr(obj(rules[1])[QStringLiteral("process")])), QStringList{QStringLiteral("qbittorrent.exe")});
        QCOMPARE(tags(arr(obj(rules[2])[QStringLiteral("protocol")])), QStringList{QStringLiteral("bittorrent")});
        QCOMPARE(s(obj(rules[3])[QStringLiteral("port")]), X::TorrentPorts);
        QVERIFY(tags(arr(config[QStringLiteral("outbounds")])).contains(X::RoutingDirectTag));
        QCOMPARE(X::applyTweaks(json, ConfigTweaks{}), json);
    }

    void dnsFromJsonTakesTheFirstIpServer()
    {
        QCOMPARE(X::jsonDnsServer(QStringLiteral("{\"dns\":{\"servers\":[\"https://dns.google/dns-query\",\"tcp://8.8.8.8:53\"]}}")), QStringLiteral("8.8.8.8"));
        QCOMPARE(X::jsonDnsServer(QStringLiteral(R"({"dns":{"servers":[{"address":"1.1.1.1","domains":["x"]}]}})")), QStringLiteral("1.1.1.1"));
        QVERIFY(X::jsonDnsServer(QStringLiteral(R"({"dns":{"servers":["localhost"]}})")).isEmpty());
    }

    void ipv6ModePrefersIpv6ForDirectConnections()
    {
        const auto config = parse(X::preferIpv6(X::fromOutbound(link(RealityLink))));
        for (const auto &v : arr(config[QStringLiteral("outbounds")]))
            if (v.toObject().value(QStringLiteral("protocol")).toString() == QLatin1String("freedom"))
                QCOMPARE(s(obj(v.toObject()[QStringLiteral("settings")])[QStringLiteral("domainStrategy")]), QStringLiteral("UseIPv6v4"));
    }
};

QTEST_GUILESS_MAIN(ConfigBuilder)
#include "tst_configbuilder.moc"
