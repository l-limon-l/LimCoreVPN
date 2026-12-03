// C1: the manual entry's C++ port builds what the Kotlin ManualServer builds (the same samples as
// ManualServerTest, whose output is native/libcore/testdata/manual-*.json), plus UDP over TCP.
#include "xray/ManualServer.h"

#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QTest>

using namespace limcore;

namespace {

const QString Uuid = QStringLiteral("d3c5e4a1-7b2f-4c1e-9a8d-6f0b2e3c4d5a");

QJsonObject proxyOf(const QString &config)
{
    for (const auto &v : QJsonDocument::fromJson(config.toUtf8()).object().value(QStringLiteral("outbounds")).toArray())
        if (v.toObject().value(QStringLiteral("tag")).toString() == QLatin1String("proxy")) return v.toObject();
    return {};
}

QJsonObject fixture(const QString &name)
{
    QFile f(QStringLiteral(LIMCORE_REPO_DIR "/native/libcore/testdata/manual-%1.json").arg(name));
    if (!f.open(QIODevice::ReadOnly)) return {};
    return proxyOf(QString::fromUtf8(f.readAll()));
}

QHash<QString, ManualServer> samples()
{
    QHash<QString, ManualServer> s;
    ManualServer r;
    r.name = QStringLiteral("Manual REALITY"); r.address = QStringLiteral("203.0.113.10"); r.secret = Uuid; r.flow = QStringLiteral("xtls-rprx-vision");
    r.security = QStringLiteral("reality"); r.sni = QStringLiteral("www.microsoft.com"); r.publicKey = QStringLiteral("HvsJhfQhf8vzj6KzGfXA93IzU979KlyBBoZqBvLqk_c");
    r.shortId = QStringLiteral("6ba85179e30d4fc2");
    s.insert(QStringLiteral("vless-reality"), r);

    ManualServer k;
    k.address = QStringLiteral("203.0.113.11"); k.port = QStringLiteral("8443"); k.secret = Uuid; k.network = QStringLiteral("kcp");
    k.kcpMtu = QStringLiteral("1350"); k.kcpTti = QStringLiteral("20"); k.kcpCwndMultiplier = QStringLiteral("2"); k.kcpMaxSendingWindow = QStringLiteral("2700");
    k.security = QStringLiteral("tls"); k.sni = QStringLiteral("example.com"); k.headerType = QStringLiteral("wechat");
    k.finalMask = QStringLiteral(R"({"udp":[{"type":"noise","settings":{"noise":[{"rand":"10-20","delay":"10-16"}]}}]})");
    s.insert(QStringLiteral("vless-kcp-finalmask"), k);

    ManualServer v;
    v.protocol = QStringLiteral("vmess"); v.address = QStringLiteral("203.0.113.12"); v.secret = Uuid; v.encryption = QStringLiteral("aes-128-gcm");
    v.network = QStringLiteral("ws"); v.host = QStringLiteral("cdn.example.com"); v.path = QStringLiteral("/ws"); v.security = QStringLiteral("tls");
    v.sni = QStringLiteral("cdn.example.com"); v.fingerprint = QStringLiteral("firefox"); v.alpn = QStringLiteral("h2,http/1.1");
    s.insert(QStringLiteral("vmess-ws-tls"), v);

    ManualServer t;
    t.protocol = QStringLiteral("trojan"); t.address = QStringLiteral("203.0.113.13"); t.secret = QStringLiteral("pass"); t.network = QStringLiteral("grpc");
    t.serviceName = QStringLiteral("grpc"); t.multiMode = true; t.security = QStringLiteral("tls"); t.sni = QStringLiteral("example.com");
    s.insert(QStringLiteral("trojan-grpc"), t);

    ManualServer ss;
    ss.protocol = QStringLiteral("shadowsocks"); ss.address = QStringLiteral("203.0.113.14"); ss.port = QStringLiteral("8388");
    ss.encryption = QStringLiteral("chacha20-ietf-poly1305"); ss.secret = QStringLiteral("pass"); ss.headerType = QStringLiteral("http");
    ss.host = QStringLiteral("example.com"); ss.path = QStringLiteral("/");
    s.insert(QStringLiteral("shadowsocks-tcp-http"), ss);

    ManualServer so;
    so.protocol = QStringLiteral("socks"); so.address = QStringLiteral("203.0.113.15"); so.port = QStringLiteral("1080"); so.user = QStringLiteral("u");
    so.secret = QStringLiteral("p"); so.network = QStringLiteral("xhttp"); so.path = QStringLiteral("/x"); so.xhttpMode = QStringLiteral("packet-up");
    so.security = QStringLiteral("tls"); so.sni = QStringLiteral("example.com");
    s.insert(QStringLiteral("socks-xhttp"), so);

    ManualServer w;
    w.protocol = QStringLiteral("wireguard"); w.address = QStringLiteral("203.0.113.16"); w.port = QStringLiteral("51820");
    w.secretKey = QStringLiteral("QOEsZdEJw2h+Y2u5Qc/poYf+xGlbhg3rrgcdP9IZS9g="); w.peerPublicKey = QStringLiteral("ZCYnyTNzkylF3ToREpTbzV3OJYrN8oYzRuVs9GOXDtw=");
    w.reserved = QStringLiteral("1, 2, 3");
    s.insert(QStringLiteral("wireguard"), w);

    ManualServer h;
    h.protocol = QStringLiteral("hysteria"); h.address = QStringLiteral("203.0.113.17"); h.secret = QStringLiteral("secret"); h.sni = QStringLiteral("example.com");
    s.insert(QStringLiteral("hysteria"), h);
    return s;
}

}  // namespace

class ManualServerTest : public QObject {
    Q_OBJECT

private slots:
    void sameOutboundsAsTheKotlinOne_data()
    {
        QTest::addColumn<QString>("name");
        for (const QString &name : samples().keys()) QTest::newRow(qPrintable(name)) << name;
    }

    void sameOutboundsAsTheKotlinOne()
    {
        QFETCH(QString, name);
        const QJsonObject expected = fixture(name);
        QVERIFY2(!expected.isEmpty(), "fixture missing");
        ManualServer::Problem problem = ManualServer::Problem::None;
        const QJsonObject built = proxyOf(samples().value(name).toConfig(&problem));
        QCOMPARE(int(problem), int(ManualServer::Problem::None));
        if (built != expected)
            qWarning().noquote() << QJsonDocument(built).toJson(QJsonDocument::Compact) << "\n vs \n" << QJsonDocument(expected).toJson(QJsonDocument::Compact);
        QCOMPARE(built, expected);
    }

    void problemsAreReported()
    {
        auto problem = [](const ManualServer &s) {
            ManualServer::Problem p = ManualServer::Problem::None;
            s.toConfig(&p);
            return p;
        };
        using P = ManualServer::Problem;
        ManualServer s;
        QCOMPARE(problem(s), P::Address);
        s.address = QStringLiteral("a.b");
        s.port = QStringLiteral("70000");
        QCOMPARE(problem(s), P::Port);
        s.port = QStringLiteral("443");
        QCOMPARE(problem(s), P::Secret);
        s.secret = QStringLiteral("x");
        s.network = QStringLiteral("kcp");
        s.kcpMtu = QStringLiteral("big");
        QCOMPARE(problem(s), P::Number);
        s.kcpMtu.clear();
        s.finalMask = QStringLiteral("{");
        QCOMPARE(problem(s), P::Json);
        ManualServer w;
        w.protocol = QStringLiteral("wireguard");
        w.address = QStringLiteral("a.b");
        QCOMPARE(problem(w), P::Keys);
        QVERIFY(!ManualServer::problemText(P::Keys).isEmpty());
    }

    void shadowsocksUdpOverTcp()
    {
        ManualServer s;
        s.protocol = QStringLiteral("shadowsocks");
        s.address = QStringLiteral("1.2.3.4");
        s.port = QStringLiteral("8388");
        s.secret = QStringLiteral("pw");
        auto server = [](const ManualServer &m) {
            return proxyOf(m.toConfig()).value(QStringLiteral("settings")).toObject().value(QStringLiteral("servers")).toArray().first().toObject();
        };
        QVERIFY(!server(s).contains(QStringLiteral("uot")));
        s.uot = true;
        QVERIFY(server(s).value(QStringLiteral("uot")).toBool());
        // The form's map works the same way.
        QVERIFY(server(ManualServer::fromMap({{QStringLiteral("protocol"), QStringLiteral("shadowsocks")}, {QStringLiteral("address"), QStringLiteral("1.2.3.4")},
                                               {QStringLiteral("secret"), QStringLiteral("pw")}, {QStringLiteral("uot"), true}}))
                    .value(QStringLiteral("uot")).toBool());
    }

    void customOutboundGetsTheProxyTag()
    {
        ManualServer c;
        c.protocol = QStringLiteral("custom");
        c.customJson = QStringLiteral(R"({"protocol":"freedom"})");
        QCOMPARE(proxyOf(c.toConfig()).value(QStringLiteral("protocol")).toString(), QStringLiteral("freedom"));
    }
};

QTEST_GUILESS_MAIN(ManualServerTest)
#include "tst_manualserver.moc"
