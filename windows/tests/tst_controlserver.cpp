// The Decky control API against real settings and config builders, without starting a VPN.
#include "ControlServer.h"
#include "app/AppController.h"
#include "core/AppPaths.h"

#include <QJsonArray>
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
        QCOMPARE(telemetry().value(QStringLiteral("usage")).toBool(), false);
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
