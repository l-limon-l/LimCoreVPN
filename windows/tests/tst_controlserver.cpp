// The Decky control API against real settings and config builders, without starting a VPN.
#include "ControlServer.h"
#include "app/AppController.h"
#include "app/ServerListModel.h"
#include "core/AppPaths.h"
#include "data/ProfileRepository.h"
#include "data/Settings.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QSignalSpy>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTemporaryDir>
#include <QTest>

namespace limcore {

class ControlServerTest : public QObject {
    Q_OBJECT

    QTemporaryDir m_dir;
    std::unique_ptr<AppController> m_app;
    std::unique_ptr<ControlServer> m_control;

    QJsonObject setApps(const QString &mode, const QJsonValue &apps)
    {
        return m_control->handle({{QStringLiteral("method"), QStringLiteral("setPerApp")},
                                 {QStringLiteral("mode"), mode}, {QStringLiteral("apps"), apps}});
    }

private slots:
    void initTestCase()
    {
        QVERIFY(m_dir.isValid());
        qputenv("XDG_CONFIG_HOME", m_dir.path().toUtf8());
        qputenv("LIMCORE_GAME_MODE", "1");
        m_app = std::make_unique<AppController>(false);
        m_app->setTestMode(true);
        m_control = std::make_unique<ControlServer>(m_app.get());
    }

    void cleanup() { m_app->settings()->reset(); }

    void subscriptionRefreshFinishingAfterPingOnlyTestsMissingServers()
    {
        QTcpServer http;
        QVERIFY(http.listen(QHostAddress::LocalHost));
        const auto url = QStringLiteral("http://127.0.0.1:%1/sub").arg(http.serverPort());
        auto reply = [&](const QByteArray &body) {
            QTRY_VERIFY(http.hasPendingConnections());
            auto *socket = http.nextPendingConnection();
            QTRY_VERIFY(socket->bytesAvailable() > 0);
            socket->readAll();
            socket->write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: " + QByteArray::number(body.size()) + "\r\n\r\n" + body);
            socket->disconnectFromHost();
            QTRY_VERIFY(m_app->refreshing().isEmpty());
        };
        const QByteArray kept = "trojan://demo@one.invalid:443#One";
        const QByteArray old = "trojan://demo@two.invalid:443#Two";
        const QByteArray changed = "trojan://demo@two.invalid:8443#Two";
        const QByteArray added = "trojan://demo@three.invalid:443#Three";
        m_app->addSubscription(url, {}, false, false);
        reply(kept + "\n" + old);
        QTRY_VERIFY(!m_app->anyPinging());
        QCOMPARE(m_app->serverGroups().size(), 1);
        const auto group = m_app->serverGroups().first().toMap().value(QStringLiteral("id")).toString();
        const auto first = m_app->selectedId();
        QVERIFY(!group.isEmpty() && !first.isEmpty());

        m_app->refresh(group);
        m_app->pingGroup(group);
        QTRY_VERIFY(!m_app->anyPinging());
        QCOMPARE(m_app->pings().size(), 2);
        // In test mode the core is absent. Even its failure is a completed
        // measurement and must not be cleared or reset to pending on refresh.
        QCOMPARE(m_app->pingOf(first).toInt(), -1);
        bool restarted = false;
        const auto connection = connect(m_app.get(), &AppController::pingsChanged, this, [&] {
            if (m_app->pingOf(first).toInt() != -1) restarted = true;
        });
        reply(added + "\n" + changed + "\n" + kept);
        disconnect(connection);
        QVERIFY(!restarted);
        QTRY_VERIFY(!m_app->anyPinging());
        QCOMPARE(m_app->pings().size(), 3);
        QCOMPARE(m_app->selectedId(), first);

        m_app->refresh(group);
        m_app->pingAll();
        m_app->cancelPings(group);
        reply(kept + "\n" + old + "\n" + added + "\ntrojan://demo@four.invalid:443#Four");
        QCOMPARE(m_app->serverEntries(group).size(), 4);
        QVERIFY(!m_app->anyPinging());
        QVERIFY(m_app->pings().size() <= 2);
        m_app->deleteSubscription(group);
        QVERIFY(m_app->pings().isEmpty());
    }

    void subscriptionLinksBringUpTheWindowAndRespectResetConfirmation()
    {
        QSignalSpy shown(m_app.get(), &AppController::showServersRequested);
        QSignalSpy reset(m_app.get(), &AppController::subscriptionResetRequested);
        const auto url = QStringLiteral("https://sub.example.com/a+b?sig=c%2Fd&reset-app=1#test");
        for (const auto &prefix : {QStringLiteral("happ://add/"), QStringLiteral("incy://add/"), QStringLiteral("incy://import/")}) {
            const auto arg = prefix + QString::fromLatin1(QUrl::toPercentEncoding(url));
            QCOMPARE(m_app->subscriptionLinkOf(arg), url);
            QVERIFY(m_app->handleDeepLink(arg));
            QCOMPARE(shown.count(), 1);
            shown.clear();
            QCOMPARE(reset.count(), 1);
            QCOMPARE(reset.takeFirst().first().toString(), QStringLiteral("https://sub.example.com/a+b?sig=c%2Fd#test"));
            QVERIFY(m_app->refreshing().isEmpty());
        }
    }

    // C8: the subscription header's «Автообновление — N ч.»: its own interval, else the app-wide
    // one, else the provider's; nothing when auto update is off.
    void subscriptionHeaderShowsTheAutoUpdateInterval()
    {
        QTemporaryDir dir;
        auto sub = [](const char *id, bool on, int own, int provider) {
            return QJsonObject{{QStringLiteral("id"), QLatin1String(id)}, {QStringLiteral("url"), QStringLiteral("https://sub.example.com/") + QLatin1String(id)},
                               {QStringLiteral("name"), QLatin1String(id)}, {QStringLiteral("autoUpdate"), on},
                               {QStringLiteral("autoUpdateHours"), own}, {QStringLiteral("updateIntervalHours"), provider}};
        };
        auto server = [](const char *id, const char *subscription) {
            return QJsonObject{{QStringLiteral("id"), QLatin1String(id)}, {QStringLiteral("name"), QLatin1String(id)},
                               {QStringLiteral("subscriptionId"), QLatin1String(subscription)},
                               {QStringLiteral("xrayJson"), QStringLiteral(R"({"outbounds":[{"protocol":"freedom"}]})")}};
        };
        QFile f(dir.filePath(QStringLiteral("profiles.json")));
        QVERIFY(f.open(QIODevice::WriteOnly));
        f.write(QJsonDocument(QJsonObject{
                                  {QStringLiteral("subscriptions"), QJsonArray{sub("own", true, 6, 12), sub("provider", true, 0, 12), sub("off", false, 6, 12)}},
                                  {QStringLiteral("profiles"), QJsonArray{server("a", "own"), server("b", "provider"), server("c", "off")}},
                              })
                    .toJson());
        f.close();
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        ProfileRepository repository(f.fileName(), DeviceIdentity{});
        ServerListModel model(repository, settings);
        model.rebuild();
        auto hours = [&model](const QString &groupId) {
            for (int i = 0; i < model.rowCount(); ++i) {
                const QModelIndex index = model.index(i);
                if (model.data(index, ServerListModel::KindRole).toString() == QLatin1String("header")
                    && model.data(index, ServerListModel::GroupIdRole).toString() == groupId)
                    return model.data(index, ServerListModel::AutoUpdateHoursRole).toInt();
            }
            return -1;
        };
        QCOMPARE(hours(QStringLiteral("own")), 6);
        QCOMPARE(hours(QStringLiteral("provider")), 12);
        QCOMPARE(hours(QStringLiteral("off")), 0);
        settings.set(QStringLiteral("sub_interval_hours"), 3);
        model.rebuild();
        QCOMPARE(hours(QStringLiteral("own")), 6);
        QCOMPARE(hours(QStringLiteral("provider")), 3);

        // Folded groups are remembered: a new model (the next run) starts with them folded.
        settings.set(QStringLiteral("subscriptions_collapse"), true);
        model.toggleGroup(QStringLiteral("own"));
        QCOMPARE(settings.list(QStringLiteral("collapsed_groups")), QStringList{QStringLiteral("own")});
        QTRY_VERIFY(model.anyCollapsed());
        auto collapsed = [](ServerListModel &m, const QString &groupId) {
            for (int i = 0; i < m.rowCount(); ++i) {
                const QModelIndex index = m.index(i);
                if (m.data(index, ServerListModel::KindRole).toString() == QLatin1String("header")
                    && m.data(index, ServerListModel::GroupIdRole).toString() == groupId)
                    return m.data(index, ServerListModel::CollapsedRole).toBool();
            }
            return false;
        };
        // Read back from the file, as the next run does.
        Settings reread(dir.filePath(QStringLiteral("settings.json")));
        QCOMPARE(reread.list(QStringLiteral("collapsed_groups")), QStringList{QStringLiteral("own")});
        ServerListModel next(repository, settings);
        QVERIFY(collapsed(next, QStringLiteral("own")));
        QVERIFY(!collapsed(next, QStringLiteral("provider")));
        next.toggleGroup(QStringLiteral("own"));
        QVERIFY(settings.list(QStringLiteral("collapsed_groups")).isEmpty());
    }

    void largeListOnlyNeedsPingSortingWhenMultipleRowsAreVisible()
    {
        QTemporaryDir dir;
        QJsonArray profiles;
        for (int i = 0; i < 2000; ++i) {
            const QString id = QString::number(i);
            profiles.append(QJsonObject{{QStringLiteral("id"), id}, {QStringLiteral("name"), id},
                                        {QStringLiteral("xrayJson"), QStringLiteral(R"({"outbounds":[{"protocol":"freedom"}]})")}});
        }
        QFile file(dir.filePath(QStringLiteral("profiles.json")));
        QVERIFY(file.open(QIODevice::WriteOnly));
        file.write(QJsonDocument(QJsonObject{{QStringLiteral("profiles"), profiles}}).toJson());
        file.close();
        Settings settings(dir.filePath(QStringLiteral("settings.json")));
        ProfileRepository repository(file.fileName(), DeviceIdentity{});
        ServerListModel model(repository, settings);
        QCOMPARE(model.rowCount(), 2001);
        QVERIFY(!model.sortedByPing());
        model.ping = [](const QString &id) { return qint64(2000 - id.toInt()); };
        settings.set(QStringLiteral("sub_sort"), QStringLiteral("PING"));
        QVERIFY(model.sortedByPing());
        QCOMPARE(model.data(model.index(1), ServerListModel::ProfileIdRole).toString(), QStringLiteral("1999"));
        model.setFilter(QStringLiteral("1999"));
        QCOMPARE(model.rowCount(), 2);
        QVERIFY(!model.sortedByPing());
    }

    void splitFlagFindsFlagsInRightToLeftNames()
    {
        using P = QPair<QString, QString>;
        QCOMPARE(ServerListModel::splitFlag(QStringLiteral("🇫🇮 Финляндия")), P(QStringLiteral("fi"), QStringLiteral("Финляндия")));
        QCOMPARE(ServerListModel::splitFlag(QStringLiteral("Server")), P(QString(), QStringLiteral("Server")));
        QCOMPARE(ServerListModel::splitFlag(QStringLiteral("🇫🇮")), P(QString(), QStringLiteral("🇫🇮")));
        // Direction marks around the flag, or the flag at the end.
        QCOMPARE(ServerListModel::splitFlag(QStringLiteral("\u200F🇳🇱 هلند - 51")), P(QStringLiteral("nl"), QStringLiteral("هلند - 51")));
        QCOMPARE(ServerListModel::splitFlag(QStringLiteral("\u2067🇳🇱\u2069 هلند - 51")), P(QStringLiteral("nl"), QStringLiteral("هلند - 51")));
        QCOMPARE(ServerListModel::splitFlag(QStringLiteral("آلمان 3 🇩🇪\u200F")), P(QStringLiteral("de"), QStringLiteral("آلمان 3")));
        QCOMPARE(ServerListModel::splitFlag(QStringLiteral("\uFEFF 🇫🇮 Финляндия")), P(QStringLiteral("fi"), QStringLiteral("Финляндия")));
    }

    void defaultRoutingKeepsTheCustomListAndMode()
    {
        const QJsonArray apps{QStringLiteral(" /games/Game.exe "), QStringLiteral("/games/Game.exe"), QStringLiteral("steam")};
        QVERIFY(setApps(QStringLiteral("ON"), apps).contains(QStringLiteral("state")));
        QCOMPARE(m_control->perApp().value(QStringLiteral("mode")).toString(), QStringLiteral("ON"));
        QCOMPARE(m_control->perApp().value(QStringLiteral("apps")).toArray().size(), 2);
        const QJsonArray saved = m_control->perApp().value(QStringLiteral("apps")).toArray();
        // An older settings file can have an active ON mode but no remembered mode yet.
        m_app->settings()->set(QStringLiteral("per_app_last_mode"), QStringLiteral("BYPASS"));
        setApps(QStringLiteral("OFF"), saved);
        QCOMPARE(m_control->perApp().value(QStringLiteral("apps")).toArray(), saved);
        QCOMPARE(m_control->perApp().value(QStringLiteral("lastMode")).toString(), QStringLiteral("ON"));
        Settings reloaded(AppPaths::dataDir() + QStringLiteral("/settings.json"));
        QCOMPARE(reloaded.text(QStringLiteral("per_app_mode")), QStringLiteral("OFF"));
        QCOMPARE(reloaded.text(QStringLiteral("per_app_last_mode")), QStringLiteral("ON"));
        QCOMPARE(reloaded.list(QStringLiteral("per_app_packages")), (QStringList{QStringLiteral("/games/Game.exe"), QStringLiteral("steam")}));
    }

    void invalidRulesDoNotPartiallyChangeSettings()
    {
        const QJsonArray apps{QStringLiteral("steam")};
        setApps(QStringLiteral("BYPASS"), apps);
        const QJsonObject before = m_control->perApp();
        for (const auto &request : QList<QJsonObject>{
                 {{QStringLiteral("mode"), QStringLiteral("INVALID")}, {QStringLiteral("apps"), apps}},
                 {{QStringLiteral("mode"), QStringLiteral("ON")}, {QStringLiteral("apps"), QStringLiteral("steam")}},
                 {{QStringLiteral("mode"), QStringLiteral("ON")}, {QStringLiteral("apps"), QJsonArray{QStringLiteral("other"), 3}}},
                 {{QStringLiteral("mode"), QStringLiteral("ON")}, {QStringLiteral("apps"), QJsonArray{QStringLiteral("bad\nname")}}},
             }) {
            QJsonObject input = request;
            input.insert(QStringLiteral("method"), QStringLiteral("setPerApp"));
            const auto reply = m_control->handle(input);
            QVERIFY(reply.contains(QStringLiteral("error")));
            QVERIFY(!reply.contains(QStringLiteral("state")));
            QCOMPARE(m_control->perApp(), before);
        }
    }

    void exactAppRulesDropOnlyRemovedAssignments()
    {
        const auto key = QStringLiteral("per_app_servers");
        m_app->settings()->set(key, QStringLiteral(R"({"Game":"one","game":"two","other":"three"})"));
        const auto reply = setApps(QStringLiteral("ON"), QJsonArray{QStringLiteral(" Game "), QStringLiteral("Game"), QStringLiteral("game")});
        QVERIFY(reply.contains(QStringLiteral("state")));
        const auto apps = m_app->settings()->list(QStringLiteral("per_app_packages"));
        QCOMPARE(apps, (QStringList{QStringLiteral("Game"), QStringLiteral("game")}));
        QVERIFY(setApps(QStringLiteral("BYPASS"), QJsonArray{QStringLiteral("game")}).contains(QStringLiteral("state")));
        QVERIFY(setApps(QStringLiteral("ON"), QJsonArray{QStringLiteral("Game"), QStringLiteral("game")}).contains(QStringLiteral("state")));
        const auto assignments = QJsonDocument::fromJson(m_app->settings()->text(key).toUtf8()).object();
        QCOMPARE(assignments.size(), 1);
        QCOMPARE(assignments.value(QStringLiteral("game")).toString(), QStringLiteral("two"));
    }

    void missingProfileDoesNotConnectToPreviousSelection()
    {
        const auto previous = m_app->selectedId();
        for (const auto &method : {QStringLiteral("select"), QStringLiteral("connect")}) {
            const auto result = m_control->handle({{QStringLiteral("method"), method}, {QStringLiteral("id"), QStringLiteral("deleted")}});
            QVERIFY(result.contains(QStringLiteral("error")));
            QCOMPARE(m_app->selectedId(), previous);
            QVERIFY(!m_app->connection()->isUp());
        }
    }

    void customTunDoesNotEnableAppRules()
    {
        auto *settings = m_app->settings();
        settings->set(QStringLiteral("desktop_tun_provider"), QStringLiteral("SINGBOX"));
        settings->set(QStringLiteral("desktop_tun_custom"), QStringLiteral("{}"));
        QVERIFY(!m_control->perApp().value(QStringLiteral("supported")).toBool());
        QVERIFY(setApps(QStringLiteral("ON"), QJsonArray{QStringLiteral("game")}).contains(QStringLiteral("error")));
        QCOMPARE(settings->text(QStringLiteral("per_app_mode")), QStringLiteral("OFF"));
    }

    void unsupportedProviderDoesNotEnableAppRules()
    {
        m_app->settings()->set(QStringLiteral("desktop_tun_provider"), QStringLiteral("TUN2PROXY"));
        QVERIFY(!m_control->perApp().value(QStringLiteral("supported")).toBool());
        QVERIFY(setApps(QStringLiteral("BYPASS"), QJsonArray{QStringLiteral("steam")}).contains(QStringLiteral("error")));
        QCOMPARE(m_app->settings()->text(QStringLiteral("per_app_mode")), QStringLiteral("OFF"));
        setApps(QStringLiteral("OFF"), QJsonArray{QStringLiteral("steam")});
        QCOMPARE(m_app->settings()->list(QStringLiteral("per_app_packages")), QStringList{QStringLiteral("steam")});
    }

    void pluginSetsTelemetryAndSendsLogs()
    {
        auto ask = [this](const QJsonObject &request) { return m_control->handle(request); };
        auto telemetry = [this] { return m_control->state().value(QStringLiteral("telemetry")).toObject(); };
        QCOMPARE(telemetry().value(QStringLiteral("errors")).toString(), QStringLiteral("ASK"));
        QVERIFY(ask({{QStringLiteral("method"), QStringLiteral("setTelemetry")}, {QStringLiteral("usage"), false},
                     {QStringLiteral("errors"), QStringLiteral("NEVER")}}).contains(QStringLiteral("state")));
        QCOMPARE(telemetry().value(QStringLiteral("usage")).toBool(), true);
        QCOMPARE(m_app->settings()->text(QStringLiteral("telemetry_errors")), QStringLiteral("NEVER"));
        QVERIFY(ask({{QStringLiteral("method"), QStringLiteral("setTelemetry")}, {QStringLiteral("errors"), QStringLiteral("SOMETIMES")}})
                    .contains(QStringLiteral("error")));
        QCOMPARE(m_app->settings()->text(QStringLiteral("telemetry_errors")), QStringLiteral("NEVER"));
        if (!m_app->telemetryEnabled()) QSKIP("telemetry endpoint is empty in this build");
        // In test mode the upload answers at once with a fixed code.
        ask({{QStringLiteral("method"), QStringLiteral("sendLogs")}, {QStringLiteral("note"), QStringLiteral("lag")},
             {QStringLiteral("extra"), QStringLiteral("== decky plugin")}});
        const QJsonObject logs = telemetry().value(QStringLiteral("logs")).toObject();
        QCOMPARE(logs.value(QStringLiteral("state")).toString(), QStringLiteral("sent"));
        QCOMPARE(logs.value(QStringLiteral("code")).toString(), QStringLiteral("TEST-CODE"));
        QVERIFY(ask({{QStringLiteral("method"), QStringLiteral("crashReport")}, {QStringLiteral("action"), QStringLiteral("send")}})
                    .contains(QStringLiteral("state")));
    }

    void updateCannotInstallWithoutAReleaseOrGameModePassword()
    {
        const auto reply = m_control->handle({{QStringLiteral("method"), QStringLiteral("installUpdate")}});
        QVERIFY(reply.contains(QStringLiteral("error")));
        QCOMPARE(m_app->updater()->state(), QStringLiteral("idle"));
        const auto service = m_control->handle({{QStringLiteral("method"), QStringLiteral("updateService")}});
        QVERIFY(service.contains(QStringLiteral("error")));
        QVERIFY(!m_app->service()->busy());
    }
};

} // namespace limcore

QTEST_MAIN(limcore::ControlServerTest)
#include "tst_controlserver.moc"
