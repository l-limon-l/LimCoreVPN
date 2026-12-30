// The core client against the real limcore-core.exe (LIMCORE_CORE_DIR), and, when
// LIMCORE_TEST_SUBSCRIPTION is set, a live run: the subscription is downloaded with the device
// identity from LIMCORE_TEST_HWID / _OS / _OS_VERSION / _MODEL and its servers are delay-tested.
#include "core/AppPaths.h"
#include "core/ConnectionManager.h"
#include "core/CoreClient.h"
#include "core/GeoData.h"
#include "core/RoutingManager.h"
#include "core/Pinger.h"
#include "core/ServiceManager.h"
#include "system/SystemProxy.h"
#include "system/WindowsSystem.h"
#include "parser/ShareLinkParser.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QRegularExpression>
#include <QScopeGuard>
#include <QSignalSpy>
#include <QTcpServer>
#include <QTcpSocket>
#include <QNetworkAccessManager>
#include <QHostInfo>
#include <QNetworkInterface>
#include <QNetworkProxy>
#include <QNetworkReply>
#include <QTemporaryDir>
#include <QTest>
#include <algorithm>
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

// No provider, external URL, DNS override or system proxy is needed. The
// native child must actually reach the listener and deliver an HTTP request.
class LocalResponder : public QTcpServer {
public:
    QList<QByteArray> methods;
    QByteArray response = "HTTP/1.1 204 No Content\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
    int connections = 0;
    LocalResponder()
    {
        connect(this, &QTcpServer::newConnection, this, [this] {
            while (auto *socket = nextPendingConnection()) {
                ++connections;
                connect(socket, &QTcpSocket::disconnected, socket, &QObject::deleteLater);
                connect(socket, &QTcpSocket::readyRead, this, [this, socket] {
                    if (!socket->peek(8192).contains("\r\n\r\n")) return;
                    methods << socket->readAll().split(' ').first();
                    socket->write(response);
                    socket->disconnectFromHost();
                });
            }
        });
    }
    QString url() const { return QStringLiteral("http://127.0.0.1:%1/test").arg(serverPort()); }
};

}  // namespace

class CoreClientTest : public QObject {
    Q_OBJECT

    QTemporaryDir m_appData;

    void exerciseSession(bool desktop)
    {
        QTemporaryDir dir;
        QVERIFY(dir.isValid());
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        const int socks = freePort();
        int http = freePort();
        if (http == socks) http = freePort();
        QVERIFY(http && socks && socks != http);
        const auto mode = desktop ? QStringLiteral("SYSTEM_PROXY") : QStringLiteral("PROXY_ONLY");
        settings.set(QStringLiteral("desktop_tunnel_mode"), mode);
        settings.set(QStringLiteral("local_socks_port"), socks);
        settings.set(QStringLiteral("local_http_port"), http);
        settings.set(QStringLiteral("local_http"), true);
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), {});
        int added = -1;
        repository.import(QStringLiteral(R"({"remarks":"Local test","outbounds":[{"protocol":"freedom","tag":"direct"}]})"),
                          [&](int count, const QString &) { added = count; });
        QTRY_COMPARE_WITH_TIMEOUT(added, 1, 2000);
        QVERIFY(repository.selectedProfile());
        ConnectionOptions options(settings, repository);
        TrafficStats traffic(dir.filePath(QStringLiteral("traffic.json")));
        CoreClient core;
        ConnectionManager session(settings, repository, options, traffic, core);
        using State = ConnectionManager::State;
        int ticks = 0;
        QTimer timer;
        connect(&timer, &QTimer::timeout, &session, [&] { ++ticks; });
        timer.start(10);
        session.connectSelected();
        QTRY_VERIFY_WITH_TIMEOUT(session.state() == State::Connected || !session.error().isEmpty(), 30000);
        QVERIFY2(session.state() == State::Connected, qPrintable(session.error()));
        QCOMPARE(SystemProxy::hasStaleBackup(), desktop);
        QCOMPARE(session.modeName(), mode);

        LocalResponder responder;
        QVERIFY(responder.listen(QHostAddress::LocalHost));
        QTcpSocket socket;
        socket.setProxy(QNetworkProxy::NoProxy);
        socket.connectToHost(QHostAddress::LocalHost, quint16(http));
        QTRY_COMPARE_WITH_TIMEOUT(socket.state(), QAbstractSocket::ConnectedState, 5000);
        socket.write("GET " + responder.url().toLatin1() + " HTTP/1.1\r\nHost: 127.0.0.1:" + QByteArray::number(responder.serverPort()) +
                     "\r\nConnection: close\r\n\r\n");
        QTRY_VERIFY_WITH_TIMEOUT(socket.canReadLine(), 5000);
        QVERIFY(socket.readLine().contains(" 204 "));
        QCOMPARE(responder.methods, (QList<QByteArray>{"GET"}));
        socket.abort();

        // A failed replacement must also stop the previously running core.
        settings.set(QStringLiteral("local_http_port"), socks);
        session.connectSelected();
        QTRY_COMPARE_WITH_TIMEOUT(session.state(), State::Disconnected, 20000);
        QVERIFY(!session.error().isEmpty());
        QVERIFY(!SystemProxy::hasStaleBackup());
        QVERIFY(!settings.flag(QStringLiteral("was_connected")));
        std::optional<CoreStats> stats;
        core.stats({}, [&](const CoreStats &result, const QString &) { stats = result; });
        QTRY_VERIFY_WITH_TIMEOUT(stats.has_value(), 5000);
        QVERIFY(!stats->running);
        // A very short session can close before the first one-second tick.
        const auto counted = TrafficStats::summarize(traffic.days()).total;
        QVERIFY(counted.upload > 0);
        QVERIFY(counted.download > 0);
        QCOMPARE(TrafficStats(dir.filePath(QStringLiteral("traffic.json"))).days(), traffic.days());

        settings.set(QStringLiteral("local_http_port"), http);
        session.connectSelected();
        session.disconnectNow();
        QTRY_COMPARE_WITH_TIMEOUT(session.state(), State::Disconnected, 30000);
        QVERIFY2(session.error().isEmpty(), qPrintable(session.error()));
        QVERIFY(!SystemProxy::hasStaleBackup());
        QVERIFY(!settings.flag(QStringLiteral("was_connected")));
        std::optional<bool> reset;
        session.resetTunnel([&](bool ok) { reset = ok; });
        QTRY_VERIFY_WITH_TIMEOUT(reset.has_value(), 10000);
        QVERIFY(*reset);
        QCOMPARE(TrafficStats::summarize(traffic.days()).total, counted);
        QVERIFY(ticks > 0);
        session.shutdown();
    }

private slots:
    void localIcmpFormats()
    {
        QCOMPARE(Pinger::echoTime("time=12.8 ms ttl=55"), qint64(13));
        QCOMPARE(Pinger::echoTime("time=0,231 ms"), qint64(1));
        QCOMPARE(Pinger::echoTime("time<1ms TTL=128"), qint64(1));
        QCOMPARE(Pinger::echoTime("time=42\xAC\xE1 TTL=98"), qint64(42));
        QCOMPARE(Pinger::echoTime(QStringLiteral("время=19 мс").toUtf8()), qint64(19));
        QCOMPARE(Pinger::echoTime("no route, sent=1 received=0"), Pinger::Failed);
    }

    void initTestCase()
    {
        qputenv("APPDATA", QFile::encodeName(m_appData.path()));
        if (qEnvironmentVariableIsSet("LIMCORE_TEST_KEEP")) {
            m_appData.setAutoRemove(false);
            qInfo().noquote() << "data kept in" << m_appData.path();
        }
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

    void perAppMergedConfigPassesNativeCheck()
    {
        CoreClient core;
        const auto secondary = QStringLiteral(R"({
            "outbounds":[{"tag":"proxy","protocol":"socks","settings":{"servers":[{"address":"127.0.0.1","port":10809}]}}],
            "routing":{"balancers":[{"tag":"pool","selector":["proxy"],"strategy":{"type":"random"}}]}
        })");
        const auto merged = DesktopConfig::withAppServer(loopbackConfig(freePort()), secondary,
                                                         {QStringLiteral("browser.exe")}, 1);
        QVERIFY(merged.contains(QStringLiteral("app-1-pool")));
        QString result = QStringLiteral("pending");
        core.check(merged, [&](const QString &error) { result = error; });
        QTRY_VERIFY_WITH_TIMEOUT(result != QLatin1String("pending"), 30000);
        QVERIFY2(result.isEmpty(), qPrintable(result));
    }

    void serverPingsGoThroughTheCore()
    {
        // happ-desktop.md B9: TCP and ICMP pings are the core's, past a running tunnel.
        QTcpServer listener;
        QVERIFY(listener.listen(QHostAddress::LocalHost));
        CoreClient core;
        qint64 tcp = -2, closed = -2, icmp = -2;
        QString tcpError, icmpError;
        core.serverPing(false, QStringLiteral("127.0.0.1"), listener.serverPort(), 3'000, [&](qint64 ms, const QString &e) { tcp = ms; tcpError = e; });
        QTRY_VERIFY_WITH_TIMEOUT(tcp != -2, 30'000);
        if (CoreClient::isUnknownMethod(tcpError)) QSKIP("the installed service is older than this core");
        QVERIFY2(tcp >= 1, qPrintable(tcpError));
        core.serverPing(false, QStringLiteral("127.0.0.1"), freePort(), 3'000, [&](qint64 ms, const QString &) { closed = ms; });
        QTRY_VERIFY_WITH_TIMEOUT(closed != -2, 30'000);
        QCOMPARE(closed, qint64(-1));
        core.serverPing(true, QStringLiteral("127.0.0.1"), 0, 3'000, [&](qint64 ms, const QString &e) { icmp = ms; icmpError = e; });
        QTRY_VERIFY_WITH_TIMEOUT(icmp != -2, 30'000);
        if (icmpError.contains(QLatin1String("permitted")) || icmpError.contains(QLatin1String("permission")))
            QSKIP("no ICMP sockets for this user (net.ipv4.ping_group_range)");
        QVERIFY2(icmp >= 1, qPrintable(icmpError));
    }

    void geoPairsStayCoherentAcrossFailureRestartAndReplacement()
    {
        LocalResponder a, b, c, site;
        for (auto *server : {&a, &b, &c, &site}) QVERIFY(server->listen(QHostAddress::LocalHost));
        auto send = [](LocalResponder &server, const QByteArray &body) {
            server.response = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: "
                              + QByteArray::number(body.size()) + "\r\n\r\n" + body;
        };
        send(a, GeoData::make({QStringLiteral("IP-A")}));
        send(b, GeoData::make({QStringLiteral("IP-B")}));
        send(c, GeoData::make({QStringLiteral("IP-C")}));
        send(site, GeoData::make({QStringLiteral("SITE-A")}));
        const QString owner = RoutingStore::ServerList, name = QStringLiteral("Local");
        const auto revision = [&](LocalResponder &server) {
            RoutingImport payload;
            payload.profile = RoutingProfile::create(name);
            payload.profile->geoipUrl = server.url();
            payload.profile->geositeUrl = site.url();
            return payload;
        };
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{});
        CoreClient core;
        QVERIFY(!core.viaService());
        const auto path = dir.filePath(QStringLiteral("routing.json"));
        RoutingManager manager(path, settings, repository, core);
        auto shutdown = qScopeGuard([&] { core.shutdown(); });
        manager.load();
        const auto provider = RoutingManager::Source::Provider;
        QVERIFY(manager.import(revision(a), owner, provider, false).added);
        const auto id = manager.entry(owner, name)->profile.id;
        const auto tags = [&](const RoutingManager &m, const QString &file) {
            return GeoData::readFile(m.geoDir(id) + QLatin1Char('/') + file).value_or(QStringList{});
        };
        const auto ip = QStringLiteral("geoip.dat"), sites = QStringLiteral("geosite.dat");
        QTRY_VERIFY_WITH_TIMEOUT(!manager.downloading(id), 10000);
        QCOMPARE(tags(manager, ip), QStringList{QStringLiteral("IP-A")});
        QCOMPARE(tags(manager, sites), QStringList{QStringLiteral("SITE-A")});

        // A valid first response followed by damaged data must never overwrite the working pair.
        send(site, QByteArray("bad"));
        QVERIFY(manager.import(revision(b), owner, provider, true).updated);
        QTRY_VERIFY_WITH_TIMEOUT(!manager.downloading(id), 10000);
        QVERIFY(manager.entry(owner, name)->geoError);
        QCOMPARE(manager.entry(owner, name)->profile.geoipUrl, a.url());
        QCOMPARE(tags(manager, ip), QStringList{QStringLiteral("IP-A")});
        QCOMPARE(tags(manager, sites), QStringList{QStringLiteral("SITE-A")});
        RoutingManager reloaded(path, settings, repository, core);
        reloaded.load();
        QCOMPARE(tags(reloaded, ip), QStringList{QStringLiteral("IP-A")});

        // C arrives before the event loop can dispatch B's result.
        send(site, GeoData::make({QStringLiteral("SITE-C")}));
        manager.download(owner, name);
        QVERIFY(manager.import(revision(c), owner, provider, true).updated);
        QTRY_VERIFY_WITH_TIMEOUT(!manager.downloading(id), 10000);
        QCOMPARE(c.methods, QList<QByteArray>{"GET"});
        QCOMPARE(manager.entry(owner, name)->profile.geoipUrl, c.url());
        QCOMPARE(tags(manager, ip), QStringList{QStringLiteral("IP-C")});
        QCOMPARE(tags(manager, sites), QStringList{QStringLiteral("SITE-C")});
        QVERIFY(!manager.entry(owner, name)->geoError);
        QVERIFY(!manager.entry(owner, name)->pending);
        reloaded.load();
        QCOMPARE(tags(reloaded, ip), QStringList{QStringLiteral("IP-C")});
        for (const auto *invalid : {"http://", "https:///data", "https://geo.invalid:70000", "http://space here/file"}) {
            QVERIFY(!manager.setField(owner, name, QStringLiteral("geoipUrl"), QLatin1String(invalid)).isEmpty());
            auto broken = revision(c);
            broken.profile->geositeUrl = QLatin1String(invalid);
            QVERIFY(!manager.import(broken, owner, provider, true).error.isEmpty());
            QVERIFY(!manager.downloading(id));
        }

        // Force QSaveFile to fail in this scratch directory. Keep both active files and rules.
        const auto saved = path + QStringLiteral(".saved");
        QVERIFY(QFile::rename(path, saved));
        QVERIFY(QDir().mkdir(path));
        QVERIFY(manager.import(revision(a), owner, provider, true).updated);
        QTRY_VERIFY_WITH_TIMEOUT(!manager.downloading(id), 10000);
        QVERIFY(manager.entry(owner, name)->geoError);
        QCOMPARE(manager.entry(owner, name)->profile.geoipUrl, c.url());
        QCOMPARE(tags(manager, ip), QStringList{QStringLiteral("IP-C")});
        QVERIFY(QDir().rmdir(path));
        QVERIFY(QFile::rename(saved, path));
        reloaded.load();
        QCOMPARE(tags(reloaded, ip), QStringList{QStringLiteral("IP-C")});

        manager.download(owner, name);
        manager.remove(owner, name);
        QTRY_VERIFY_WITH_TIMEOUT(!manager.downloading(id), 10000);
        QVERIFY(!manager.entry(owner, name));
        QVERIFY(!manager.filesComplete(id));
    }

    void subscriptionDownloadConfigCheckAndDelayStayOnLoopback()
    {
        LocalResponder provider, target;
        QVERIFY(provider.listen(QHostAddress::LocalHost));
        QVERIFY(target.listen(QHostAddress::LocalHost));
        QJsonArray batch;
        for (int i = 0; i < 16; ++i) {
            batch << QJsonObject{
                {QStringLiteral("remarks"), QStringLiteral("Local %1").arg(i)},
                {QStringLiteral("outbounds"), QJsonArray{QJsonObject{
                    {QStringLiteral("tag"), QStringLiteral("direct")},
                    {QStringLiteral("protocol"), QStringLiteral("freedom")}}}},
            };
        }
        const auto body = QJsonDocument(batch).toJson(QJsonDocument::Compact).toBase64();
        provider.response = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: text/plain\r\n"
                            "Profile-Title: Local test\r\nPing-Type: proxy-head\r\nProxy-Ping-Mode: default\r\n"
                            "Check-Url-Via-Proxy: " + target.url().toUtf8() + "\r\nContent-Length: "
                            + QByteArray::number(body.size()) + "\r\n\r\n" + body;
        QTemporaryDir dir;
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), {});
        ConnectionOptions options(settings, repository);
        repository.onProviderHeaders = [&](const Subscription &sub, const SubscriptionMeta &meta, bool first) {
            options.applyProviderHeaders(sub, meta, first);
        };
        QString error = QStringLiteral("pending");
        repository.addSubscription(provider.url(), Subscription(), [&](const QString &e) { error = e; });
        QTRY_VERIFY_WITH_TIMEOUT(error != QLatin1String("pending"), 10000);
        QVERIFY2(error.isEmpty(), qPrintable(error));
        QCOMPARE(repository.data().profiles.size(), batch.size());
        QCOMPARE(provider.methods, QList<QByteArray>{"GET"});
        QCOMPARE(settings.text(QStringLiteral("ping_type_user")), QStringLiteral("PROXY_GET"));
        QCOMPARE(settings.text(QStringLiteral("ping_mode")), QStringLiteral("SINGLE"));
        QCOMPARE(settings.text(QStringLiteral("ping_url")), target.url());

        CoreClient checker, core;
        Pinger pinger(settings, options, core);
        TrafficStats traffic(dir.filePath(QStringLiteral("traffic.json")));
        ConnectionManager manager(settings, repository, options, traffic, checker);
        int checked = 0, answered = 0, done = 0;
        QStringList errors;
        for (const auto &profile : repository.data().profiles) {
            checker.check(manager.buildConfig(profile, TunnelMode{TunnelMode::ProxyOnly}), [&](const QString &e) {
                ++checked;
                if (!e.isEmpty()) errors << e;
            });
            pinger.delay(profile, [&](qint64 ms) {
                ++done;
                if (ms >= 0) ++answered;
            });
        }
        QTRY_VERIFY_WITH_TIMEOUT(checked == batch.size() && done == batch.size(), 30000);
        QVERIFY2(errors.isEmpty(), qPrintable(errors.join(QLatin1Char('\n'))));
        QCOMPARE(answered, batch.size());
        QCOMPARE(target.methods.size(), batch.size());
        for (const auto &method : std::as_const(target.methods)) QCOMPARE(method, QByteArray("GET"));
    }

    void nativeDelayQueueCancelsSelectively()
    {
        LocalResponder responder;
        QVERIFY(responder.listen(QHostAddress::LocalHost));
        QTemporaryDir temp;
        Settings settings(temp.filePath(QStringLiteral("settings.json")));
        settings.set(QStringLiteral("ping_type_user"), QStringLiteral("PROXY_HEAD"));
        settings.set(QStringLiteral("ping_mode"), QStringLiteral("SINGLE"));
        settings.set(QStringLiteral("ping_url"), responder.url());
        settings.set(QStringLiteral("ping_concurrency"), 1);
        ProfileRepository repository(temp.filePath(QStringLiteral("profiles.json")), {});
        ConnectionOptions options(settings, repository);
        QStringList finished;
        QList<qint64> times;
        CoreClient core;
        Pinger pinger(settings, options, core);
        Profile profile;
        profile.xrayJson = loopbackConfig(freePort());
        for (const auto &name : {QStringLiteral("first"), QStringLiteral("cancelled"), QStringLiteral("last")}) {
            profile.id = name;
            pinger.delay(profile, [&, name](qint64 ms) { finished << name; times << ms; });
        }
        pinger.cancelQueued({QStringLiteral("cancelled")});
        pinger.probe(profile, [&](qint64 ms) { finished << QStringLiteral("health"); times << ms; });
        QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 3, 30000);
        QCOMPARE(finished, (QStringList{QStringLiteral("first"), QStringLiteral("health"), QStringLiteral("last")}));
        QCOMPARE(responder.methods, (QList<QByteArray>{"HEAD", "GET", "HEAD"}));
        for (const auto time : times) QVERIFY(time > 0);
    }

    void nativeBulkDelayOnLoopback()
    {
        LocalResponder responder;
        QVERIFY(responder.listen(QHostAddress::LocalHost));
        QTemporaryDir temp;
        Settings settings(temp.filePath(QStringLiteral("settings.json")));
        settings.set(QStringLiteral("ping_type_user"), QStringLiteral("TCP"));
        settings.set(QStringLiteral("ping_concurrency"), 10);
        ProfileRepository repository(temp.filePath(QStringLiteral("profiles.json")), {});
        ConnectionOptions options(settings, repository);
        int answered = 0, finished = 0;
        CoreClient core;
        Pinger pinger(settings, options, core);
        const int count = qEnvironmentVariableIsSet("LIMCORE_TEST_LOCAL_PINGS") ? 3000 : 30;
        Profile profile;
        profile.outbound.emplace();
        profile.outbound->address = QStringLiteral("127.0.0.1");
        profile.outbound->port = responder.serverPort();
        QElapsedTimer clock;
        clock.start();
        qint64 elapsed = -1;
        for (int i = 0; i < count; ++i) {
            profile.id = QString::number(i);
            pinger.delay(profile, [&](qint64 ms) {
                answered += ms > 0;
                if (++finished == count) elapsed = clock.elapsed();
            });
        }
        QTRY_COMPARE_WITH_TIMEOUT(finished, count, 90000);
        QTRY_COMPARE_WITH_TIMEOUT(responder.connections, count, 3000);
        QCOMPARE(answered, count);
        qInfo() << "loopback TCP:" << answered << "complete in" << elapsed << "ms";
    }

    void startsReportsStatsAndStops()
    {
        CoreClient core;
        const int port = freePort();
        QString error = QStringLiteral("pending");
        core.start(loopbackConfig(port), [&](const QString &e) { error = e; });
        QTRY_VERIFY_WITH_TIMEOUT(error != QLatin1String("pending"), 30'000);
        QVERIFY2(error.isEmpty(), qPrintable(error));

        // Send a real local request through the child process, without
        // changing system proxy preferences or installing a tunnel.
        LocalResponder responder;
        QVERIFY(responder.listen(QHostAddress::LocalHost));
        QTcpSocket socket;
        socket.setProxy(QNetworkProxy(QNetworkProxy::Socks5Proxy, QStringLiteral("127.0.0.1"), quint16(port)));
        socket.connectToHost(QHostAddress::LocalHost, responder.serverPort());
        QTRY_COMPARE_WITH_TIMEOUT(socket.state(), QAbstractSocket::ConnectedState, 5000);
        socket.write("GET /test HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
        QTRY_VERIFY_WITH_TIMEOUT(socket.canReadLine(), 5000);
        QVERIFY(socket.readLine().startsWith("HTTP/1.1 204"));
        QCOMPARE(responder.methods, (QList<QByteArray>{"GET"}));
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

        QTcpSocket stopped;
        stopped.setProxy(socket.proxy());
        QSignalSpy failure(&stopped, &QAbstractSocket::errorOccurred);
        stopped.connectToHost(QHostAddress::LocalHost, responder.serverPort());
        QTRY_VERIFY_WITH_TIMEOUT(!failure.isEmpty() || stopped.state() == QAbstractSocket::ConnectedState, 5000);
        QVERIFY2(!failure.isEmpty(), "request bypassed the stopped proxy");
        QCOMPARE(responder.connections, 1);
    }

    void restartsAndResetsLoopbackSession() { exerciseSession(false); }

#ifdef Q_OS_LINUX
    void isolatedDesktopProxySession()
    {
        const auto tools = qgetenv("LIMCORE_TEST_PROXY_TOOLS");
        if (tools.isEmpty()) QSKIP("optional isolated KDE/GNOME tools not configured");
        QVERIFY(QDir::isAbsolutePath(QString::fromUtf8(tools)));
        QTemporaryDir home;
        QVERIFY(home.isValid());
        QMap<QByteArray, QByteArray> saved;
        auto replace = [&](const QByteArray &key, const QByteArray &value) {
            saved.insert(key, qgetenv(key.constData()));
            qputenv(key.constData(), value);
        };
        auto restore = qScopeGuard([&] {
            for (auto it = saved.cbegin(); it != saved.cend(); ++it) {
                if (it.value().isNull()) qunsetenv(it.key().constData());
                else qputenv(it.key().constData(), it.value());
            }
        });
        replace("HOME", home.path().toUtf8());
        replace("XDG_CONFIG_HOME", home.path().toUtf8());
        replace("XDG_CONFIG_DIRS", home.path().toUtf8());
        replace("GSETTINGS_BACKEND", "keyfile");
        replace("DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent");
        replace("PATH", tools);
        exerciseSession(true);
    }
#endif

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

    /**
     * A real connection through the fastest server (LIMCORE_TEST_CONNECT=1): system proxy mode
     * with a child process, then TUN through the installed service. Changes this machine's proxy
     * settings and routes while it runs, and checks they are back afterwards.
     */
    void liveConnection()
    {
        const QString url = qEnvironmentVariable("LIMCORE_TEST_SUBSCRIPTION");
        if (url.isEmpty() || qEnvironmentVariable("LIMCORE_TEST_CONNECT") != QLatin1String("1"))
            QSKIP("LIMCORE_TEST_SUBSCRIPTION and LIMCORE_TEST_CONNECT=1 are not set");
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

        CoreClient core;
        // The fastest server.
        {
            Pinger pinger(settings, options, core);
            QString best;
            qint64 bestMs = -1;
            int done = 0;
            const auto profiles = repository.data().profiles;
            // A single server rather than a balancer, so its exit IP is known to be its own.
            for (const Profile &p : profiles)
                if (!p.isBalancer()) pinger.delay(p, [&, id = p.id](qint64 ms) {
                    ++done;
                    if (ms >= 0 && (bestMs < 0 || ms < bestMs)) {
                        bestMs = ms;
                        best = id;
                    }
                });
            const auto single = std::count_if(profiles.begin(), profiles.end(), [](const Profile &p) { return !p.isBalancer(); });
            QTRY_VERIFY_WITH_TIMEOUT(done == single, 120'000);
            QVERIFY(!best.isEmpty());
            repository.select(best);
            qInfo().noquote() << "server:" << repository.selectedProfile()->name << bestMs << "ms";
        }

        // A new manager each time: a kept-alive connection from before the tunnel would keep its old route.
        auto fetchIp = [&](const QNetworkProxy &proxy) {
            QNetworkAccessManager network;
            network.setProxy(proxy);
            QNetworkRequest request(QUrl(QStringLiteral("https://ipv4.icanhazip.com")));
            request.setTransferTimeout(15'000);
            QNetworkReply *reply = network.get(request);
            if (!QTest::qWaitFor([reply] { return reply->isFinished(); }, 20'000)) reply->abort();
            const QString ip = reply->error() == QNetworkReply::NoError ? QString::fromUtf8(reply->readAll()).trimmed() : QStringLiteral("error: ") + reply->errorString();
            reply->deleteLater();
            return ip;
        };
        const QString directIp = fetchIp(QNetworkProxy::NoProxy);
        qInfo().noquote() << "direct IP:" << directIp;

        TrafficStats traffic(dir.filePath(QStringLiteral("traffic.json")));
        ConnectionManager manager(settings, repository, options, traffic, core);
        auto connectIn = [&](TunnelMode::Value mode) {
            settings.set(QStringLiteral("desktop_tunnel_mode"), TunnelMode{mode}.name());
            manager.connectSelected();
            QTRY_VERIFY_WITH_TIMEOUT(manager.state() != ConnectionManager::State::Disconnected
                                         && manager.state() != ConnectionManager::State::Connecting
                                     || !manager.error().isEmpty(),
                                     60'000);
            QVERIFY2(manager.error().isEmpty(), qPrintable(manager.error()));
            QCOMPARE(manager.state(), ConnectionManager::State::Connected);
        };
        auto disconnect = [&] {
            manager.disconnectNow();
            QTRY_COMPARE_WITH_TIMEOUT(manager.state(), ConnectionManager::State::Disconnected, 30'000);
        };
        // Whatever fails below, the tunnel and the system proxy must not stay on.
        struct Guard {
            ConnectionManager &manager;
            ~Guard()
            {
                if (manager.state() == ConnectionManager::State::Disconnected) return;
                manager.disconnectNow();
                (void)QTest::qWaitFor([this] { return manager.state() == ConnectionManager::State::Disconnected; }, 30'000);
            }
        } guard{manager};
        auto tunUp = [] {
            for (const auto &i : QNetworkInterface::allInterfaces())
                if (i.humanReadableName() == DesktopConfig::TunName && i.flags().testFlag(QNetworkInterface::IsUp)) return true;
            return false;
        };
        // Where Xray sent the IP check (icanhazip: subscriptions often send ipify, ifconfig.me… direct on purpose).
        // In TUN mode the access log names the address, not the domain.
        QList<QByteArray> checkIps;
        for (const auto &a : QHostInfo::fromName(QStringLiteral("ipv4.icanhazip.com")).addresses()) checkIps << a.toString().toLatin1() + ':';
        auto routedTo = [&] {
            QFile log(core.logsDir() + QStringLiteral("/xray-access.log"));
            QStringList lines;
            if (log.open(QIODevice::ReadOnly))
                for (const QByteArray &line : log.readAll().split('\n'))
                    if (line.contains("icanhazip") || std::any_of(checkIps.begin(), checkIps.end(), [&](const QByteArray &ip) { return line.contains(ip); }))
                        lines << QString::fromUtf8(line).section(QStringLiteral("accepted "), 1).trimmed();
            return lines.isEmpty() ? QStringLiteral("(no access log line)") : lines.last();
        };
        auto proxyBytes = [&] {
            return manager.traffic().value(QStringLiteral("proxyUpTotal")).toLongLong() + manager.traffic().value(QStringLiteral("proxyDownTotal")).toLongLong();
        };

#ifdef Q_OS_WIN
        // System proxy: WinINet points at the core's HTTP inbound; restored on disconnect.
        const QString internet = QStringLiteral("Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings");
        const int proxyBefore = WindowsSystem::readInt(false, internet, QStringLiteral("ProxyEnable")).value_or(0);
        connectIn(TunnelMode::SystemProxy);
        QCOMPARE(WindowsSystem::readInt(false, internet, QStringLiteral("ProxyEnable")).value_or(0), 1);
        QCOMPARE(WindowsSystem::readString(false, internet, QStringLiteral("ProxyServer")).value_or(QString()), QStringLiteral("127.0.0.1:10809"));
        const QString proxiedIp = fetchIp(QNetworkProxy(QNetworkProxy::HttpProxy, QStringLiteral("127.0.0.1"), 10809));
        qInfo().noquote() << "system proxy IP:" << proxiedIp << "routed:" << routedTo();
        QVERIFY2(routedTo().contains(QRegularExpression(QStringLiteral("(->|>>) proxy"))), qPrintable(routedTo()));
        QVERIFY(!proxiedIp.startsWith(QLatin1String("error")));
        QTRY_VERIFY_WITH_TIMEOUT(proxyBytes() > 0, 5'000);
        qInfo() << "system proxy traffic through the server:" << proxyBytes() << "bytes";
        disconnect();
        QCOMPARE(WindowsSystem::readInt(false, internet, QStringLiteral("ProxyEnable")).value_or(0), proxyBefore);
        QVERIFY(!SystemProxy::hasStaleBackup());
#endif

        // TUN through the service: every app's traffic, no proxy settings needed.
        std::optional<bool> reachable;
        core.pingService(5'000, [&](bool r) { reachable = r; });
        QTRY_VERIFY_WITH_TIMEOUT(reachable.has_value(), 10'000);
        if (!*reachable) QSKIP("the LimCore service is not running: TUN not tested");
        core.useService(true);
        connectIn(TunnelMode::Tun);
        QTRY_VERIFY_WITH_TIMEOUT(tunUp(), 10'000);
        const QString tunIp = fetchIp(QNetworkProxy::NoProxy);
        qInfo().noquote() << "TUN IP:" << tunIp << "routed:" << routedTo();
        QVERIFY2(routedTo().contains(QRegularExpression(QStringLiteral("(->|>>) proxy"))), qPrintable(routedTo()));
        QVERIFY(!tunIp.startsWith(QLatin1String("error")));
        QTRY_VERIFY_WITH_TIMEOUT(proxyBytes() > 0, 5'000);
        qInfo() << "TUN traffic through the server:" << proxyBytes() << "bytes";
        disconnect();
        QTRY_VERIFY_WITH_TIMEOUT(!tunUp(), 10'000);
        QCOMPARE(fetchIp(QNetworkProxy::NoProxy), directIp);
    }
};

QTEST_GUILESS_MAIN(CoreClientTest)
#include "tst_coreclient.moc"
