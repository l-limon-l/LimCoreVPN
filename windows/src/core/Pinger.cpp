#include "core/Pinger.h"

#include "core/AppLog.h"

#include <QElapsedTimer>
#include <QHostAddress>
#include <QProcess>
#include <QRegularExpression>
#include <QTcpSocket>
#include <QTimer>
#include <memory>

namespace limcore {

Pinger::Pinger(Settings &settings, ConnectionOptions &options, CoreClient &core, QObject *parent)
    : QObject(parent), m_settings(settings), m_options(options), m_core(core)
{
}

Pinger::~Pinger()
{
    // Tests still running when the app quits: killing ping.exe or aborting a socket reports a
    // result, and nobody is left to take it.
    for (QProcess *process : findChildren<QProcess *>(Qt::FindDirectChildrenOnly)) {
        process->disconnect();
        process->kill();
        process->waitForFinished(1000);
    }
    for (QTcpSocket *socket : findChildren<QTcpSocket *>(Qt::FindDirectChildrenOnly)) {
        socket->disconnect();
        socket->abort();
    }
}

void Pinger::delay(const Profile &profile, std::function<void(qint64)> done)
{
    QStringList members = XrayConfigBuilder::balancerMembers(profile);
    if (members.isEmpty()) members << QString();
    struct State {
        qsizetype left;
        qint64 best = Failed;
    };
    auto state = std::make_shared<State>(State{members.size()});
    for (const QString &member : members) {
        schedule(profile.id, [this, profile, member, state, done](std::function<void()> release) {
            measure(profile, member, [state, done, release](qint64 ms) {
                release();
                if (ms != Failed && (state->best == Failed || ms < state->best)) state->best = ms;
                if (--state->left == 0) done(state->best);
            });
        });
    }
}

void Pinger::cancelQueued(const QSet<QString> &ids)
{
    std::erase_if(m_queue, [&](const Pending &pending) { return ids.contains(pending.id); });
}

void Pinger::schedule(const QString &profileId, Job job)
{
    if (profileId.isEmpty()) m_health.push_back(std::move(job));
    else m_queue.push_back({profileId, std::move(job)});
    runQueued();
}

void Pinger::runQueued()
{
    while (m_active < parallel() && (!m_health.empty() || !m_queue.empty())) {
        Job job;
        if (!m_health.empty()) {
            job = std::move(m_health.front());
            m_health.pop_front();
        } else {
            job = std::move(m_queue.front().job);
            m_queue.pop_front();
        }
        ++m_active;
        auto released = std::make_shared<bool>(false);
        job([this, released] {
            if (*released) return;
            *released = true;
            --m_active;
            QMetaObject::invokeMethod(this, &Pinger::runQueued, Qt::QueuedConnection);
        });
    }
}

int Pinger::parallel() const
{
    return qBound(1, m_settings.number(QStringLiteral("ping_concurrency")), MaxParallel);
}

void Pinger::probe(const Profile &profile, std::function<void(qint64)> done)
{
    schedule({}, [this, profile, done](std::function<void()> release) {
        measure(profile, {}, [done, release](qint64 ms) {
            release();
            done(ms);
        }, true);
    });
}

void Pinger::measure(const Profile &profile, const QString &member, std::function<void(qint64)> done, bool probe)
{
    const int timeoutMs = m_settings.number(QStringLiteral("ping_timeout")) * 1000;
    const QString type = probe ? QStringLiteral("PROXY_GET") : m_settings.text(QStringLiteral("ping_type_user"));
    // A bulk test can span thousands of servers. Avoid a file write and a
    // model insertion for every handshake, and keep endpoint names out of logs.
    auto report = [type, probe, done](qint64 ms, const QString &error) {
        const auto result = !error.isEmpty() || ms < 0 ? Failed : qMax<qint64>(1, ms);
        if (probe && result == Failed) AppLog::e(type + QStringLiteral(" health check failed"), AppLog::Tag::Ping);
        done(result);
    };
    if (type == QLatin1String("TCP") || type == QLatin1String("ICMP")) {
        const auto server = XrayConfigBuilder::serverOf(profile, member);
        if (!server) return report(Failed, QStringLiteral("no server address"));
        // Hysteria2 and WireGuard servers listen on UDP only: a TCP handshake would always fail.
        const bool useIcmp = type == QLatin1String("ICMP") || XrayConfigBuilder::isUdpServer(profile, member);
        const QString host = server->first;
        const int port = server->second;
        auto local = [this, useIcmp, host, port, timeoutMs, report] {
            if (useIcmp) icmp(host, timeoutMs, report);
            else tcp(host, port, timeoutMs, report);
        };
        if (m_localPings) return local();
        // The core pings past a running tunnel; the app's own sockets would go into it.
        m_core.serverPing(useIcmp, host, port, timeoutMs, [this, local, report](qint64 ms, const QString &error) {
            if (CoreClient::isUnknownMethod(error)) {
                m_localPings = true;
                return local();
            }
            report(ms, error);
        });
        return;
    }
    const QString config = XrayConfigBuilder::applyTweaks(XrayConfigBuilder::buildForDelayTest(profile, member), m_options.configTweaks(nullptr, true));
    const QString mode = m_settings.text(QStringLiteral("ping_mode"));
    const int libcoreMode = mode == QLatin1String("SINGLE") ? 0 : mode == QLatin1String("KEEP_ALIVE") ? 2 : 1;
    m_core.delay(config, m_settings.text(QStringLiteral("ping_url")), timeoutMs,
                 type == QLatin1String("PROXY_HEAD") ? QStringLiteral("HEAD") : QStringLiteral("GET"), libcoreMode, report, true);
}

void Pinger::tcp(const QString &host, int port, int timeoutMs, std::function<void(qint64, const QString &)> done)
{
    auto *socket = new QTcpSocket(this);
    auto timer = std::make_shared<QElapsedTimer>();
    auto finished = std::make_shared<bool>(false);
    auto finish = [socket, finished, done](qint64 ms, const QString &error) {
        if (*finished) return;
        *finished = true;
        socket->abort();
        socket->deleteLater();
        done(ms, error);
    };
    // The handshake alone is timed: the name is looked up first.
    connect(socket, &QTcpSocket::stateChanged, socket, [timer](QAbstractSocket::SocketState state) {
        if (state == QAbstractSocket::ConnectingState) timer->start();
    });
    connect(socket, &QTcpSocket::connected, socket, [timer, finish] { finish(qMax<qint64>(1, timer->elapsed()), {}); });
    connect(socket, &QTcpSocket::errorOccurred, socket, [socket, finish] { finish(Failed, socket->errorString()); });
    QTimer::singleShot(timeoutMs, socket, [finish] { finish(Failed, QStringLiteral("timed out")); });
    socket->connectToHost(host, quint16(port));
}

qint64 Pinger::echoTime(const QByteArray &output)
{
    // Match milliseconds, not a byte count or a TTL. Linux reports fractions
    // and may use a decimal comma. ping.exe can return "мс" in CP866.
    static const QRegularExpression time(QStringLiteral(R"([=<]\s*(\d+(?:[.,]\d+)?)\s*(?:ms|\x{AC}\x{E1}|мс))"),
                                         QRegularExpression::CaseInsensitiveOption);
    auto match = time.match(QString::fromLatin1(output));
    if (!match.hasMatch()) match = time.match(QString::fromUtf8(output));
    if (!match.hasMatch()) return Failed;
    bool ok = false;
    const auto value = match.captured(1).replace(QLatin1Char(','), QLatin1Char('.')).toDouble(&ok);
    return ok && value <= 600000 ? qMax<qint64>(1, qRound64(value)) : Failed;
}

void Pinger::icmp(const QString &host, int timeoutMs, std::function<void(qint64, const QString &)> done)
{
    // An older core only. One echo via ping ("время=12мс" / "time=12ms", "<1ms"; Linux "time=12.3 ms").
    auto *process = new QProcess(this);
    process->setProcessChannelMode(QProcess::MergedChannels);
    connect(process, &QProcess::finished, process, [process, done] {
        const QByteArray raw = process->readAll().trimmed();
        process->deleteLater();
        const auto ms = echoTime(raw);
        if (ms != Failed) return done(ms, {});
        done(Failed, raw.isEmpty() ? QStringLiteral("no reply") : QString::fromLocal8Bit(raw.split('\n').last()).trimmed());
    });
    connect(process, &QProcess::errorOccurred, process, [process, done](QProcess::ProcessError error) {
        if (error != QProcess::FailedToStart) return;
        process->deleteLater();
        done(Failed, process->errorString());
    });
#ifdef Q_OS_WIN
    process->start(QStringLiteral("ping"), {QStringLiteral("-n"), QStringLiteral("1"), QStringLiteral("-w"), QString::number(timeoutMs), host});
#else
    process->start(QStringLiteral("ping"), {QStringLiteral("-n"), QStringLiteral("-c"), QStringLiteral("1"), QStringLiteral("-W"),
                                            QString::number(qMax(1, timeoutMs / 1000)), host});
#endif
}

}  // namespace limcore
