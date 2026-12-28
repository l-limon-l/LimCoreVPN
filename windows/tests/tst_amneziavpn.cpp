#include "parser/AmneziaVpn.h"
#include "parser/ManualLinks.h"
#include "parser/SubscriptionParser.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QTest>
#include <QtEndian>

using namespace limcore;

namespace {

QString sampleKey(char byte) { return QString::fromLatin1(QByteArray(32, byte).toBase64()); }

QJsonObject fields()
{
    return {{QStringLiteral("client_priv_key"), sampleKey('a')}, {QStringLiteral("server_pub_key"), sampleKey('b')},
            {QStringLiteral("psk_key"), sampleKey('c')}, {QStringLiteral("client_ip"), QStringLiteral("10.21.0.2, fd00::2")},
            {QStringLiteral("port"), 41337}, {QStringLiteral("mtu"), QStringLiteral("1280")},
            {QStringLiteral("allowed_ips"), QJsonArray{QStringLiteral("10.0.0.0/8"), QStringLiteral("fd00::/8")}},
            {QStringLiteral("persistent_keep_alive"), 25}, {QStringLiteral("Jc"), 4}};
}

QJsonObject document(const QJsonValue &last)
{
    const QJsonObject awg{{QStringLiteral("last_config"), last}, {QStringLiteral("Jc"), 2}, {QStringLiteral("Jmin"), 40},
                          {QStringLiteral("Jmax"), 100}, {QStringLiteral("H1"), QStringLiteral("321123-321456")}};
    const QJsonObject other{{QStringLiteral("container"), QStringLiteral("amnezia-awg")}, {QStringLiteral("awg"), fields()}};
    const QJsonObject selected{{QStringLiteral("container"), QStringLiteral("amnezia-awg2")}, {QStringLiteral("awg"), awg}};
    return {{QStringLiteral("description"), QStringLiteral("Demo")}, {QStringLiteral("hostName"), QStringLiteral("2001:db8::1")},
            {QStringLiteral("defaultContainer"), QStringLiteral("amnezia-awg2")}, {QStringLiteral("containers"), QJsonArray{other, selected}},
            {QStringLiteral("dns1"), QStringLiteral("10.21.0.1")}};
}

QByteArray packed(const QJsonObject &doc) { return qCompress(QJsonDocument(doc).toJson(QJsonDocument::Compact)); }

QString link(const QByteArray &bytes)
{
    return QStringLiteral("vpn://") + QString::fromLatin1(bytes.toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals));
}

}  // namespace

class AmneziaVpnTest : public QObject {
    Q_OBJECT

private slots:
    void compressedSubscription()
    {
        const auto client = QString::fromUtf8(QJsonDocument(fields()).toJson());
        const auto uri = link(packed(document(client)));
        QVERIFY(ManualLinks::isLink(uri));
        const auto servers = SubscriptionParser::parse(QString::fromLatin1(uri.toUtf8().toBase64()));
        QCOMPARE(servers.size(), 1);
        QCOMPARE(servers.first().name, QStringLiteral("Demo"));
        QCOMPARE(servers.first().address, QStringLiteral("2001:db8::1"));
        QCOMPARE(servers.first().port, 41337);
        const auto config = QJsonDocument::fromJson(servers.first().json.toUtf8()).object();
        const auto settings = config.value(QStringLiteral("outbounds"))[0][QStringLiteral("settings")];
        QCOMPARE(settings[QStringLiteral("amnezia")][QStringLiteral("jc")].toInt(), 4);
        QCOMPARE(settings[QStringLiteral("amnezia")][QStringLiteral("h1")].toString(), QStringLiteral("321123-321456"));
        QCOMPARE(settings[QStringLiteral("address")].toArray(), (QJsonArray{QStringLiteral("10.21.0.2/32"), QStringLiteral("fd00::2/128")}));
        const auto peer = settings[QStringLiteral("peers")][0];
        QCOMPARE(peer[QStringLiteral("endpoint")].toString(), QStringLiteral("[2001:db8::1]:41337"));
        QCOMPARE(peer[QStringLiteral("preSharedKey")].toString(), sampleKey('c'));
        QCOMPARE(peer[QStringLiteral("keepAlive")].toInt(), 25);
        QCOMPARE(peer[QStringLiteral("allowedIPs")].toArray(), fields()[QStringLiteral("allowed_ips")].toArray());
    }

    void uncompressedJson()
    {
        const auto doc = document(fields());
        const auto compressed = AmneziaVpn::parse(link(packed(doc)));
        QVERIFY(compressed);
        const auto raw = QJsonDocument(doc).toJson(QJsonDocument::Compact);
        QVERIFY(AmneziaVpn::parse(link(raw)) == compressed);
        QVERIFY(AmneziaVpn::parse(link(QByteArray("\xef\xbb\xbf  \r\n") + raw)) == compressed);
        QVERIFY(!AmneziaVpn::parse(link(raw + QByteArray(256 * 1024, ' '))));
    }

    void embeddedConfigAndRawZlib()
    {
        auto client = fields();
        client.insert(QStringLiteral("config"), QStringLiteral("[Interface]\nJc = 5\nDNS = $DNS1, $DNS2\n[Peer]\nEndpoint = awg.test:4400"));
        const auto config = ManualLinks::parse(link(packed(document(client)).mid(4)));
        QVERIFY(config);
        const auto settings = config->value(QStringLiteral("outbounds"))[0][QStringLiteral("settings")];
        QCOMPARE(settings[QStringLiteral("amnezia")][QStringLiteral("jc")].toInt(), 5);
        QCOMPARE(settings[QStringLiteral("mtu")].toInt(), 1280);
        QCOMPARE(settings[QStringLiteral("remoteDNS")].toArray(), QJsonArray{QStringLiteral("10.21.0.1")});
        QCOMPARE(settings[QStringLiteral("peers")][0][QStringLiteral("endpoint")].toString(), QStringLiteral("awg.test:4400"));
    }

    void malformedOrUnsupportedExport()
    {
        QVERIFY(!AmneziaVpn::parse(QStringLiteral("vpn://%%%")));
        QVERIFY(!AmneziaVpn::parse(link(packed(document(QStringLiteral("not JSON"))))));
        auto doc = document(fields());
        doc.insert(QStringLiteral("containers"), QJsonArray{QJsonObject{{QStringLiteral("container"), QStringLiteral("amnezia-xray")}}});
        QVERIFY(!AmneziaVpn::parse(link(packed(doc))));
        auto wg = fields();
        wg.remove(QStringLiteral("Jc"));
        doc.insert(QStringLiteral("containers"), QJsonArray{QJsonObject{{QStringLiteral("container"), QStringLiteral("amnezia-awg")},
                                                                       {QStringLiteral("awg"), wg}}});
        QVERIFY(!AmneziaVpn::parse(link(packed(doc))));
    }

    void decompressionLimits()
    {
        auto doc = document(fields());
        const auto valid = packed(doc);
        QVERIFY(AmneziaVpn::parse(link(valid)));
        QVERIFY(!AmneziaVpn::parse(link(valid + 'x')));
        doc.insert(QStringLiteral("padding"), QString(256 * 1024, QLatin1Char('x')));
        auto large = packed(doc);
        QVERIFY(!AmneziaVpn::parse(link(large)));
        QVERIFY(!AmneziaVpn::parse(link(large.mid(4))));
        qToBigEndian<quint32>(1024, large.data());
        QVERIFY(!AmneziaVpn::parse(link(large)));
    }
};

QTEST_GUILESS_MAIN(AmneziaVpnTest)
#include "tst_amneziavpn.moc"
