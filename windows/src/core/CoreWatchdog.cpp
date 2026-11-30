#include "core/CoreWatchdog.h"

#include "core/AppLog.h"

#include <QDateTime>
#include <QHostAddress>
#include <QNetworkProxy>
#include <QTcpSocket>
#include <memory>

namespace limcore {

namespace {
// A host that can't exist (RFC 2606): even a core that took the request as a proxy one would have nowhere to send it.
const QByteArray Probe = QByteArrayLiteral("GET / HTTP/1.1\r\nHost: limcore-watch.invalid\r\nConnection: close\r\n\r\n");
}  // namespace

void CoreWatchdog::probeOnce(QObject *context, int port, int timeoutMs, std::function<void(bool)> done)
{
    auto *socket = new QTcpSocket(context);
    socket->setProxy(QNetworkProxy::NoProxy);
    auto finished = std::make_shared<bool>(false);
    auto finish = [socket, finished, done](bool answered) {
        if (*finished) return;
        *finished = true;
        socket->disconnect();
        socket->abort();
        socket->deleteLater();
        done(answered);
    };
    QObject::connect(socket, &QTcpSocket::connected, socket, [socket] { socket->write(Probe); });
    QObject::connect(socket, &QTcpSocket::readyRead, socket, [finish] { finish(true); });
    QObject::connect(socket, &QTcpSocket::errorOccurred, socket, [finish] { finish(false); });
    QObject::connect(socket, &QTcpSocket::disconnected, socket, [finish] { finish(false); });
    QTimer::singleShot(timeoutMs, socket, [finish] { finish(false); });
    socket->connectToHost(QHostAddress::LocalHost, quint16(port));
}

CoreWatchdog::CoreWatchdog(QObject *parent) : QObject(parent)
{
    m_timer.setSingleShot(true);
    connect(&m_timer, &QTimer::timeout, this, &CoreWatchdog::probe);
    m_answerTimer.setSingleShot(true);
    connect(&m_answerTimer, &QTimer::timeout, this, [this] { finishProbe(false); });
    bool ok = false;
    const int hang = qEnvironmentVariableIntValue("LIMCORE_DEBUG_CORE_HANG", &ok);
    if (ok && hang >= 0) simulateHangAfterMs = hang * 1000;
}

CoreWatchdog::~CoreWatchdog() { stop(); }

void CoreWatchdog::start(int port)
{
    stop();
    if (port <= 0) return;
    m_port = port;
    // The first probe soon: until the core answers once nothing is counted, and the sooner it
    // does, the sooner a hang right after connecting is noticed.
    m_timer.start(qMin(retryInterval, interval));
}

void CoreWatchdog::stop()
{
    ++m_generation;
    m_timer.stop();
    m_answerTimer.stop();
    if (m_socket) {
        m_socket->disconnect(this);
        m_socket->abort();
        m_socket->deleteLater();
    }
    m_port = 0;
    m_failures = 0;
    m_armed = false;
    m_armedAt = 0;
}

void CoreWatchdog::probe()
{
    if (m_port <= 0) return;
    m_answerTimer.start(answerTimeout);
    if (m_armed && simulateHangAfterMs >= 0 && QDateTime::currentMSecsSinceEpoch() - m_armedAt >= simulateHangAfterMs) return;
    auto *socket = new QTcpSocket(this);
    // Straight to the core, never through the system proxy the core itself may be.
    socket->setProxy(QNetworkProxy::NoProxy);
    m_socket = socket;
    const quint64 generation = m_generation;
    auto current = [this, socket, generation] { return generation == m_generation && m_socket == socket; };
    connect(socket, &QTcpSocket::connected, this, [socket, current] {
        if (current()) socket->write(Probe);
    });
    connect(socket, &QTcpSocket::readyRead, this, [this, socket, current] {
        if (current() && socket->bytesAvailable() > 0) finishProbe(true);
    });
    // Refused, reset or closed without a byte: a failure (bytes that came first were counted already).
    connect(socket, &QTcpSocket::errorOccurred, this, [this, current] {
        if (current()) finishProbe(false);
    });
    connect(socket, &QTcpSocket::disconnected, this, [this, current] {
        if (current()) finishProbe(false);
    });
    socket->connectToHost(QHostAddress::LocalHost, quint16(m_port));
}

void CoreWatchdog::finishProbe(bool answered)
{
    m_answerTimer.stop();
    if (m_socket) {
        QTcpSocket *socket = m_socket;
        m_socket.clear();
        socket->disconnect(this);
        socket->abort();
        socket->deleteLater();
    }
    if (m_port <= 0) return;
    if (answered) {
        if (!m_armed) {
            m_armed = true;
            m_armedAt = QDateTime::currentMSecsSinceEpoch();
        } else if (m_failures > 0) {
            AppLog::i(QStringLiteral("core watchdog: 127.0.0.1:%1 answers again after %2 failed checks").arg(m_port).arg(m_failures), AppLog::Tag::Core);
        }
        m_failures = 0;
        m_timer.start(interval);
        return;
    }
    if (!m_armed) {
        // Still starting: keep asking, nothing counts yet.
        m_timer.start(retryInterval);
        return;
    }
    ++m_failures;
    AppLog::i(QStringLiteral("core watchdog: no answer from 127.0.0.1:%1 (%2 of %3)").arg(m_port).arg(m_failures).arg(failuresToTrip), AppLog::Tag::Core);
    if (m_failures < failuresToTrip) {
        m_timer.start(retryInterval);
        return;
    }
    const int port = m_port;
    stop();
    emit hung(port);
}

}  // namespace limcore
