// SubscriptionParserTest of the Kotlin apps, plus profiles.json round trips.
#include "data/Models.h"
#include "data/ProfileRepository.h"
#include "parser/SubscriptionParser.h"

#include <QDateTime>
#include <QJsonDocument>
#include <QTimeZone>
#include <QTest>

using namespace limcore;

class Subscriptions : public QObject {
    Q_OBJECT

    const QString links = QStringLiteral(
        "vless://uuid@a.example.com:443?security=tls&type=tcp#A\n"
        "trojan://pw@b.example.com:443#B\n"
        "hysteria2://pw@c.example.com:443#Unsupported");

    static QStringList names(const QList<ImportedServer> &servers)
    {
        QStringList r;
        for (const auto &s : servers) r << s.name;
        return r;
    }

private slots:
    void readsClockSkewFromDateHeader()
    {
        const qint64 server = QDateTime(QDate(2026, 10, 16), QTime(15, 0, 0), QTimeZone::UTC).toMSecsSinceEpoch();
        QCOMPARE(ProfileRepository::clockSkewSeconds("Fri, 16 Oct 2026 15:00:00 GMT", server), std::optional<qint64>(0));
        QCOMPARE(ProfileRepository::clockSkewSeconds("Fri, 16 Oct 2026 14:50:00 GMT", server), std::optional<qint64>(600));
        QCOMPARE(ProfileRepository::clockSkewSeconds("Fri, 16 Oct 2026 15:05:30 GMT", server), std::optional<qint64>(-330));
        QCOMPARE(ProfileRepository::clockSkewSeconds("Fri, 16 Oct 2026 18:00:00 +0300", server), std::optional<qint64>(0));
        QVERIFY(!ProfileRepository::clockSkewSeconds("", server));
        QVERIFY(!ProfileRepository::clockSkewSeconds("yesterday", server));
    }

    void parsesBase64Subscription()
    {
        QCOMPARE(names(SubscriptionParser::parse(QString::fromLatin1(links.toUtf8().toBase64()))), (QStringList{QStringLiteral("A"), QStringLiteral("B")}));
    }

    void parsesPlainLinkList()
    {
        QCOMPARE(names(SubscriptionParser::parse(links)), (QStringList{QStringLiteral("A"), QStringLiteral("B")}));
    }

    void parsesXrayJsonArray()
    {
        const auto servers = SubscriptionParser::parse(QStringLiteral(R"([{"remarks": "JSON server", "outbounds": [
              {"protocol": "vless", "settings": {"vnext": [{"address": "j.example.com", "port": 8443, "users": []}]}},
              {"protocol": "freedom", "tag": "direct"}
            ]}])"));
        QCOMPARE(servers.size(), 1);
        QVERIFY(servers[0].isJson());
        QCOMPARE(servers[0].name, QStringLiteral("JSON server"));
        QCOMPARE(servers[0].address, QStringLiteral("j.example.com"));
        QCOMPARE(servers[0].port, 8443);
        QVERIFY(servers[0].json.contains(QLatin1String("\"outbounds\"")));
    }

    void readsProviderDescriptionAndTransportOfJsonConfigs()
    {
        const auto servers = SubscriptionParser::parse(QStringLiteral(R"([{"remarks": "🇪🇺 Автовыбор", "meta": {"serverDescription": "Wi-Fi / LTE"},
              "outbounds": [{"tag": "proxy", "protocol": "vless",
                "settings": {"vnext": [{"address": "a.example.com", "port": 443, "users": []}]},
                "streamSettings": {"network": "xhttp", "security": "tls"}}]}])"));
        QCOMPARE(servers.size(), 1);
        QCOMPARE(servers[0].description, QStringLiteral("Wi-Fi / LTE"));
        QCOMPARE(servers[0].transport, QStringLiteral("VLESS / XHTTP / TLS"));
    }

    void readsSubscriptionHeaders()
    {
        const auto meta = SubscriptionParser::parseMeta({
            {QStringLiteral("Subscription-Userinfo"), QStringLiteral("upload=100; download=200; total=1000; expire=1861920000")},
            {QStringLiteral("profile-title"), QStringLiteral("base64:") + QString::fromLatin1(QStringLiteral("Мой VPN").toUtf8().toBase64())},
            {QStringLiteral("profile-update-interval"), QStringLiteral("2")},
            {QStringLiteral("support-url"), QStringLiteral("https://t.me/support")},
            {QStringLiteral("announce"), QStringLiteral("base64:") + QString::fromLatin1(QByteArray("id: 4711").toBase64())},
            {QStringLiteral("subscription-ping-onopen-enabled"), QStringLiteral("1")},
        });
        QCOMPARE(meta.announce, QStringLiteral("id: 4711"));
        QCOMPARE(meta.pingOnOpen, std::optional<bool>(true));
        QCOMPARE(meta.title, std::optional<QString>(QStringLiteral("Мой VPN")));
        QCOMPARE(meta.upload, 100);
        QCOMPARE(meta.download, 200);
        QCOMPARE(meta.total, 1000);
        QCOMPARE(meta.expire, 1861920000);
        QCOMPARE(meta.updateIntervalHours, 2);
        QCOMPARE(meta.supportUrl, QStringLiteral("https://t.me/support"));
    }

    // profiles.json written by the Kotlin apps reads back the same and writes the same shape.
    void storedDataRoundTrip()
    {
        const QByteArray kotlin = "{\"subscriptions\":[{\"id\":\"s1\",\"url\":\"https://x/sub\",\"name\":\"x\",\"updatedAt\":1759300000000,\n"
        "            \"total\":0,\"expire\":1861920000,\"customName\":\"Мой\",\"pinned\":true,\"sendHwid\":false,\"sort\":\"PING\",\"requestTimeoutSeconds\":10,\n"
        "            \"info\":{\"text\":\"hi\",\"color\":\"red\"}}],\n"
        "            \"profiles\":[{\"id\":\"p1\",\"name\":\"🇫🇮 Finland\",\"subscriptionId\":\"s1\",\"outbound\":{\"protocol\":\"VLESS\",\"address\":\"f.example.com\",\n"
        "            \"port\":443,\"credential\":\"uuid\",\"encryption\":\"none\",\"security\":\"reality\",\"publicKey\":\"K\"}},\n"
        "            {\"id\":\"p2\",\"name\":\"JSON\",\"xrayJson\":\"{\\\"outbounds\\\":[]}\",\"address\":\"j.example.com\",\"port\":8443,\"transport\":\"VLESS / TCP\"}],\n"
        "            \"selectedProfileId\":\"p2\"}";
        const auto data = StoredData::fromJson(QJsonDocument::fromJson(kotlin).object());
        QCOMPARE(data.subscriptions.size(), 1);
        const Subscription &s = data.subscriptions[0];
        QCOMPARE(s.title(), QStringLiteral("Мой"));
        QVERIFY(s.pinned);
        QCOMPARE(s.sendHwid, std::optional<bool>(false));
        QCOMPARE(s.sort, std::optional<ServerSort>(ServerSort::Ping));
        QCOMPARE(s.info->color, QStringLiteral("red"));
        QVERIFY(s.autoUpdate);
        QCOMPARE(data.profiles.size(), 2);
        QCOMPARE(data.profiles[0].address, QStringLiteral("f.example.com"));
        QCOMPARE(data.profiles[0].summary(), QStringLiteral("VLESS / TCP / REALITY"));
        QCOMPARE(data.profiles[1].summary(), QStringLiteral("VLESS / TCP | JSON"));
        QCOMPARE(data.selectedProfileId, QStringLiteral("p2"));
        const auto again = StoredData::fromJson(data.toJson());
        QCOMPARE(again.toJson(), data.toJson());
        QCOMPARE(QJsonDocument(again.profiles[0].toJson()).toJson(), QJsonDocument(data.profiles[0].toJson()).toJson());
    }
};

QTEST_GUILESS_MAIN(Subscriptions)
#include "tst_subscriptions.moc"
