#include "core/CoreClient.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"

#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QLocalSocket>
#include <QPointer>
#include <QTimer>
#include <memory>
#include <utility>

namespace limcore {

namespace {

constexpr int DefaultTimeout = 30'000;
/** Pipe connection attempts while all instances are busy or the service is starting. */
constexpr int PipeAttempts = 40;

QJsonObject parseResponse(const QByteArray &line, QString &error)
{
    QJsonParseError parseError;
    const QJsonDocument doc = QJsonDocument::fromJson(line, &parseError);
    if (!doc.isObject()) {
        error = QStringLiteral("bad response from the core: ") + parseError.errorString();
        return {};
    }
    const QJsonObject obj = doc.object();
    error = obj.value(QStringLiteral("error")).toString();
    return obj;
}

}  // namespace

CoreClient::CoreClient(QObject *parent)
    : QObject(parent), m_exe(AppPaths::coreExe()), m_workDir(AppPaths::coreDir())
{
}

CoreClient::~CoreClient() { shutdown(); }

void CoreClient::setExecutable(const QString &exe, const QString &workDir)
{
    m_exe = exe;
    m_workDir = workDir;
}

void CoreClient::useService(bool enabled)
{
    if (enabled == m_viaService) return;
    if (enabled) shutdown();
#ifndef Q_OS_WIN
    else releaseHold();
#endif
    m_viaService = enabled;
    AppLog::i(enabled ? QStringLiteral("using the LimCore service") : QStringLiteral("using a child process"), AppLog::Tag::Core);
    emit viaServiceChanged();
}

QString CoreClient::logsDir() const { return m_viaService ? AppPaths::serviceLogsDir() : AppPaths::logsDir(); }

bool CoreClient::ensureStarted(QString &error)
{
    if (m_process && m_process->state() != QProcess::NotRunning) return true;
    if (!QFileInfo::exists(m_exe)) {
        error = m_exe + QStringLiteral(" not found");
        return false;
    }
    delete m_process;
    m_buffer.clear();
    m_process = new QProcess(this);
    m_process->setProgram(m_exe);
    m_process->setWorkingDirectory(m_workDir);
    m_process->setStandardErrorFile(AppPaths::logsDir() + QStringLiteral("/core-console.log"), QIODevice::Append);
    connect(m_process, &QProcess::readyReadStandardOutput, this, &CoreClient::readOutput);
    connect(m_process, &QProcess::finished, this, &CoreClient::processEnded);
    m_process->start();
    if (!m_process->waitForStarted(10'000)) {
        error = QStringLiteral("core not started: ") + m_process->errorString();
        return false;
    }
    AppLog::i(QStringLiteral("core process started (pid %1)").arg(m_process->processId()), AppLog::Tag::Core);
    return true;
}

void CoreClient::readOutput()
{
    m_buffer += m_process->readAllStandardOutput();
    qsizetype end;
    while ((end = m_buffer.indexOf('\n')) >= 0) {
        const QByteArray line = m_buffer.left(end);
        m_buffer.remove(0, end + 1);
        QString error;
        const QJsonObject obj = parseResponse(line, error);
        if (obj.isEmpty()) continue;
        finish(obj.value(QStringLiteral("id")).toInteger(-1), obj.value(QStringLiteral("result")).toObject(), error);
    }
}

void CoreClient::processEnded()
{
    AppLog::i(QStringLiteral("core process exited (%1)").arg(m_process->exitCode()), AppLog::Tag::Core);
    // Everything still waiting belongs to the dead process.
    const auto ids = m_pending.keys();
    for (qint64 id : ids) finish(id, {}, QStringLiteral("core exited"));
}

void CoreClient::finish(qint64 id, const QJsonObject &result, const QString &error)
{
    auto it = m_pending.find(id);
    if (it == m_pending.end()) return;
    Pending pending = it.value();
    m_pending.erase(it);
    delete pending.timer;
    pending.reply(result, error);
}

void CoreClient::call(const QString &method, QJsonObject params, int timeoutMs, Reply reply)
{
    const qint64 id = m_nextId++;
    params.insert(QStringLiteral("id"), id);
    params.insert(QStringLiteral("method"), method);
    const QByteArray request = QJsonDocument(params).toJson(QJsonDocument::Compact) + '\n';
    if (timeoutMs <= 0) timeoutMs = DefaultTimeout;

    if (m_viaService) {
        exchange(request, timeoutMs, [reply](const QByteArray &line, const QString &pipeError) {
            if (!pipeError.isEmpty()) return reply({}, pipeError);
            QString error;
            const QJsonObject obj = parseResponse(line, error);
            reply(error.isEmpty() ? obj.value(QStringLiteral("result")).toObject() : QJsonObject(), error);
        });
        return;
    }
    QString error;
    if (!ensureStarted(error)) {
        // Answer later, like every other reply.
        QTimer::singleShot(0, this, [reply, error] { reply({}, error); });
        return;
    }
    auto *timer = new QTimer(this);
    timer->setSingleShot(true);
    connect(timer, &QTimer::timeout, this, [this, id, method] { finish(id, {}, method + QStringLiteral(": the core didn't answer in time")); });
    m_pending.insert(id, {std::move(reply), timer});
    timer->start(timeoutMs);
    m_process->write(request);
}

void CoreClient::exchange(const QByteArray &request, int timeoutMs, std::function<void(const QByteArray &, const QString &)> done)
{
    struct State {
        QPointer<QLocalSocket> socket;
        QByteArray response;
        int attempt = 0;
        bool finished = false;
        std::function<void(const QByteArray &, const QString &)> done;
        std::function<void()> connect;
    };
    auto state = std::make_shared<State>();
    state->done = std::move(done);
    auto complete = [state](const QByteArray &line, const QString &error) {
        if (state->finished) return;
        state->finished = true;
        if (state->socket) state->socket->deleteLater();
        state->connect = nullptr;  // breaks the state → lambda → state cycle
        state->done(line.trimmed(), error);
    };
    QTimer::singleShot(timeoutMs, this, [complete] { complete({}, QStringLiteral("the LimCore service didn't answer in time")); });

    const QString name = m_pipeName;
    state->connect = [this, state, request, name, complete] {
        if (state->finished) return;
        auto *socket = new QLocalSocket(this);
        state->socket = socket;
        QObject::connect(socket, &QLocalSocket::connected, socket, [socket, request] { socket->write(request); });
        QObject::connect(socket, &QLocalSocket::readyRead, socket, [state, socket, complete] {
            state->response += socket->readAll();
            if (state->response.endsWith('\n')) complete(state->response, {});
        });
        QObject::connect(socket, &QLocalSocket::errorOccurred, socket, [this, state, socket, complete](QLocalSocket::LocalSocketError error) {
            if (state->finished) return;
            const bool connecting = socket->state() != QLocalSocket::ConnectedState && state->response.isEmpty();
            if (error == QLocalSocket::PeerClosedError && !state->response.isEmpty()) return complete(state->response, {});
            socket->deleteLater();
            // "All pipe instances are busy" or the service is just starting: try again shortly.
            if (connecting && ++state->attempt < PipeAttempts) {
                QTimer::singleShot(50, this, [state] { if (state->connect) state->connect(); });
                return;
            }
            complete({}, QStringLiteral("LimCore service is not available: ") + socket->errorString());
        });
        socket->connectToServer(name);
    };
    state->connect();
}

void CoreClient::setup(const QString &assetDir, Done done)
{
    call(QStringLiteral("setup"), {{QStringLiteral("assetDir"), assetDir}}, 0, [this, done](const QJsonObject &, const QString &error) {
        if (!error.isEmpty()) return done(error);
        call(QStringLiteral("version"), {}, 0, [this, done](const QJsonObject &result, const QString &error) {
            const QString version = result.value(QStringLiteral("xray")).toString();
            if (version != m_xrayVersion) {
                m_xrayVersion = version;
                emit xrayVersionChanged();
            }
            done(error);
        });
    });
}

void CoreClient::start(const QString &config, Done done)
{
#ifndef Q_OS_WIN
    if (m_viaService) hold();
#endif
    call(QStringLiteral("start"), {{QStringLiteral("config"), config}}, 60'000, [done](const QJsonObject &, const QString &error) { done(error); });
}

#ifndef Q_OS_WIN
void CoreClient::hold()
{
    if (m_hold) return;
    auto *socket = new QLocalSocket(this);
    m_hold = socket;
    QObject::connect(socket, &QLocalSocket::connected, socket, [socket] { socket->write("{\"id\":0,\"method\":\"hold\"}\n"); });
    // The service restarted (or is older and doesn't hold): the next start opens a new one.
    // Until then its watchdog stops a tunnel nobody asks about.
    auto drop = [this, socket] {
        if (m_hold != socket) return;
        m_hold = nullptr;
        socket->deleteLater();
    };
    QObject::connect(socket, &QLocalSocket::disconnected, socket, drop);
    QObject::connect(socket, &QLocalSocket::errorOccurred, socket, drop);
    QObject::connect(socket, &QLocalSocket::readyRead, socket, [socket] { socket->readAll(); });
    socket->connectToServer(m_pipeName);
}

void CoreClient::releaseHold()
{
    if (!m_hold) return;
    QLocalSocket *socket = std::exchange(m_hold, nullptr);
    socket->disconnect();
    socket->abort();
    socket->deleteLater();
}
#endif

void CoreClient::stop(Done done)
{
    if (!m_viaService && (!m_process || m_process->state() == QProcess::NotRunning)) {
        QTimer::singleShot(0, this, [done] { done({}); });
        return;
    }
    call(QStringLiteral("stop"), {}, 0, [done](const QJsonObject &, const QString &error) { done(error); });
}

void CoreClient::check(const QString &config, Done done)
{
    call(QStringLiteral("check"), {{QStringLiteral("config"), config}}, 0, [done](const QJsonObject &, const QString &error) { done(error); });
}

void CoreClient::stats(const QStringList &tags, std::function<void(const CoreStats &, const QString &)> done)
{
    call(QStringLiteral("stats"), {{QStringLiteral("tags"), QJsonArray::fromStringList(tags)}}, 5'000,
         [done](const QJsonObject &result, const QString &error) {
             CoreStats stats;
             stats.running = result.value(QStringLiteral("running")).toBool();
             stats.uplink = result.value(QStringLiteral("uplink")).toInteger();
             stats.downlink = result.value(QStringLiteral("downlink")).toInteger();
             stats.cpuReport = result.value(QStringLiteral("cpuReport")).toString();
             const QJsonObject outbounds = result.value(QStringLiteral("outbounds")).toObject();
             for (auto it = outbounds.begin(); it != outbounds.end(); ++it) stats.outbounds.insert(it.key(), it.value().toInteger());
             done(stats, error);
         });
}

void CoreClient::delay(const QString &config, const QString &url, int timeoutMs, const QString &httpMethod, int mode,
                       std::function<void(qint64, const QString &)> done)
{
    const QJsonObject params{
        {QStringLiteral("config"), config},
        {QStringLiteral("url"), url},
        {QStringLiteral("timeoutMs"), timeoutMs},
        {QStringLiteral("httpMethod"), httpMethod},
        {QStringLiteral("mode"), mode},
    };
    call(QStringLiteral("delay"), params, timeoutMs + 5'000, [done](const QJsonObject &result, const QString &error) {
        done(error.isEmpty() ? result.value(QStringLiteral("ms")).toInteger(-1) : -1, error);
    });
}

void CoreClient::geo(const QString &profileId, const QString &geoipUrl, const QString &geositeUrl, const QString &userAgent, const QString &dir,
                     const QString &assetDir, const QString &proxy, std::function<void(const QString &, const QString &)> done)
{
    QJsonObject params{
        {QStringLiteral("profileId"), profileId},
        {QStringLiteral("geoipUrl"), geoipUrl},
        {QStringLiteral("geositeUrl"), geositeUrl},
        {QStringLiteral("userAgent"), userAgent},
        {QStringLiteral("dir"), dir},
        {QStringLiteral("assetDir"), assetDir},
    };
    if (!proxy.isEmpty()) params.insert(QStringLiteral("proxy"), proxy);
    call(QStringLiteral("geo"), params, 400'000, [done](const QJsonObject &result, const QString &error) {
        done(result.value(QStringLiteral("dir")).toString(), error);
    });
}

void CoreClient::renewService()
{
#ifndef Q_OS_WIN
    if (m_viaService && !m_hold) hold();
#endif
}

void CoreClient::pingService(int timeoutMs, std::function<void(bool)> done)
{
    exchange(QByteArrayLiteral("{\"id\":0,\"method\":\"version\"}\n"), timeoutMs,
             [done](const QByteArray &line, const QString &error) { done(error.isEmpty() && line.contains("\"result\"")); });
}

void CoreClient::shutdown()
{
#ifndef Q_OS_WIN
    // Closing it stops the tunnel the service runs for this app.
    releaseHold();
#endif
    if (!m_process) return;
    disconnect(m_process, nullptr, this, nullptr);
    if (m_process->state() != QProcess::NotRunning) {
        m_process->closeWriteChannel();
        if (!m_process->waitForFinished(3'000)) m_process->kill();
    }
    const auto ids = m_pending.keys();
    for (qint64 id : ids) finish(id, {}, QStringLiteral("core stopped"));
    delete m_process;
    m_process = nullptr;
}

}  // namespace limcore
