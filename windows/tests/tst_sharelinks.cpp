// ShareLinkParserTest and ShareLinkEncoderTest of the Kotlin apps.
#include "parser/ManualLinks.h"
#include "parser/ShareLinkParser.h"
#include "parser/SubscriptionParser.h"
#include "xray/XrayConfigBuilder.h"

#include <QJsonArray>
#include <QJsonDocument>

#include <QTest>

using namespace limcore;

class ShareLinks : public QObject {
    Q_OBJECT

private slots:
    void parsesVlessRealityLink()
    {
        const QString link = QStringLiteral(
            "vless://0b1e7c1a-2f3d-4e5f-8a9b-1c2d3e4f5a6b@fi.example.com:443"
            "?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com"
            "&fp=chrome&pbk=SbVKOEMjK0sIlbwg4akyBg5mL5KZwwB-ed4eEE7YnRc&sid=6ba85179e30d4fc2"
            "&type=tcp&headerType=none#%F0%9F%87%AB%F0%9F%87%AE%20%D0%A4%D0%B8%D0%BD%D0%BB%D1%8F%D0%BD%D0%B4%D0%B8%D1%8F");
        const auto parsed = ShareLinkParser::parse(link);
        QVERIFY(parsed);
        const Outbound &o = parsed->outbound;
        QCOMPARE(parsed->name, QStringLiteral("🇫🇮 Финляндия"));
        QCOMPARE(o.protocol, Protocol::Vless);
        QCOMPARE(o.address, QStringLiteral("fi.example.com"));
        QCOMPARE(o.port, 443);
        QCOMPARE(o.credential, QStringLiteral("0b1e7c1a-2f3d-4e5f-8a9b-1c2d3e4f5a6b"));
        QCOMPARE(o.flow, QStringLiteral("xtls-rprx-vision"));
        QCOMPARE(o.security, QStringLiteral("reality"));
        QCOMPARE(o.sni, QStringLiteral("www.microsoft.com"));
        QCOMPARE(o.publicKey, QStringLiteral("SbVKOEMjK0sIlbwg4akyBg5mL5KZwwB-ed4eEE7YnRc"));
        QCOMPARE(o.shortId, QStringLiteral("6ba85179e30d4fc2"));
        QCOMPARE(o.network, QStringLiteral("tcp"));
    }

    void parsesVlessWsTlsLinkWithIpv6Host()
    {
        const auto o = ShareLinkParser::parse(QStringLiteral(
            "vless://uuid@[2001:db8::1]:8443?security=tls&type=ws&path=%2Fws%3Fed%3D2048&host=cdn.example.com&sni=cdn.example.com#ws"))->outbound;
        QCOMPARE(o.address, QStringLiteral("2001:db8::1"));
        QCOMPARE(o.port, 8443);
        QCOMPARE(o.network, QStringLiteral("ws"));
        QCOMPARE(o.path, QStringLiteral("/ws?ed=2048"));
        QCOMPARE(o.host, QStringLiteral("cdn.example.com"));
    }

    void readsPinnedCertificateAndVerifyNames()
    {
        // A CDN fronting link: the SNI's certificate doesn't match, the pin is what lets it through.
        const auto o = ShareLinkParser::parse(QStringLiteral(
            "vless://f9a9aa1f-75fb-4490-9155-85567af7a0ff@199.232.78.160:443"
            "?pcs=CD6E838B9BFE31CAB8B3D5C858B0D6223FE84ECE236C1FDB281BE93C302E1E6E&path=%2F%3Fed%3D2048"
            "&security=tls&encryption=none&insecure=0&host=edge.global.ssl.fastly.net.&fp=chrome&type=ws"
            "&allowInsecure=0&sni=firefox.com#US"))->outbound;
        QCOMPARE(o.pinnedPeerCertSha256, QStringLiteral("CD6E838B9BFE31CAB8B3D5C858B0D6223FE84ECE236C1FDB281BE93C302E1E6E"));
        QVERIFY(o.verifyPeerCertByName.isEmpty());
        QVERIFY(!o.allowInsecure);
        QCOMPARE(o.sni, QStringLiteral("firefox.com"));

        const auto two = ShareLinkParser::parse(QStringLiteral("trojan://pw@t.example.com:443?pcs=aa:bb~cc,%20dd&vcn=a.example.com~b.example.com#T"))->outbound;
        QCOMPARE(two.pinnedPeerCertSha256, QStringLiteral("aa:bb,cc,dd"));
        QCOMPARE(two.verifyPeerCertByName, QStringLiteral("a.example.com,b.example.com"));
    }

    void parsesTrojanLinkWithDefaultTls()
    {
        const auto o = ShareLinkParser::parse(QStringLiteral("trojan://p%40ss@t.example.com:443?sni=t.example.com#Trojan"))->outbound;
        QCOMPARE(o.protocol, Protocol::Trojan);
        QCOMPARE(o.credential, QStringLiteral("p@ss"));
        QCOMPARE(o.security, QStringLiteral("tls"));
    }

    void parsesVmessLink()
    {
        const QByteArray json = R"({"v":"2","ps":"VMess WS","add":"v.example.com","port":"443","id":"uuid-1","aid":"0",)"
                                R"("scy":"auto","net":"ws","type":"none","host":"v.example.com","path":"/vm","tls":"tls","sni":"v.example.com"})";
        const auto parsed = ShareLinkParser::parse(QStringLiteral("vmess://") + QString::fromLatin1(json.toBase64()));
        QVERIFY(parsed);
        QCOMPARE(parsed->name, QStringLiteral("VMess WS"));
        QCOMPARE(parsed->outbound.protocol, Protocol::Vmess);
        QCOMPARE(parsed->outbound.port, 443);
        QCOMPARE(parsed->outbound.network, QStringLiteral("ws"));
        QCOMPARE(parsed->outbound.security, QStringLiteral("tls"));
        QCOMPARE(parsed->outbound.path, QStringLiteral("/vm"));
    }

    void parsesShadowsocksSip002AndLegacyLinks()
    {
        const QString userInfo = QString::fromLatin1(QByteArray("2022-blake3-aes-128-gcm:secret").toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals));
        const auto sip002 = ShareLinkParser::parse(QStringLiteral("ss://") + userInfo + QStringLiteral("@ss.example.com:8388#SS"))->outbound;
        QCOMPARE(sip002.encryption, QStringLiteral("2022-blake3-aes-128-gcm"));
        QCOMPARE(sip002.credential, QStringLiteral("secret"));
        QCOMPARE(sip002.port, 8388);

        const QString legacyBody = QString::fromLatin1(QByteArray("aes-256-gcm:pw@1.2.3.4:8389").toBase64());
        const auto legacy = ShareLinkParser::parse(QStringLiteral("ss://") + legacyBody + QStringLiteral("#Legacy"));
        QVERIFY(legacy);
        QCOMPARE(legacy->name, QStringLiteral("Legacy"));
        QCOMPARE(legacy->outbound.address, QStringLiteral("1.2.3.4"));
        QCOMPARE(legacy->outbound.encryption, QStringLiteral("aes-256-gcm"));
    }

    void rejectsUnsupportedAndMalformedLinks()
    {
        QVERIFY(!ShareLinkParser::parse(QStringLiteral("hysteria2://pw@h.example.com:443")));
        QVERIFY(!ShareLinkParser::parse(QStringLiteral("vless://uuid@host-without-port")));
        QVERIFY(!ShareLinkParser::parse(QStringLiteral("not a link")));
    }

    void linksSurviveEncodeAndParse()
    {
        const QStringList links{
            QStringLiteral("vless://11111111-2222-3333-4444-555555555555@r.example.com:443?security=reality&sni=www.microsoft.com&fp=chrome"
                           "&pbk=KEY&sid=abcd&spx=%2F&flow=xtls-rprx-vision&type=tcp#Reality%20NL"),
            QStringLiteral("vless://id@x.example.com:443?type=xhttp&security=tls&path=%2Fx&host=h.example.com&mode=auto&alpn=h2,http%2F1.1#XHTTP"),
            QStringLiteral("vless://id@g.example.com:443?type=grpc&security=tls&serviceName=svc&mode=multi#gRPC"),
            QStringLiteral("trojan://p%40ss@t.example.com:443?security=tls&sni=t.example.com&allowInsecure=1#Trojan"),
            QStringLiteral("ss://MjAyMi1ibGFrZTMtYWVzLTI1Ni1nY206a2V5@s.example.com:8388#SS"),
            QStringLiteral("vless://id@[2001:db8::1]:443?security=tls&type=ws&path=%2Fws#v6"),
            QStringLiteral("vless://id@p.example.com:443?security=tls&type=ws&sni=firefox.com&pcs=AB12,CD34&vcn=p.example.com#Pinned"),
        };
        for (const QString &link : links) {
            const auto parsed = ShareLinkParser::parse(link);
            QVERIFY2(parsed, qPrintable(link));
            const auto again = ShareLinkParser::parse(ShareLinkEncoder::encode(parsed->name, parsed->outbound));
            QVERIFY2(again, qPrintable(link));
            QCOMPARE(again->name, parsed->name);
            QVERIFY2(again->outbound == parsed->outbound, qPrintable(link));
        }
    }

    void vmessSurvivesEncodeAndParse()
    {
        const Outbound base = ShareLinkParser::parse(QStringLiteral(
            "vless://11111111-2222-3333-4444-555555555555@r.example.com:443?security=reality&sni=www.microsoft.com&fp=chrome"
            "&pbk=KEY&sid=abcd&spx=%2F&flow=xtls-rprx-vision&type=tcp#Reality%20NL"))->outbound;
        Outbound ws = base;
        ws.protocol = Protocol::Vmess;
        ws.encryption = QStringLiteral("auto");
        ws.flow.clear();
        ws.security = QStringLiteral("tls");
        ws.publicKey.clear();
        ws.shortId.clear();
        ws.spiderX.clear();
        ws.network = QStringLiteral("ws");
        ws.path = QStringLiteral("/v");
        ws.host = QStringLiteral("v.example.com");
        Outbound grpc = base;
        grpc.protocol = Protocol::Vmess;
        grpc.encryption = QStringLiteral("auto");
        grpc.flow.clear();
        grpc.security = QStringLiteral("none");
        grpc.publicKey.clear();
        grpc.shortId.clear();
        grpc.spiderX.clear();
        grpc.sni.clear();
        grpc.fingerprint.clear();
        grpc.network = QStringLiteral("grpc");
        grpc.serviceName = QStringLiteral("svc");
        grpc.mode = QStringLiteral("multi");
        for (const Outbound &o : {ws, grpc}) {
            const auto again = ShareLinkParser::parse(ShareLinkEncoder::encode(QStringLiteral("VM ess"), o));
            QVERIFY(again);
            QCOMPARE(again->name, QStringLiteral("VM ess"));
            // The vmess format carries gRPC's service name in "path" and its mode in "type".
            Outbound parsed = again->outbound;
            if (parsed.network == QLatin1String("grpc")) {
                parsed.path.clear();
                parsed.headerType.clear();
            }
            QVERIFY(parsed == o);
        }
    }
    // ManualLinksTest and Hysteria2LinkTest of the Kotlin apps.
    void manualLinksHysteria2()
    {
        const auto config = ManualLinks::parse(QStringLiteral(
            "hysteria2://p%40ss@h.example.com:443,20000-30000/?sni=s.example.com&insecure=1&obfs=salamander&obfs-password=ob&pinSHA256=AB:CD#My%20HY2"));
        QVERIFY(config);
        QCOMPARE(config->value(QStringLiteral("remarks")).toString(), QStringLiteral("My HY2"));
        const QJsonObject proxy = config->value(QStringLiteral("outbounds")).toArray().first().toObject();
        QCOMPARE(proxy.value(QStringLiteral("protocol")).toString(), QStringLiteral("hysteria"));
        QCOMPARE(proxy[QStringLiteral("settings")][QStringLiteral("port")].toInt(), 443);
        const QJsonObject stream = proxy.value(QStringLiteral("streamSettings")).toObject();
        QCOMPARE(stream[QStringLiteral("hysteriaSettings")][QStringLiteral("auth")].toString(), QStringLiteral("p@ss"));
        QCOMPARE(stream[QStringLiteral("tlsSettings")][QStringLiteral("serverName")].toString(), QStringLiteral("s.example.com"));
        QCOMPARE(stream[QStringLiteral("tlsSettings")][QStringLiteral("pinnedPeerCertSha256")].toString(), QStringLiteral("abcd"));
        QCOMPARE(stream[QStringLiteral("tlsSettings")][QStringLiteral("allowInsecure")].toBool(), true);
        const QJsonArray masks = stream[QStringLiteral("finalmask")][QStringLiteral("udp")].toArray();
        QCOMPARE(masks.size(), 2);
        QCOMPARE(masks[0][QStringLiteral("type")].toString(), QStringLiteral("salamander"));
        QCOMPARE(masks[1][QStringLiteral("settings")][QStringLiteral("remotePorts")].toString(), QStringLiteral("443,20000-30000"));

        const auto v6 = ManualLinks::parse(QStringLiteral("hy2://secret@[2001:db8::1]?mport=1000-2000"));
        QVERIFY(v6);
        const QJsonObject s6 = v6->value(QStringLiteral("outbounds")).toArray().first()[QStringLiteral("settings")].toObject();
        QCOMPARE(s6.value(QStringLiteral("address")).toString(), QStringLiteral("2001:db8::1"));
        QCOMPARE(s6.value(QStringLiteral("port")).toInt(), 443);
        QVERIFY(!ManualLinks::parse(QStringLiteral("hysteria2://x@h:443?obfs=other")));
        QVERIFY(!ManualLinks::parse(QStringLiteral("hysteria2://x@h:99999")));
    }

    void manualLinksSocks()
    {
        auto user = [](const std::optional<QJsonObject> &c) {
            return c->value(QStringLiteral("outbounds")).toArray().first()[QStringLiteral("settings")][QStringLiteral("servers")][0][QStringLiteral("users")][0].toObject();
        };
        const auto plain = ManualLinks::parse(QStringLiteral("socks5://bob:p%40ss@s.example.com:1080#My%20Socks"));
        QVERIFY(plain);
        QCOMPARE(plain->value(QStringLiteral("remarks")).toString(), QStringLiteral("My Socks"));
        QCOMPARE(user(plain).value(QStringLiteral("user")).toString(), QStringLiteral("bob"));
        QCOMPARE(user(plain).value(QStringLiteral("pass")).toString(), QStringLiteral("p@ss"));
        const auto v2rayN = ManualLinks::parse(QStringLiteral("socks://Ym9iOnNlY3JldA==@1.2.3.4:1080#S"));
        QVERIFY(v2rayN);
        QCOMPARE(user(v2rayN).value(QStringLiteral("pass")).toString(), QStringLiteral("secret"));
        const auto legacy = ManualLinks::parse(QStringLiteral("socks://Ym9iOnNlY3JldEBoLmV4YW1wbGUuY29tOjEwODA#L"));
        QVERIFY(legacy);
        QCOMPARE(legacy->value(QStringLiteral("outbounds")).toArray().first()[QStringLiteral("settings")][QStringLiteral("servers")][0][QStringLiteral("address")].toString(),
                 QStringLiteral("h.example.com"));
        const auto open = ManualLinks::parse(QStringLiteral("socks://[2001:db8::1]:1080"));
        QVERIFY(open);
        QVERIFY(!open->value(QStringLiteral("outbounds")).toArray().first()[QStringLiteral("settings")][QStringLiteral("servers")][0].toObject().contains(QStringLiteral("users")));
        QVERIFY(!ManualLinks::parse(QStringLiteral("socks://h.example.com")));
        QVERIFY(!ManualLinks::parse(QStringLiteral("socks://h.example.com:70000")));
    }

    void manualLinksWireGuard()
    {
        const auto config = ManualLinks::parse(QStringLiteral(
            "wireguard://cHJpdmF0ZStrZXk%3D@162.159.192.1:2408/?publickey=bmc%2Bkey%3D&address=172.16.0.2%2F32%2C2606%3A4700%3A%3A2%2F128"
            "&reserved=AQID&mtu=1280&presharedkey=psk#WARP"));
        QVERIFY(config);
        QCOMPARE(config->value(QStringLiteral("remarks")).toString(), QStringLiteral("WARP"));
        const QJsonObject settings = config->value(QStringLiteral("outbounds")).toArray().first()[QStringLiteral("settings")].toObject();
        QCOMPARE(settings.value(QStringLiteral("secretKey")).toString(), QStringLiteral("cHJpdmF0ZStrZXk="));
        QCOMPARE(settings.value(QStringLiteral("address")).toArray(), (QJsonArray{QStringLiteral("172.16.0.2/32"), QStringLiteral("2606:4700::2/128")}));
        QCOMPARE(settings.value(QStringLiteral("reserved")).toArray(), (QJsonArray{1, 2, 3}));
        QCOMPARE(settings.value(QStringLiteral("mtu")).toInt(), 1280);
        const QJsonObject peer = settings.value(QStringLiteral("peers")).toArray().first().toObject();
        QCOMPARE(peer.value(QStringLiteral("publicKey")).toString(), QStringLiteral("bmc+key="));
        QCOMPARE(peer.value(QStringLiteral("preSharedKey")).toString(), QStringLiteral("psk"));
        QCOMPARE(peer.value(QStringLiteral("endpoint")).toString(), QStringLiteral("162.159.192.1:2408"));
        QVERIFY(!ManualLinks::parse(QStringLiteral("wireguard://key@h.example.com:51820")));  // no public key
    }

    void subscriptionsKeepManualLinksAsJson()
    {
        const auto servers = SubscriptionParser::parse(QStringLiteral(
            "vless://uuid@v.example.com:443?security=tls#V\n"
            "socks://bob:pw@s.example.com:1080#S\n"
            "wg://a2V5@w.example.com:51820?publickey=cHVi#W\n"
            "hy2://pw@h.example.com:443#H"));
        QCOMPARE(servers.size(), 4);
        QCOMPARE(servers[1].name, QStringLiteral("S"));
        QVERIFY(servers[1].isJson());
        QCOMPARE(servers[1].address, QStringLiteral("s.example.com"));
        QCOMPARE(servers[1].port, 1080);
        QCOMPARE(servers[2].address, QStringLiteral("w.example.com"));
        QCOMPARE(servers[2].port, 51820);
        QCOMPARE(servers[3].transport, QStringLiteral("HYSTERIA2 / TLS"));
    }
    void udpServersAreFoundAndMarked()
    {
        auto profile = [](const QString &link) {
            Profile p;
            p.xrayJson = QString::fromUtf8(QJsonDocument(*ManualLinks::parse(link)).toJson(QJsonDocument::Compact));
            return p;
        };
        const Profile wg = profile(QStringLiteral("wg://a2V5@w.example.com:51820?publickey=cHVi#W"));
        QCOMPARE(XrayConfigBuilder::serverOf(wg), qMakePair(QStringLiteral("w.example.com"), 51820));
        QVERIFY(XrayConfigBuilder::isUdpServer(wg));
        QVERIFY(XrayConfigBuilder::isUdpServer(profile(QStringLiteral("hy2://pw@h.example.com:443#H"))));
        QVERIFY(!XrayConfigBuilder::isUdpServer(profile(QStringLiteral("socks://h.example.com:1080"))));
    }
};

QTEST_GUILESS_MAIN(ShareLinks)
#include "tst_sharelinks.moc"
