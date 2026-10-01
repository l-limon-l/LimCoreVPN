// The core client against the real limcore-core.exe (LIMCORE_CORE_DIR), and, when
// LIMCORE_TEST_SUBSCRIPTION is set, a live run: the subscription is downloaded with the device
// identity from LIMCORE_TEST_HWID / _OS / _OS_VERSION / _MODEL and its servers are delay-tested.
#include "core/AppPaths.h"
#include "core/ConnectionManager.h"
#include "core/CoreClient.h"
#include "core/Pinger.h"
#include "core/ServiceManager.h"
#include "parser/ShareLinkParser.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTemporaryDir>
#include <QTest>
#include <memory>

using namespace limcore;

namespace {

/** A config with only a loopback SOCKS inbound and a direct outbound. */
QString loopbackConfig(int port)
{
    const QJsonObject config{
        {QStringLiteral("log"), QJsonObject{{QStringLiteral("loglevel"), QStringLiteral("warning")}}},
        {QStringLiteral("inbounds"), QJsonArray{QJsonObject{
                                         {QStringLiteral("tag"), QStringLiteral("tun-in")},
                                         {QStringLiteral("listen"), QStringLiteral("127.0.0.1")},
                                         {QStringLiteral("port"), port},
                                         {QStringLiteral("protocol"), QStringLiteral("socks")},
                                         {QStringLiteral("settings"), QJsonObject{{QStringLiteral("udp"), true}}},
                                     }}},
        {QStringLiteral("outbounds"), QJsonArray{QJsonObject{{QStringLiteral("tag"), QStringLiteral("direct")}, {QStringLiteral("protocol"), QStringLiteral("freedom")}}}},
    };
    return QString::fromUtf8(QJsonDocument(config).toJson(QJsonDocument::Compact));
}

int freePort()
{
    QTcpServer server;
    server.listen(QHostAddress::LocalHost);
    return server.serverPort();
}

}  // namespace

class CoreClientTest : public QObject {
    Q_OBJECT

    QTemporaryDir m_appData;

private slots:
    void initTestCase()
    {
        qputenv("APPDATA", QFile::encodeName(m_appData.path()));
        QVERIFY2(QFile::exists(AppPaths::coreExe()), qPrintable(AppPaths::coreExe() + QStringLiteral(" not built")));
    }

    void setupReportsTheXrayVersion()
    {
        CoreClient core;
        QString error = QStringLiteral("pending");
        core.setup(AppPaths::coreDir(), [&](const QString &e) { error = e; });
        QTRY_VERIFY_WITH_TIMEOUT(error != QLatin1String("pending"), 30'000);
        QVERIFY2(error.isEmpty(), qPrintable(error));
        QVERIFY(!core.xrayVersion().isEmpty());
        qInfo() << "Xray" << core.xrayVersion();
    }

    void checkAcceptsGoodConfigsAndExplainsBadOnes()
    {
        CoreClient core;
        QString good = QStringLiteral("pending"), bad = QStringLiteral("pending");
        core.check(loopbackConfig(freePort()), [&](const QString &e) { good = e; });
        core.check(QStringLiteral("{\"outbounds\":[{\"protocol\":\"nonsense\"}]}"), [&](const QString &e) { bad = e; });
        QTRY_VERIFY_WITH_TIMEOUT(good != QLatin1String("pending") && bad != QLatin1String("pending"), 30'000);
        QVERIFY2(good.isEmpty(), qPrintable(good));
        QVERIFY(!bad.isEmpty());
    }

    void startsReportsStatsAndStops()
    {
        CoreClient core;
        const int port = freePort();
        QString error = QStringLiteral("pending");
        core.start(loopbackConfig(port), [&](const QString &e) { error = e; });
        QTRY_VERIFY_WITH_TIMEOUT(error != QLatin1String("pending"), 30'000);
        QVERIFY2(error.isEmpty(), qPrintable(error));

        // The SOCKS inbound accepts connections.
        QTcpSocket socket;
        socket.connectToHost(QHostAddress::LocalHost, quint16(port));
        QVERIFY(socket.waitForConnected(5'000));
        socket.abort();

        std::optional<CoreStats> stats;
        core.stats({QStringLiteral("direct")}, [&](const CoreStats &s, const QString &) { stats = s; });
        QTRY_VERIFY_WITH_TIMEOUT(stats.has_value(), 10'000);
        QVERIFY(stats->running);

        error = QStringLiteral("pending");
        core.stop([&](const QString &e) { error = e; });
        QTRY_VERIFY_WITH_TIMEOUT(error != QLatin1String("pending"), 10'000);
        QVERIFY2(error.isEmpty(), qPrintable(error));
        stats.reset();
        core.stats({}, [&](const CoreStats &s, const QString &) { stats = s; });
        QTRY_VERIFY_WITH_TIMEOUT(stats.has_value(), 10'000);
        QVERIFY(!stats->running);
    }

    void aMissingServiceIsReportedQuickly()
    {
        CoreClient core;
        core.setPipeName(QStringLiteral("limcore-test-no-such-pipe"));
        std::optional<bool> reachable;
        core.pingService(2'000, [&](bool r) { reachable = r; });
        QTRY_VERIFY_WITH_TIMEOUT(reachable.has_value(), 10'000);
        QVERIFY(!*reachable);
    }

    /** Talks to an installed LimCore service, without starting or stopping anything in it. */
    void theInstalledServiceAnswersOverItsPipe()
    {
        if (!ServiceManager::isInstalled()) QSKIP("the LimCore service is not installed");
        CoreClient core;
        std::optional<bool> reachable;
        core.pingService(5'000, [&](bool r) { reachable = r; });
        QTRY_VERIFY_WITH_TIMEOUT(reachable.has_value(), 10'000);
        if (!*reachable) QSKIP("the LimCore service is installed but not running");
        core.useService(true);
        QString error = QStringLiteral("pending");
        core.setup(AppPaths::coreDir(), [&](const QString &e) { error = e; });
        QTRY_VERIFY_WITH_TIMEOUT(error != QLatin1String("pending"), 10'000);
        QVERIFY2(error.isEmpty(), qPrintable(error));
        QVERIFY(!core.xrayVersion().isEmpty());
        // Several requests at once: each gets its own pipe connection.
        int answered = 0;
        QStringList errors;
        for (int i = 0; i < 6; ++i)
            core.check(loopbackConfig(freePort()), [&](const QString &e) {
                ++answered;
                if (!e.isEmpty()) errors << e;
            });
        std::optional<CoreStats> stats;
        core.stats({}, [&](const CoreStats &s, const QString &e) {
            if (e.isEmpty()) stats = s;
            else errors << e;
        });
        QTRY_VERIFY_WITH_TIMEOUT(answered == 6 && (stats || !errors.isEmpty()), 20'000);
        QVERIFY2(errors.isEmpty(), qPrintable(errors.join(QLatin1Char('\n'))));
        qInfo() << "service: Xray" << core.xrayVersion() << "tunnel running:" << stats->running;
    }

    void liveSubscription()
    {
        const QString url = qEnvironmentVariable("LIMCORE_TEST_SUBSCRIPTION");
        if (url.isEmpty()) QSKIP("LIMCORE_TEST_SUBSCRIPTION is not set");
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        settings.set(QStringLiteral("device_hwid"), qEnvironmentVariable("LIMCORE_TEST_HWID"));
        settings.set(QStringLiteral("device_os"), qEnvironmentVariable("LIMCORE_TEST_OS"));
        settings.set(QStringLiteral("device_os_version"), qEnvironmentVariable("LIMCORE_TEST_OS_VERSION"));
        settings.set(QStringLiteral("device_model"), qEnvironmentVariable("LIMCORE_TEST_MODEL"));
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")),
                                     {QStringLiteral("0000000000000000"), QStringLiteral("Windows"), QStringLiteral("11_10.0.26300"), QStringLiteral("PC_x86_64")});
        ConnectionOptions options(settings, repository);
        repository.defaults = [&] { return options.subscriptionDefaults(); };

        QString error = QStringLiteral("pending");
        repository.addSubscription(url, Subscription(), [&](const QString &e) { error = e; });
        QTRY_VERIFY_WITH_TIMEOUT(error != QLatin1String("pending"), 60'000);
        QVERIFY2(error.isEmpty(), qPrintable(error));
        const auto &data = repository.data();
        QCOMPARE(data.subscriptions.size(), 1);
        const Subscription &sub = data.subscriptions.first();
        qInfo().noquote() << "subscription" << sub.title() << "servers" << data.profiles.size() << "used" << (sub.upload + sub.download) << "of" << sub.total
                          << "expire" << sub.expire;
        QVERIFY(!data.profiles.isEmpty());

        // Every server's config must load in the core, and some must answer a delay test.
        CoreClient core;
        Pinger pinger(settings, options, core);
        CoreClient checker;
        TrafficStats traffic(dir.filePath(QStringLiteral("traffic.json")));
        ConnectionManager manager(settings, repository, options, traffic, checker);
        int checked = 0, answered = 0, done = 0;
        QStringList failures;
        for (const Profile &profile : data.profiles) {
            const QString config = manager.buildConfig(profile, TunnelMode{TunnelMode::ProxyOnly});
            checker.check(config, [&, name = profile.name](const QString &e) {
                ++checked;
                if (!e.isEmpty()) failures << name + QStringLiteral(": ") + e;
            });
            pinger.delay(profile, [&, name = profile.name](qint64 ms) {
                ++done;
                if (ms >= 0) ++answered;
                qInfo().noquote() << "  " << name << (ms >= 0 ? QString::number(ms) + QStringLiteral(" ms") : QStringLiteral("failed"));
            });
        }
        QTRY_VERIFY_WITH_TIMEOUT(checked == data.profiles.size() && done == data.profiles.size(), 300'000);
        QVERIFY2(failures.isEmpty(), qPrintable(failures.join(QLatin1Char('\n'))));
        qInfo() << answered << "of" << data.profiles.size() << "servers answered";
        QVERIFY(answered > 0);
    }
};

QTEST_GUILESS_MAIN(CoreClientTest)
#include "tst_coreclient.moc"
