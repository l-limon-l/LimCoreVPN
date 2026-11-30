#pragma once

#include <QObject>
#include <QPointer>
#include <QTimer>
#include <functional>

class QTcpSocket;

namespace limcore {

/**
 * Notices a core that hangs without exiting (docs/happ-spec/happ-desktop.md A2). While a
 * connection is up it probes the core's local inbound on 127.0.0.1: a direct TCP connection
 * (never through the system proxy) and a plain "GET /" to a made-up host. Any bytes back mean
 * the core is alive: its SOCKS and HTTP inbounds refuse that request at once (400 or 407,
 * native/libcore/watchprobe_test.go) without sending anything out. Every [interval] while the
 * core answers, after a failure every [retryInterval]; [failuresToTrip] failures in a row emit
 * hung(). Failures count only once the core has answered once (it may still be starting).
 */
class CoreWatchdog : public QObject {
    Q_OBJECT

public:
    explicit CoreWatchdog(QObject *parent = nullptr);
    ~CoreWatchdog() override;

    int interval = 15000;
    int retryInterval = 3000;
    int answerTimeout = 3000;
    int failuresToTrip = 3;
    /** LIMCORE_DEBUG_CORE_HANG: seconds after the first answer from which every probe counts as failed. */
    int simulateHangAfterMs = -1;

    /** One probe of 127.0.0.1:[port]: whether any bytes came back within [timeoutMs]. */
    static void probeOnce(QObject *context, int port, int timeoutMs, std::function<void(bool answered)> done);

    /** Starts probing [port] (a new connection); 0 or less stops. */
    void start(int port);
    void stop();
    bool active() const { return m_port > 0; }
    bool armed() const { return m_armed; }
    int port() const { return m_port; }
    int failures() const { return m_failures; }

signals:
    /** [failuresToTrip] probes in a row got no answer from 127.0.0.1:[port]. Probing has stopped. */
    void hung(int port);

private:
    void probe();
    void finishProbe(bool answered);

    QTimer m_timer;
    QTimer m_answerTimer;
    QPointer<QTcpSocket> m_socket;
    int m_port = 0;
    int m_failures = 0;
    bool m_armed = false;
    qint64 m_armedAt = 0;
    quint64 m_generation = 0;
};

}  // namespace limcore
