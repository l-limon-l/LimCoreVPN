// ShareLinkParserTest and ShareLinkEncoderTest of the Kotlin apps.
#include "parser/ShareLinkParser.h"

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
};

QTEST_GUILESS_MAIN(ShareLinks)
#include "tst_sharelinks.moc"
