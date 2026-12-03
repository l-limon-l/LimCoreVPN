// The core watchdog (docs/happ-spec/happ-desktop.md A2) against a fake core inbound, and the
// loopback inbound it gets in each connection mode.
#include "core/ConnectionManager.h"
#include "core/CoreWatchdog.h"
#include "data/Settings.h"
#include "parser/ShareLinkParser.h"

#include <QElapsedTimer>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkProxy>
#include <QSignalSpy>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTemporaryDir>
#include <QTest>
#include <QFile>
#include <memory>

using namespace limcore;
namespace X = limcore::XrayConfigBuilder;

namespace {

/** A local inbound that answers the probe, says nothing, or hangs up without a byte. */
class FakeInbound : public QObject {
public:
    enum class Mode { Answer, Silent, HangUp };
    Mode mode = Mode::Answer;
    int connections = 0;

    FakeInbound()
    {
        QVERIFY(m_server.listen(QHostAddress::LocalHost, 0));
        connect(&m_server, &QTcpServer::newConnection, this, [this] {
            while (QTcpSocket *socket = m_server.nextPendingConnection()) {
                ++connections;
                socket->setParent(this);
                connect(socket, &QTcpSocket::readyRead, socket, [this, socket] {
                    socket->readAll();
                    if (mode == Mode::Answer) socket->write("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n");
                    else if (mode == Mode::HangUp) socket->disconnectFromHost();
                });
            }
        });
    }
    int port() const { return m_server.serverPort(); }
    void close() { m_server.close(); }

private:
    QTcpServer m_server;
};

void fast(CoreWatchdog &watchdog)
{
    watchdog.interval = 1000;
    watchdog.retryInterval = 50;
    watchdog.answerTimeout = 150;
}

QJsonObject parse(const QString &json) { return QJsonDocument::fromJson(json.toUtf8()).object(); }

QList<QJsonObject> inbounds(const QString &config)
{
    QList<QJsonObject> r;
    for (const auto &v : parse(config).value(QStringLiteral("inbounds")).toArray()) r << v.toObject();
    return r;
}

}  // namespace

class Watchdog : public QObject {
    Q_OBJECT

private slots:
    void initTestCase()
    {
        static QTemporaryDir appData;
        qputenv("APPDATA", QFile::encodeName(appData.path()));
        qputenv("XDG_DATA_HOME", QFile::encodeName(appData.path()));
    }

    void anAnsweringCoreIsLeftAlone()
    {
        FakeInbound core;
        CoreWatchdog watchdog;
        fast(watchdog);
        watchdog.interval = 100;
        QSignalSpy hung(&watchdog, &CoreWatchdog::hung);
        watchdog.start(core.port());
        QTRY_VERIFY(watchdog.armed());
        QTest::qWait(800);
        QCOMPARE(hung.count(), 0);
        QCOMPARE(watchdog.failures(), 0);
        QVERIFY(core.connections >= 3);
    }

    void aCoreThatStopsAnsweringTripsAfterThreeQuickRetries()
    {
        FakeInbound core;
        CoreWatchdog watchdog;
        fast(watchdog);
        QSignalSpy hung(&watchdog, &CoreWatchdog::hung);
        watchdog.start(core.port());
        QTRY_VERIFY(watchdog.armed());
        core.mode = FakeInbound::Mode::Silent;
        const int before = core.connections;
        QElapsedTimer clock;
        clock.start();
        // The next regular check comes after [interval]; the two after it after [retryInterval] each.
        QTRY_COMPARE_WITH_TIMEOUT(hung.count(), 1, 5000);
        QVERIFY2(clock.elapsed() < 1000 + 3 * 150 + 2 * 50 + 600, qPrintable(QString::number(clock.elapsed())));
        QCOMPARE(hung.first().first().toInt(), core.port());
        QCOMPARE(core.connections - before, 3);
        QVERIFY(!watchdog.active());
    }

    void oneAnswerBetweenFailuresStartsTheCountAgain()
    {
        FakeInbound core;
        CoreWatchdog watchdog;
        fast(watchdog);
        QSignalSpy hung(&watchdog, &CoreWatchdog::hung);
        watchdog.start(core.port());
        QTRY_VERIFY(watchdog.armed());
        core.mode = FakeInbound::Mode::Silent;
        QTRY_COMPARE_WITH_TIMEOUT(watchdog.failures(), 2, 5000);
        core.mode = FakeInbound::Mode::Answer;
        QTRY_COMPARE_WITH_TIMEOUT(watchdog.failures(), 0, 2000);
        QCOMPARE(hung.count(), 0);
    }

    void failuresBeforeTheFirstAnswerDontCount()
    {
        FakeInbound core;
        core.mode = FakeInbound::Mode::Silent;
        CoreWatchdog watchdog;
        fast(watchdog);
        QSignalSpy hung(&watchdog, &CoreWatchdog::hung);
        watchdog.start(core.port());
        QTest::qWait(1200);
        QVERIFY(core.connections >= 3);
        QCOMPARE(hung.count(), 0);
        QVERIFY(!watchdog.armed());
        // Once it answers the watchdog arms.
        core.mode = FakeInbound::Mode::Answer;
        QTRY_VERIFY_WITH_TIMEOUT(watchdog.armed(), 2000);
    }

    void hangingUpWithoutAByteOrRefusingIsAFailure()
    {
        for (const bool refuse : {false, true}) {
            FakeInbound core;
            CoreWatchdog watchdog;
            fast(watchdog);
            QSignalSpy hung(&watchdog, &CoreWatchdog::hung);
            watchdog.start(core.port());
            QTRY_VERIFY(watchdog.armed());
            if (refuse) core.close();
            else core.mode = FakeInbound::Mode::HangUp;
            QTRY_COMPARE_WITH_TIMEOUT(hung.count(), 1, 5000);
        }
    }

    void stopCancelsPendingChecks()
    {
        FakeInbound core;
        CoreWatchdog watchdog;
        fast(watchdog);
        QSignalSpy hung(&watchdog, &CoreWatchdog::hung);
        watchdog.start(core.port());
        QTRY_VERIFY(watchdog.armed());
        core.mode = FakeInbound::Mode::Silent;
        QTRY_COMPARE_WITH_TIMEOUT(watchdog.failures(), 1, 5000);
        watchdog.stop();
        QTest::qWait(1000);
        QCOMPARE(hung.count(), 0);
        QVERIFY(!watchdog.active());
        // No port, no watchdog.
        watchdog.start(0);
        QVERIFY(!watchdog.active());
    }

    void theDebugHangKeyFakesAHungCore()
    {
        FakeInbound core;
        CoreWatchdog watchdog;
        fast(watchdog);
        watchdog.simulateHangAfterMs = 0;
        QSignalSpy hung(&watchdog, &CoreWatchdog::hung);
        watchdog.start(core.port());
        QTRY_COMPARE_WITH_TIMEOUT(hung.count(), 1, 5000);
    }

    void watchPortPicksTheCoresLoopbackInbound()
    {
        const QString tun = QStringLiteral(R"({"inbounds":[{"tag":"tun-in","protocol":"tun","settings":{}}]})");
        QCOMPARE(DesktopConfig::watchPort(tun), 0);
        const QString watched = DesktopConfig::withWatchInbound(tun, 40001, QStringLiteral("u"), QStringLiteral("p"));
        QCOMPARE(DesktopConfig::watchPort(watched), 40001);
        QJsonObject watch;
        for (const auto &in : inbounds(watched))
            if (in.value(QStringLiteral("tag")).toString() == DesktopConfig::WatchTag) watch = in;
        QCOMPARE(watch.value(QStringLiteral("listen")).toString(), QStringLiteral("127.0.0.1"));
        QCOMPARE(watch.value(QStringLiteral("settings")).toObject().value(QStringLiteral("auth")).toString(), QStringLiteral("password"));
        // Only once.
        QCOMPARE(DesktopConfig::withWatchInbound(watched, 40002, QStringLiteral("u"), QStringLiteral("p")), watched);

        // A SOCKS tun-in (system proxy, a TUN provider) is probed itself, no extra inbound.
        const QString socks = QStringLiteral(R"({"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":10808}]})");
        QCOMPARE(DesktopConfig::watchPort(socks), 10808);
        QCOMPARE(DesktopConfig::withWatchInbound(socks, 40001, QStringLiteral("u"), QStringLiteral("p")), socks);
        // A local proxy open to the LAN is reachable on 127.0.0.1 too; one bound to another address is not.
        QCOMPARE(DesktopConfig::watchPort(QStringLiteral(R"({"inbounds":[{"tag":"local-http","protocol":"http","listen":"0.0.0.0","port":10809}]})")), 10809);
        QCOMPARE(DesktopConfig::watchPort(QStringLiteral(R"({"inbounds":[{"tag":"local-http","protocol":"http","listen":"192.168.1.5","port":10809}]})")), 0);
    }

    void aCustomTunConfigurationReplacesPerAppRules()
    {
        // C4: the user's sing-box configuration goes to the core; LimCore's per-app list doesn't.
        DesktopConfig::TunProvider tun;
        tun.provider = QStringLiteral("singbox");
        tun.perAppMode = QStringLiteral("BYPASS");
        tun.perAppApps = {QStringLiteral("game.exe")};
        tun.perAppBlock = {QStringLiteral("bad.exe")};
        tun.custom = QStringLiteral(R"({"inbounds":[{"type":"tun","stack":"gvisor"}]})");
        const QJsonObject options = QJsonDocument::fromJson(DesktopConfig::withTunProvider(QStringLiteral("{}"), tun, false).toUtf8())
                                        .object().value(DesktopConfig::TunProviderKey).toObject();
        QCOMPARE(options.value(QStringLiteral("custom")).toObject().value(QStringLiteral("inbounds")).toArray().first().toObject()
                     .value(QStringLiteral("stack")).toString(), QStringLiteral("gvisor"));
        const QJsonObject perApp = options.value(QStringLiteral("perApp")).toObject();
        QCOMPARE(perApp.value(QStringLiteral("mode")).toString(), QStringLiteral("OFF"));
        QVERIFY(perApp.value(QStringLiteral("apps")).toArray().isEmpty());
        QCOMPARE(perApp.value(QStringLiteral("block")).toArray().first().toString(), QStringLiteral("bad.exe"));
        // tun2proxy has no custom configuration.
        tun.provider = QStringLiteral("tun2proxy");
        QVERIFY(!QJsonDocument::fromJson(DesktopConfig::withTunProvider(QStringLiteral("{}"), tun, false).toUtf8())
                     .object().value(DesktopConfig::TunProviderKey).toObject().contains(QStringLiteral("custom")));
    }

    void theExitIpIsAskedThroughTheCore()
    {
        // B11: the main window's IP lookup goes through the probed inbound, with its account.
        const QString watched = DesktopConfig::withWatchInbound(QStringLiteral(R"({"inbounds":[{"tag":"tun-in","protocol":"tun"}]})"), 40001,
                                                                QStringLiteral("u"), QStringLiteral("p"));
        const auto proxy = DesktopConfig::loopbackProxy(watched);
        QVERIFY(proxy);
        QCOMPARE(proxy->type(), QNetworkProxy::Socks5Proxy);
        QCOMPARE(proxy->port(), quint16(40001));
        QCOMPARE(proxy->user(), QStringLiteral("u"));
        QCOMPARE(proxy->password(), QStringLiteral("p"));
        const auto http = DesktopConfig::loopbackProxy(QStringLiteral(R"({"inbounds":[{"tag":"local-http","protocol":"http","listen":"127.0.0.1","port":10809}]})"));
        QVERIFY(http);
        QCOMPARE(http->type(), QNetworkProxy::HttpProxy);
        QVERIFY(http->user().isEmpty());
        QVERIFY(!DesktopConfig::loopbackProxy(QStringLiteral(R"({"inbounds":[]})")));

        const QVariantMap trace = DesktopConfig::parseExitIp("fl=1\nh=www.cloudflare.com\nip=203.0.113.7\nts=1\nloc=FI\ntls=TLSv1.3\n");
        QCOMPARE(trace.value(QStringLiteral("ip")).toString(), QStringLiteral("203.0.113.7"));
        QCOMPARE(trace.value(QStringLiteral("country")).toString(), QStringLiteral("fi"));
        const QVariantMap plain = DesktopConfig::parseExitIp("2001:db8::5\n");
        QCOMPARE(plain.value(QStringLiteral("ip")).toString(), QStringLiteral("2001:db8::5"));
        QVERIFY(plain.value(QStringLiteral("country")).toString().isEmpty());
        QCOMPARE(DesktopConfig::parseExitIp("ip=1.2.3.4\nloc=XX\n").value(QStringLiteral("country")).toString(), QString());
        QVERIFY(DesktopConfig::parseExitIp("<html>blocked</html>").isEmpty());
    }

    // C10: a version update.json requires to update, or blocks, doesn't connect.
    void aGatedVersionDoesNotConnect()
    {
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{});
        ConnectionOptions options(settings, repository);
        TrafficStats traffic(dir.filePath(QStringLiteral("traffic.json")));
        CoreClient core;
        ConnectionManager manager(settings, repository, options, traffic, core);
        QString gate = QStringLiteral("blocked");
        manager.updateGate = [&gate] { return gate; };
        manager.connectSelected();
        QTRY_COMPARE(manager.error(), ConnectionManager::ErrorVersionBlocked);
        gate = QStringLiteral("required");
        manager.connectSelected();
        QTRY_COMPARE(manager.error(), ConnectionManager::ErrorUpdateRequired);
        QVERIFY(!manager.isUp());
    }

    void everyConnectionModeHasAProbedInbound()
    {
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")),
                                     DeviceIdentity{QStringLiteral("h"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")});
        ConnectionOptions options(settings, repository);
        TrafficStats traffic(dir.filePath(QStringLiteral("traffic.json")));
        CoreClient core;
        ConnectionManager manager(settings, repository, options, traffic, core);
        Profile profile;
        profile.id = QStringLiteral("p1");
        profile.name = QStringLiteral("Finland");
        profile.outbound = ShareLinkParser::parse(QStringLiteral(
            "vless://11111111-2222-3333-4444-555555555555@srv.example.com:443?type=tcp&security=reality&sni=www.example.com&fp=chrome"
            "&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=ab#Finland"))->outbound;
        auto watchInbounds = [](const QString &config) {
            int n = 0;
            for (const auto &in : inbounds(config)) n += in.value(QStringLiteral("tag")).toString() == DesktopConfig::WatchTag;
            return n;
        };
        for (const auto mode : {TunnelMode::Tun, TunnelMode::Mixed, TunnelMode::SystemProxy, TunnelMode::ProxyOnly}) {
            settings.set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{mode}.name());
            const QString config = manager.buildConfig(profile, TunnelMode{mode});
            QVERIFY2(DesktopConfig::watchPort(config) > 0, qPrintable(TunnelMode{mode}.name()));
            // Only Xray TUN without a local proxy needs the extra inbound.
            // The extra inbound only where the config has no loopback inbound of its own (Xray TUN
            // with the local proxy off).
            bool local = false;
            for (const auto &in : inbounds(config)) {
                const QString tag = in.value(QStringLiteral("tag")).toString();
                local = local || tag == X::LocalSocksTag || tag == X::LocalHttpTag || in.value(QStringLiteral("protocol")).toString() != QLatin1String("tun");
            }
            QCOMPARE(watchInbounds(config), local ? 0 : 1);
        }
        // Xray TUN with every local inbound turned off gets the watchdog's own.
        settings.set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{TunnelMode::Tun}.name());
        QString onlyTun = manager.buildConfig(profile, TunnelMode{TunnelMode::Tun});
        // The desktop app always serves a local SOCKS inbound; without it (as in a config
        // that drops it) the watchdog adds its own.
        QJsonObject stripped = parse(onlyTun);
        QJsonArray kept;
        for (const auto &in : inbounds(onlyTun))
            if (in.value(QStringLiteral("protocol")).toString() == QLatin1String("tun")) kept << in;
        stripped.insert(QStringLiteral("inbounds"), kept);
        onlyTun = QString::fromUtf8(QJsonDocument(stripped).toJson(QJsonDocument::Compact));
        QCOMPARE(DesktopConfig::watchPort(onlyTun), 0);
        const QString withWatch = DesktopConfig::withWatchInbound(onlyTun, 40003, QStringLiteral("u"), QStringLiteral("p"));
        QCOMPARE(watchInbounds(withWatch), 1);
        QCOMPARE(DesktopConfig::watchPort(withWatch), 40003);
        // A TUN provider in front: its SOCKS tun-in.
        settings.set(QStringLiteral("desktop_tun_provider"), QStringLiteral("SINGBOX"));
        const QString provider = manager.buildConfig(profile, TunnelMode{TunnelMode::Tun});
        QCOMPARE(watchInbounds(provider), 0);
        for (const auto &in : inbounds(provider))
            if (in.value(QStringLiteral("tag")).toString() == QStringLiteral("tun-in"))
                QCOMPARE(DesktopConfig::watchPort(provider), in.value(QStringLiteral("port")).toInt());
    }
};

QTEST_GUILESS_MAIN(Watchdog)
#include "tst_watchdog.moc"
