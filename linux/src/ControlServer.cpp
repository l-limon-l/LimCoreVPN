#include "ControlServer.h"

#include "app/AppController.h"
#include "app/ServerListModel.h"
#include "core/Lang.h"
#include "system/WindowsSystem.h"

#include <QDir>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QSet>
#include <QLocalSocket>

#include <unistd.h>

namespace limcore {

namespace {

QString stateName(ConnectionManager::State state)
{
    switch (state) {
    case ConnectionManager::State::Connecting: return QStringLiteral("connecting");
    case ConnectionManager::State::Connected: return QStringLiteral("connected");
    case ConnectionManager::State::Disconnecting: return QStringLiteral("disconnecting");
    case ConnectionManager::State::Disconnected: break;
    }
    return QStringLiteral("disconnected");
}

}  // namespace

ControlServer::ControlServer(AppController *app, QObject *parent) : QObject(parent), m_app(app)
{
    connect(m_app, &AppController::logsProgress, this, [this](int sent, int total) {
        if (m_logs.value(QStringLiteral("state")).toString() != QLatin1String("sending")) return;
        m_logs.insert(QStringLiteral("sent"), sent);
        m_logs.insert(QStringLiteral("total"), total);
    });
    connect(m_app, &AppController::logsSent, this, [this](const QString &code, const QString &error) {
        if (m_logs.value(QStringLiteral("state")).toString() != QLatin1String("sending")) return;
        m_logs = code.isEmpty() ? QJsonObject{{QStringLiteral("state"), QStringLiteral("failed")}, {QStringLiteral("error"), error}}
                                : QJsonObject{{QStringLiteral("state"), QStringLiteral("sent")}, {QStringLiteral("code"), code}};
    });
    connect(&m_server, &QLocalServer::newConnection, this, [this] {
        while (QLocalSocket *socket = m_server.nextPendingConnection()) {
            connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);
            connect(socket, &QLocalSocket::readyRead, socket, [this, socket] {
                while (socket->canReadLine()) {
                    const QByteArray line = socket->readLine().trimmed();
                    if (line.isEmpty()) continue;
                    const QJsonDocument doc = QJsonDocument::fromJson(line);
                    const QJsonObject reply = doc.isObject() ? handle(doc.object()) : QJsonObject{{QStringLiteral("error"), QStringLiteral("bad request")}};
                    socket->write(QJsonDocument(reply).toJson(QJsonDocument::Compact) + '\n');
                    socket->flush();
                }
            });
        }
    });
}

QString ControlServer::path()
{
    const QString runtime = QStringLiteral("/run/user/%1").arg(getuid());
    if (QFileInfo(runtime).isDir()) return runtime + QStringLiteral("/limcore-control.sock");
    return QStringLiteral("/tmp/limcore-control-%1.sock").arg(getuid());
}

bool ControlServer::ask(const QJsonObject &request, QJsonObject *reply, int timeoutMs)
{
    QLocalSocket socket;
    socket.connectToServer(path());
    if (!socket.waitForConnected(timeoutMs)) return false;
    socket.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
    socket.flush();
    while (!socket.canReadLine())
        if (!socket.waitForReadyRead(timeoutMs)) return false;
    if (reply) *reply = QJsonDocument::fromJson(socket.readLine()).object();
    return true;
}

bool ControlServer::listen()
{
    // A file left by a crash blocks listening; one that answers belongs to a running LimCore.
    if (ask({{QStringLiteral("method"), QStringLiteral("state")}}, nullptr, 500)) return false;
    QLocalServer::removeServer(path());
    m_server.setSocketOptions(QLocalServer::UserAccessOption);
    return m_server.listen(path());
}

QJsonObject ControlServer::handle(const QJsonObject &request)
{
    const QString method = request.value(QStringLiteral("method")).toString();
    ConnectionManager *connection = m_app->connection();
    const QString id = request.value(QStringLiteral("id")).toString();
    if (method == QLatin1String("state")) return state();
    if (method == QLatin1String("servers")) return servers();
    if (method == QLatin1String("processes"))
        return {{QStringLiteral("processes"), QJsonArray::fromVariantList(m_app->runningProcesses())}};
    if (method == QLatin1String("setPerApp")) {
        const QString mode = request.value(QStringLiteral("mode")).toString();
        const QJsonValue values = request.value(QStringLiteral("apps"));
        if ((mode != QLatin1String("OFF") && mode != QLatin1String("BYPASS") && mode != QLatin1String("ON"))
            || !values.isArray() || values.toArray().size() > 500)
            return {{QStringLiteral("error"), QStringLiteral("invalid per-app settings")}};
        if (mode != QLatin1String("OFF") && !perApp().value(QStringLiteral("supported")).toBool())
            return {{QStringLiteral("error"), Lang::t(QStringLiteral("Выберите Xray или стандартную конфигурацию sing-box в настройках TUN"),
                                                     QStringLiteral("Choose Xray or the default sing-box configuration in TUN settings"))}};
        QStringList apps;
        QSet<QString> seen;
        for (const QJsonValue &value : values.toArray()) {
            const QString app = value.toString().trimmed();
            if (!value.isString() || app.isEmpty() || app.size() > 4096 || app.contains(QChar::Null)
                || app.contains(QLatin1Char('\n')) || app.contains(QLatin1Char('\r')))
                return {{QStringLiteral("error"), QStringLiteral("invalid app name or path")}};
            if (!seen.contains(app)) {
                apps.append(app);
                seen.insert(app);
            }
        }
        // Keep assignments of retained programs, as the desktop editor does.
        // Re-adding a removed path must not silently restore its old server.
        const auto key = QStringLiteral("per_app_servers");
        QJsonObject assigned = QJsonDocument::fromJson(m_app->settings()->text(key).toUtf8()).object();
        const auto previous = assigned.size();
        for (auto it = assigned.begin(); it != assigned.end(); ) {
            if (!seen.contains(it.key())) it = assigned.erase(it);
            else ++it;
        }
        if (previous != assigned.size())
            m_app->settings()->set(key, QString::fromUtf8(QJsonDocument(assigned).toJson(QJsonDocument::Compact)));
        m_app->settings()->set(QStringLiteral("per_app_packages"), apps);
        m_app->settings()->set(QStringLiteral("per_app_mode"), mode);
        return state();
    }
    if (method == QLatin1String("setTelemetry")) {
        // Legacy usage requests are ignored: daily statistics are always enabled.
        const QString errors = request.value(QStringLiteral("errors")).toString();
        if (errors == QLatin1String("ASK") || errors == QLatin1String("ALWAYS") || errors == QLatin1String("NEVER"))
            m_app->settings()->set(QStringLiteral("telemetry_errors"), errors);
        else if (!errors.isEmpty())
            return {{QStringLiteral("error"), QStringLiteral("invalid error reports setting")}};
        return state();
    }
    if (method == QLatin1String("sendLogs")) {
        if (!m_app->telemetryEnabled()) return {{QStringLiteral("error"), QStringLiteral("telemetry is not configured in this build")}};
        if (m_logs.value(QStringLiteral("state")).toString() == QLatin1String("sending")) return state();
        m_logs = {{QStringLiteral("state"), QStringLiteral("sending")}};
        // The plugin's own log is capped: LimCore's logs matter more and share the upload's limit.
        if (!m_app->sendLogs(request.value(QStringLiteral("note")).toString().left(2'000),
                             request.value(QStringLiteral("extra")).toString().right(128 * 1024))) {
            m_logs = {{QStringLiteral("state"), QStringLiteral("failed")},
                      {QStringLiteral("error"), Lang::t(QStringLiteral("Другой отчёт ещё отправляется"), QStringLiteral("Another report is being sent"))}};
        }
        return state();
    }
    if (method == QLatin1String("crashReport")) {
        const QString action = request.value(QStringLiteral("action")).toString();
        if (!m_app->crashPending()) return state();
        if (action == QLatin1String("send") || action == QLatin1String("always")) m_app->sendCrashReport(action == QLatin1String("always"));
        else if (action == QLatin1String("decline")) m_app->declineCrashReport();
        else return {{QStringLiteral("error"), QStringLiteral("invalid crash report action")}};
        return state();
    }
    if (method == QLatin1String("pluginError")) {
        m_app->reportPluginError(request.value(QStringLiteral("message")).toString().left(2'000),
                                 request.value(QStringLiteral("stack")).toString().left(30'000),
                                 request.value(QStringLiteral("log")).toString().right(64 * 1024));
        return state();
    }
    if (method == QLatin1String("checkUpdate")) {
        m_app->updater()->check();
        return state();
    }
    if (method == QLatin1String("installUpdate")) {
        if (!WindowsSystem::systemPackage().isEmpty() && WindowsSystem::gameMode())
            return {{QStringLiteral("error"), Lang::t(QStringLiteral("Обновите системный пакет в режиме рабочего стола: нужен пароль"),
                                                     QStringLiteral("Update the system package in Desktop Mode: a password is required"))}};
        if (m_app->updater()->state() != QLatin1String("available"))
            return {{QStringLiteral("error"), QStringLiteral("check for an available update first")}};
        m_app->updater()->install();
        return state();
    }
    if (method == QLatin1String("updateService")) {
        if (WindowsSystem::gameMode())
            return {{QStringLiteral("error"), Lang::t(QStringLiteral("Обновите службу в режиме рабочего стола: в игровом режиме нет запроса пароля"),
                                                     QStringLiteral("Update the service in Desktop Mode: Game Mode cannot ask for a password"))}};
        m_app->installService();
        return state();
    }
    if (method == QLatin1String("select") || method == QLatin1String("connect")) {
        if (!id.isEmpty()) {
            m_app->select(id);
            if (m_app->selectedId() != id)
                return {{QStringLiteral("error"), Lang::t(QStringLiteral("Сервер больше недоступен"), QStringLiteral("Server no longer available"))}};
        }
        if (method == QLatin1String("connect") && !connection->isUp()) connection->connectSelected();
    } else if (method == QLatin1String("disconnect")) {
        connection->disconnectNow();
    } else if (method == QLatin1String("toggle")) {
        connection->toggle();
    } else if (method == QLatin1String("ping")) {
        const QString group = request.value(QStringLiteral("group")).toString();
        if (group.isEmpty()) m_app->pingAll();
        else m_app->pingGroup(group);
    } else if (method == QLatin1String("refresh")) {
        m_app->refreshAll();
    } else if (method == QLatin1String("stopInterceptors")) {
        m_app->stopInterceptors();
    } else if (method == QLatin1String("handover")) {
        if (!m_app->headless()) return {{QStringLiteral("error"), QStringLiteral("not headless")}};
        // The window that asked connects again once it has started.
        m_app->settings()->set(QStringLiteral("resume_after_update"), connection->isUp());
        QMetaObject::invokeMethod(m_app, &AppController::quit, Qt::QueuedConnection);
        return {{QStringLiteral("ok"), true}};
    } else {
        return {{QStringLiteral("error"), QStringLiteral("unknown method ") + method}};
    }
    return state();
}

QJsonObject ControlServer::state() const
{
    const ConnectionManager *connection = m_app->connection();
    const QString error = connection->error();
    const bool needsService = error == ConnectionManager::ErrorNeedsService || error == ConnectionManager::ErrorServiceOutdated
        || (m_app->service()->state() == ServiceManager::State::NotInstalled && !connection->isUp());
    QString errorText = error;
    if (needsService)
        errorText = Lang::t(QStringLiteral("Нужна служба LimCore. Установите её один раз в режиме рабочего стола: откройте LimCore и включите VPN."),
                            QStringLiteral("LimCore needs its service. Install it once in Desktop Mode: open LimCore and turn the VPN on."));
    const QVariantMap traffic = connection->traffic();
    auto speed = [&](const char *a, const char *b) {
        return traffic.value(QLatin1String(a)).toDouble() + traffic.value(QLatin1String(b)).toDouble();
    };
    return {
        {QStringLiteral("state"), stateName(connection->state())},
        {QStringLiteral("server"), connection->isUp() ? connection->profileName() : m_app->selectedName()},
        {QStringLiteral("selectedId"), m_app->selectedId()},
        {QStringLiteral("error"), errorText},
        {QStringLiteral("needsService"), needsService},
        {QStringLiteral("since"), connection->since()},
        {QStringLiteral("down"), speed("proxyDown", "directDown")},
        {QStringLiteral("up"), speed("proxyUp", "directUp")},
        {QStringLiteral("headless"), m_app->headless()},
        {QStringLiteral("ru"), Lang::russian()},
        {QStringLiteral("hasServers"), m_app->hasData()},
        {QStringLiteral("interceptor"), m_app->interceptor()},
        {QStringLiteral("version"), QStringLiteral(LIMCORE_VERSION)},
        {QStringLiteral("perApp"), perApp()},
        {QStringLiteral("telemetry"), QJsonObject{
            {QStringLiteral("enabled"), m_app->telemetryEnabled()},
            {QStringLiteral("usage"), true},
            {QStringLiteral("errors"), m_app->settings()->text(QStringLiteral("telemetry_errors"))},
            {QStringLiteral("crashPending"), m_app->crashPending()},
            {QStringLiteral("logs"), m_logs},
        }},
        {QStringLiteral("updater"), QJsonObject{
            {QStringLiteral("state"), m_app->updater()->state()},
            {QStringLiteral("version"), m_app->updater()->version()},
            {QStringLiteral("progress"), m_app->updater()->progress()},
            {QStringLiteral("error"), m_app->updater()->error()},
            {QStringLiteral("notes"), QJsonObject::fromVariantMap(m_app->updater()->notes())},
            {QStringLiteral("canInstall"), WindowsSystem::systemPackage().isEmpty() || !WindowsSystem::gameMode()},
        }},
        {QStringLiteral("service"), QJsonObject{
            {QStringLiteral("state"), int(m_app->service()->state())},
            {QStringLiteral("busy"), m_app->service()->busy()},
            {QStringLiteral("error"), m_app->service()->lastError()},
            {QStringLiteral("canInstall"), !WindowsSystem::gameMode()},
        }},
    };
}

QJsonObject ControlServer::perApp() const
{
    const Settings *settings = m_app->settings();
    const QString mode = settings->text(QStringLiteral("per_app_mode"));
    QString last = mode == QLatin1String("OFF") ? settings->text(QStringLiteral("per_app_last_mode")) : mode;
    if (last != QLatin1String("ON")) last = QStringLiteral("BYPASS");
    const auto limit = m_app->perAppLimit(settings->text(QStringLiteral("desktop_tunnel_mode")),
                                          settings->text(QStringLiteral("desktop_tun_provider")),
                                          settings->text(QStringLiteral("desktop_tun_custom")));
    return {{QStringLiteral("mode"), mode}, {QStringLiteral("lastMode"), last},
            {QStringLiteral("apps"), QJsonArray::fromStringList(settings->list(QStringLiteral("per_app_packages")))},
            {QStringLiteral("supported"), limit != QLatin1String("provider") && limit != QLatin1String("custom")}};
}

QJsonObject ControlServer::servers() const
{
    QJsonArray groups;
    for (const QVariant &g : m_app->servers()->serverGroups(true)) {
        const QVariantMap group = g.toMap();
        QJsonArray list;
        for (const QVariant &s : group.value(QStringLiteral("servers")).toList()) {
            QVariantMap server = s.toMap();
            const QVariant ping = m_app->pingOf(server.value(QStringLiteral("id")).toString());
            server.insert(QStringLiteral("ping"), ping.isValid() ? ping : QVariant());
            list << QJsonObject::fromVariantMap(server);
        }
        groups << QJsonObject{{QStringLiteral("id"), group.value(QStringLiteral("id")).toString()},
                              {QStringLiteral("title"), group.value(QStringLiteral("title")).toString()},
                              {QStringLiteral("servers"), list}};
    }
    return {{QStringLiteral("selectedId"), m_app->selectedId()}, {QStringLiteral("groups"), groups}};
}

}  // namespace limcore
