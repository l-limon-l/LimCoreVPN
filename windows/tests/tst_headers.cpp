// ProviderHeadersContractTest of the Kotlin apps: docs/provider-headers.json is what the provider
// documentation (site/docs/headers) promises, and every header there must do exactly that here too.
#include "data/ProviderHeaders.h"
#include "data/Settings.h"
#include "parser/SubscriptionParser.h"

#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSet>
#include <QTemporaryDir>
#include <QTest>

using namespace limcore;

namespace {

QJsonObject readJson(const QString &path)
{
    QFile f(path);
    if (!f.open(QIODevice::ReadOnly)) qFatal("can't read %s", qPrintable(path));
    return QJsonDocument::fromJson(f.readAll()).object();
}

const QJsonObject &spec()
{
    static const QJsonObject s = readJson(QStringLiteral(LIMCORE_REPO_DIR "/docs/provider-headers.json"));
    return s;
}

/** Entries for this system: "desktop" ones and those of this OS. */
QList<QJsonObject> entries(const QString &section)
{
#ifdef Q_OS_WIN
    const QString os = QStringLiteral("windows");
#else
    const QString os = QStringLiteral("linux");
#endif
    QList<QJsonObject> result;
    for (const auto &v : spec().value(section).toArray()) {
        const QJsonObject e = v.toObject();
        const QJsonArray platforms = e.value(QLatin1String("platforms")).toArray();
        if (platforms.isEmpty() || platforms.contains(QStringLiteral("desktop")) || platforms.contains(os)) result << e;
    }
    return result;
}

QMap<QString, QString> headersOf(const QJsonObject &e)
{
    QMap<QString, QString> h;
    if (e.contains(QLatin1String("headers"))) {
        const QJsonObject o = e.value(QLatin1String("headers")).toObject();
        for (auto it = o.begin(); it != o.end(); ++it) h.insert(it.key(), it.value().toString());
    } else {
        h.insert(e.value(QLatin1String("header")).toString(), e.value(QLatin1String("value")).toString());
    }
    return h;
}

Subscription base()
{
    const QJsonObject b = spec().value(QLatin1String("base")).toObject();
    Subscription s;
    s.id = b.value(QLatin1String("id")).toString();
    s.url = b.value(QLatin1String("url")).toString();
    s.name = b.value(QLatin1String("name")).toString();
    return s;
}

Subscription applied(const Subscription &s, const QMap<QString, QString> &headers)
{
    return ProviderHeaders::apply(s, SubscriptionParser::parseMeta(headers), 1800000000000);
}

/** A subscription field as the Kotlin JSON has it: absent ones at their defaults. */
QJsonValue field(const Subscription &s, const QString &key, const QJsonValue &expected)
{
    const QJsonObject o = s.toJson();
    if (o.contains(key)) return o.value(key);
    if (expected.isBool()) return key == QLatin1String("autoUpdate") || key == QLatin1String("routingEnabled");
    if (expected.isDouble()) return 0;
    if (expected.isString()) return QString();
    return {};
}

bool same(const QJsonValue &expected, const QJsonValue &actual)
{
    if (expected.isDouble()) return actual.toDouble() == expected.toDouble();
    if (expected.isObject()) {
        const QJsonObject e = expected.toObject();
        for (auto it = e.begin(); it != e.end(); ++it)
            if (!same(it.value(), actual.toObject().value(it.key()))) return false;
        return true;
    }
    return expected == actual;
}

}  // namespace

class Headers : public QObject {
    Q_OBJECT

private slots:
    // Settings are read back only for keys with a default: the folded groups have one.
    void collapsedGroupsSurviveARestart()
    {
        QTemporaryDir dir;
        const QString file = dir.filePath(QStringLiteral("settings.json"));
        {
            Settings settings(file);
            settings.set(QStringLiteral("collapsed_groups"), QStringList{QStringLiteral("manual"), QStringLiteral("sub-1")});
        }
        Settings reread(file);
        QCOMPARE(reread.list(QStringLiteral("collapsed_groups")), (QStringList{QStringLiteral("manual"), QStringLiteral("sub-1")}));
    }

    void subscriptionHeadersDoWhatTheDocumentationSaysEachUpdate()
    {
        for (const QJsonObject &e : entries(QStringLiteral("subscription"))) {
            const QString header = e.value(QLatin1String("header")).toString();
            const Subscription updated = applied(base(), headersOf(e));
            const Subscription later = applied(updated, {});
            const Subscription untouched = applied(base(), {});
            const bool keeps = e.value(QLatin1String("whenAbsent")).toString() == QLatin1String("keeps");
            const QJsonObject expect = e.value(QLatin1String("expect")).toObject();
            for (auto it = expect.begin(); it != expect.end(); ++it) {
                const QJsonValue actual = field(updated, it.key(), it.value());
                QVERIFY2(same(it.value(), actual), qPrintable(header + " → " + it.key() + ": " + QString::fromUtf8(QJsonDocument(QJsonObject{{"v", actual}}).toJson(QJsonDocument::Compact))));
                const QJsonValue after = field(later, it.key(), it.value());
                QVERIFY2(keeps ? same(it.value(), after) : after == field(untouched, it.key(), it.value()), qPrintable(header + " without the header: " + it.key()));
            }
        }
    }

    void appHeadersSetWhatTheDocumentationSays()
    {
        for (const QJsonObject &e : entries(QStringLiteral("app"))) {
            QTemporaryDir dir;
            Settings settings(dir.filePath(QStringLiteral("settings.json")));
            ProviderHeaders::applyAppSettings(settings, SubscriptionParser::parseMeta(headersOf(e)).headers);
            const QJsonObject expect = e.value(QLatin1String("expect")).toObject();
            for (auto it = expect.begin(); it != expect.end(); ++it) {
                const QVariant actual = settings.value(it.key());
                const QString what = e.value(QLatin1String("header")).toString() + " → " + it.key() + ": " + actual.toString();
                if (it.value().isArray()) {
                    QSet<QString> want;
                    for (const auto &v : it.value().toArray()) want << v.toString();
                    const QStringList got = actual.toStringList();
                    QVERIFY2(QSet<QString>(got.begin(), got.end()) == want, qPrintable(what));
                } else if (it.value().isBool()) {
                    QVERIFY2(actual.toBool() == it.value().toBool(), qPrintable(what));
                } else if (it.value().isDouble()) {
                    QVERIFY2(actual.toInt() == it.value().toInt(), qPrintable(what));
                } else {
                    QVERIFY2(actual.toString() == it.value().toString(), qPrintable(what));
                }
            }
        }
    }

    // B12: the SOCKS5 and HTTP inbounds never get one port from the provider.
    void inboundPortsNeverCollide()
    {
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        const int http = settings.number(QStringLiteral("local_http_port"));
        const int socks = settings.number(QStringLiteral("local_socks_port"));
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("inbound-socks-port"), QString::number(http)}});
        QCOMPARE(settings.number(QStringLiteral("local_socks_port")), socks);
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("inbound-socks-port"), QStringLiteral("30000")}, {QStringLiteral("inbound-http-port"), QStringLiteral("30000")}});
        QCOMPARE(settings.number(QStringLiteral("local_socks_port")), socks);
        QCOMPARE(settings.number(QStringLiteral("local_http_port")), 30000);
        ProviderHeaders::applyAppSettings(settings, {{QStringLiteral("inbound-socks-port"), QStringLiteral("70000")}});
        QCOMPARE(settings.number(QStringLiteral("local_socks_port")), socks);
    }

    void pingMethodBelongsToTheUser()
    {
        QTemporaryDir dir;
        const auto path = dir.filePath(QStringLiteral("settings.json"));
        QFile legacy(path);
        QVERIFY(legacy.open(QIODevice::WriteOnly));
        legacy.write(R"({"ping_type":"TCP"})");
        legacy.close();
        const auto key = QStringLiteral("ping_type_user");
        Settings settings(path);
        QCOMPARE(settings.text(key), QStringLiteral("PROXY_GET"));
        for (const char *choice : {"PROXY_GET", "PROXY_HEAD", "TCP", "ICMP"}) {
            settings.set(key, QString::fromLatin1(choice));
            Settings reopened(path);
            for (const char *provider : {"tcp", "proxy-head", "icmp", "proxy"}) {
                ProviderHeaders::applyAppSettings(reopened, {{QStringLiteral("ping-type"), QString::fromLatin1(provider)}});
                QCOMPARE(reopened.text(key), QString::fromLatin1(choice));
            }
            QCOMPARE(Settings(path).text(key), QString::fromLatin1(choice));
        }
    }

    void unsupportedHeadersChangeNothing()
    {
        for (const auto &v : spec().value(QLatin1String("unsupported")).toArray()) {
            const QJsonObject e = v.toObject();
            const QString header = e.value(QLatin1String("header")).toString();
            QCOMPARE(applied(base(), headersOf(e)).toJson(), applied(base(), {}).toJson());
            QTemporaryDir dir;
            Settings settings(dir.filePath(QStringLiteral("settings.json")));
            auto snapshot = [&settings] {
                QVariantHash all;
                for (const QString &key : settings.keys()) all.insert(key, settings.value(key));
                return all;
            };
            const QVariantHash before = snapshot();
            ProviderHeaders::applyAppSettings(settings, SubscriptionParser::parseMeta(headersOf(e)).headers);
            QVERIFY2(snapshot() == before, qPrintable(header));
        }
    }

    void hideHeadersGiveWayToTheUsersSwitches()
    {
        const QMap<QString, QString> headers{{QStringLiteral("hide-settings"), QStringLiteral("1")}, {QStringLiteral("hide-url"), QStringLiteral("1")}};
        Subscription mine = applied(base(), headers);
        QVERIFY(mine.hideSettings);
        QVERIFY(mine.encrypted);
        // Turned off in «Edit»: later updates with the same headers leave them off, also after a save.
        mine.hideSettings = mine.encrypted = false;
        mine.hideSettingsByUser = mine.encryptedByUser = false;
        const Subscription updated = applied(Subscription::fromJson(mine.toJson()), headers);
        QVERIFY(!updated.hideSettings);
        QVERIFY(!updated.encrypted);
    }

    void bodyLinesCountAsHeadersAndRealHeadersWin()
    {
        const QString body = QStringLiteral("#profile-title: base64:") + QString::fromLatin1(QStringLiteral("Из тела").toUtf8().toBase64())
                             + QStringLiteral("\n#ping-color: availability\n#announce: body\nvless://id@a.example.com:443?security=tls#A\n");
        const auto params = SubscriptionParser::bodyParams(body);
        QCOMPARE(params.value(QStringLiteral("ping-color")), QStringLiteral("availability"));
        QCOMPARE(SubscriptionParser::bodyParams(QString::fromLatin1(body.toUtf8().toBase64())), params);
        auto merged = params;
        merged.insert(QStringLiteral("announce"), QStringLiteral("header"));
        const SubscriptionMeta meta = SubscriptionParser::parseMeta(merged);
        QCOMPARE(meta.title, std::optional<QString>(QStringLiteral("Из тела")));
        QCOMPARE(meta.pingColor, std::optional<QString>(QStringLiteral("AVAILABILITY")));
        QCOMPARE(meta.announce, QStringLiteral("header"));
        QVERIFY(SubscriptionParser::bodyParams(QStringLiteral("{\"outbounds\": []}")).isEmpty());
    }

    void theDocumentationNamesEveryHeader()
    {
        QStringList names;
        for (const char *section : {"subscription", "app", "unsupported", "elsewhere"})
            for (const auto &v : spec().value(QLatin1String(section)).toArray()) {
                const QJsonObject e = v.toObject();
                names << e.value(QLatin1String("header")).toString() << e.value(QLatin1String("headers")).toObject().keys();
            }
        for (const char *page : {"/site/docs/headers/index.html", "/site/docs/headers/en/index.html"}) {
            QFile f(QStringLiteral(LIMCORE_REPO_DIR) + QLatin1String(page));
            // The site's pages live only on the owner's disk, not in the public repository.
            if (!f.exists()) QSKIP("site/docs/headers is not in this checkout");
            QVERIFY(f.open(QIODevice::ReadOnly));
            const QString text = QString::fromUtf8(f.readAll());
            for (const QString &name : names) QVERIFY2(text.contains("<code>" + name + "</code>"), qPrintable(QString::fromLatin1(page) + " doesn't name " + name));
        }
    }
};

QTEST_GUILESS_MAIN(Headers)
#include "tst_headers.moc"
