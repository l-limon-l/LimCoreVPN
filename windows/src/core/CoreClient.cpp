#include "core/CoreClient.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"

#include <QCryptographicHash>
#include <QElapsedTimer>
#include <QFile>
#include <QFileInfo>
#include <QUuid>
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
    : QObject(parent), m_clientId(QUuid::createUuid().toString(QUuid::Id128)), m_exe(AppPaths::coreExe()), m_workDir(AppPaths::coreDir())
{
    connect(&m_heartbeat, &QTimer::timeout, this, &CoreClient::beat);
}

namespace {
QString fileSha256(const QString &path)
{
    QFile f(path);
    if (!f.open(QIODevice::ReadOnly)) return {};
    QCryptographicHash hash(QCryptographicHash::Sha256);
    hash.addData(&f);
    return QString::fromLatin1(hash.result().toHex());
}
}  // namespace

void CoreClient::sayHello()
{
    if (!m_viaService) return;
    if (build.isNull()) build = fileSha256(m_exe);
    const QJsonObject params{{QStringLiteral("client"), m_clientId}, {QStringLiteral("build"), build}};
    call(QStringLiteral("hello"), params, 5'000, [this](const QJsonObject &result, const QString &error) {
        if (!m_viaService) return;
        if (error.startsWith(QLatin1String("unknown method"))) {
            // An older service: no heartbeats, its request watchdog (and on Linux the hold) as before.
            m_pulses = false;
            m_heartbeat.stop();
            AppLog::i(QStringLiteral("the service doesn't take heartbeats (an older version)"), AppLog::Tag::Service);
            return;
        }
        if (!error.isEmpty()) return AppLog::e(QStringLiteral("hello to the service: ") + error, AppLog::Tag::Service);
        m_serviceElevated = result.value(QStringLiteral("elevated")).toBool(true);
        // Events from before this hello are not this app's business.
        m_eventSeq = quint64(result.value(QStringLiteral("seq")).toInteger());
        m_pulses = true;
        m_beatFailures = 0;
        m_heartbeat.start(heartbeatMs);
        if (!m_serviceElevated) AppLog::e(QStringLiteral("the service runs without administrator rights"), AppLog::Tag::Service);
        if (result.value(QStringLiteral("restarting")).toBool()) {
            AppLog::i(QStringLiteral("the service restarts into the updated core"), AppLog::Tag::Service);
            m_heartbeat.stop();
            waitForRestart();
        }
    });
}

void CoreClient::waitForRestart()
{
    // First the old service goes away, then the new one answers; each within restartPolls polls.
    struct Wait {
        int polls = 0;
        bool gone = false;
        QElapsedTimer clock;
        std::function<void()> poll;
    };
    auto wait = std::make_shared<Wait>();
    wait->clock.start();
    wait->poll = [this, wait] {
        pingService(qMax(200, restartPollMs), [this, wait](bool reachable) {
            if (!reachable && !wait->gone) {
                wait->gone = true;
                wait->polls = 0;
            } else if (reachable && wait->gone) {
                const qint64 ms = wait->clock.elapsed();
                AppLog::i(QStringLiteral("reconnected to the service in %1 ms").arg(ms), AppLog::Tag::Service);
                wait->poll = nullptr;
                emit serviceRestarted(true, ms);
                return sayHello();
            }
            if (++wait->polls >= restartPolls) {
                AppLog::e(wait->gone ? QStringLiteral("the service didn't come back after its restart") : QStringLiteral("the service didn't restart"),
                          AppLog::Tag::Service);
                wait->poll = nullptr;
                emit serviceRestarted(false, wait->clock.elapsed());
                return;
            }
            QTimer::singleShot(restartPollMs, this, [wait] { if (wait->poll) wait->poll(); });
        });
    };
    QTimer::singleShot(restartPollMs, this, [wait] { if (wait->poll) wait->poll(); });
}

void CoreClient::beat()
{
    if (!m_viaService || !m_pulses || m_beatPending) return;
    m_beatPending = true;
    const QJsonObject params{{QStringLiteral("client"), m_clientId}, {QStringLiteral("seq"), qint64(m_eventSeq)}};
    call(QStringLiteral("heartbeat"), params, 5'000, [this](const QJsonObject &result, const QString &error) {
        m_beatPending = false;
        if (!m_viaService || !m_pulses) return;
        if (!error.isEmpty()) {
            // Twice in a row, once: a single slow answer (a busy machine) is no verdict.
            if (++m_beatFailures == 2) {
                const bool hung = error == ServiceTimeoutError;
                AppLog::e(QStringLiteral("heartbeat: ") + error, AppLog::Tag::Service);
                emit serviceLost(hung, error);
            }
            return;
        }
        if (m_beatFailures >= 2) AppLog::i(QStringLiteral("the service answers heartbeats again"), AppLog::Tag::Service);
        m_beatFailures = 0;
        m_eventSeq = quint64(result.value(QStringLiteral("seq")).toInteger(qint64(m_eventSeq)));
        for (const auto &v : result.value(QStringLiteral("events")).toArray()) {
            const QJsonObject e = v.toObject();
            const QString kind = e.value(QStringLiteral("kind")).toString();
            const QString detail = e.value(QStringLiteral("detail")).toString();
            AppLog::i(QStringLiteral("service event %1: %2").arg(kind, detail), AppLog::Tag::Service);
            emit serviceEvent(kind, detail);
        }
    });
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
    m_heartbeat.stop();
    m_pulses = false;
    m_serviceElevated = true;
    emit viaServiceChanged();
    if (enabled) sayHello();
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
    QTimer::singleShot(timeoutMs, this, [complete] { complete({}, ServiceTimeoutError); });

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
            complete({}, ServiceUnavailableError + socket->errorString());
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
             stats.dnsAnswered = result.value(QStringLiteral("dnsAnswered")).toInteger();
             stats.dnsFailed = result.value(QStringLiteral("dnsFailed")).toInteger();
             stats.memory = result.value(QStringLiteral("memory")).toInteger();
             const QJsonObject outbounds = result.value(QStringLiteral("outbounds")).toObject();
             for (auto it = outbounds.begin(); it != outbounds.end(); ++it) stats.outbounds.insert(it.key(), it.value().toInteger());
             const auto uploaded = result.value(QStringLiteral("outboundUplink")).toObject();
             for (auto it = uploaded.begin(); it != uploaded.end(); ++it) stats.outboundUplink.insert(it.key(), it.value().toInteger());
             done(stats, error);
         });
}

void CoreClient::delay(const QString &config, const QString &url, int timeoutMs, const QString &httpMethod, int mode,
                       std::function<void(qint64, const QString &)> done, bool everyAddress)
{
    QJsonObject params{
        {QStringLiteral("config"), config},
        {QStringLiteral("url"), url},
        {QStringLiteral("timeoutMs"), timeoutMs},
        {QStringLiteral("httpMethod"), httpMethod},
        {QStringLiteral("mode"), mode},
    };
    if (everyAddress) params.insert(QStringLiteral("everyAddress"), true);
    // The name's lookup comes before the measurement: up to 4 s more.
    call(QStringLiteral("delay"), params, timeoutMs + (everyAddress ? 9'000 : 5'000), [done](const QJsonObject &result, const QString &error) {
        done(error.isEmpty() ? result.value(QStringLiteral("ms")).toInteger(-1) : -1, error);
    });
}

void CoreClient::tunTemplate(const QString &optionsConfig, std::function<void(const QString &, const QString &)> done)
{
    call(QStringLiteral("tunTemplate"), {{QStringLiteral("config"), optionsConfig}}, 10'000, [done](const QJsonObject &result, const QString &error) {
        done(result.value(QStringLiteral("config")).toString(), error);
    });
}

void CoreClient::serverPing(bool icmp, const QString &host, int port, int timeoutMs, std::function<void(qint64, const QString &)> done)
{
    QJsonObject params{{QStringLiteral("host"), host}, {QStringLiteral("timeoutMs"), timeoutMs}};
    if (!icmp) params.insert(QStringLiteral("port"), port);
    call(icmp ? QStringLiteral("icmp") : QStringLiteral("tcping"), params, timeoutMs + 9'000, [done](const QJsonObject &result, const QString &error) {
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
    // The service may have restarted while the machine slept: hello again (heartbeats, its rights).
    sayHello();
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
