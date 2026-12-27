#pragma once

#include <QHash>
#include <QJsonObject>
#include <QObject>
#include <QProcess>
#include <QTimer>
#include <QStringList>
#include <functional>

class QLocalSocket;

namespace limcore {

/** Traffic counters of the running core, in bytes since it started. */
struct CoreStats {
    bool running = false;
    qint64 uplink = 0;
    qint64 downlink = 0;
    QHash<QString, qint64> outbounds;
    /** Uploaded part of each combined counter. Empty on older services. */
    QHash<QString, qint64> outboundUplink;
    /** The core's report of a busy minute with little traffic (cpuwatch.go), given once. */
    QString cpuReport;
    /** DNS queries through the tunnel answered / unanswered since the core started (A4). */
    qint64 dnsAnswered = 0;
    qint64 dnsFailed = 0;
    /** The core process's working set / resident memory in bytes (B11), 0 from an older core. */
    qint64 memory = 0;
};

/**
 * The native core (limcore-core.exe: Xray-core via native/libcore). Two ways to reach it:
 * - the LimCore service (named pipe \\.\pipe\limcore, one request per connection), which runs
 *   as SYSTEM and so can set up a TUN without the app having administrator rights (as Happ's
 *   happd does);
 * - otherwise a child process driven over stdin/stdout with one JSON object per line, started
 *   on first use and restarted if it dies; it exits when the app closes its stdin.
 * Every call is asynchronous and answers on the thread the client lives on.
 */
class CoreClient : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool viaService READ viaService NOTIFY viaServiceChanged)
    Q_PROPERTY(QString xrayVersion READ xrayVersion NOTIFY xrayVersionChanged)

public:
    /** The result object, or an error message (then the result is empty). */
    using Reply = std::function<void(const QJsonObject &result, const QString &error)>;
    using Done = std::function<void(const QString &error)>;

    explicit CoreClient(QObject *parent = nullptr);
    ~CoreClient() override;

    /** The child process to run (default: AppPaths::coreExe()) and its working directory. */
    void setExecutable(const QString &exe, const QString &workDir);
    /** The service's pipe name (tests use their own). */
    void setPipeName(const QString &name) { m_pipeName = name; }
    QString pipeName() const { return m_pipeName; }

    bool viaService() const { return m_viaService; }
    /** Switches to (or away from) the service; a running child process is ended. */
    void useService(bool enabled);
    /** Where the running core writes Xray's logs (the service has its own folder). */
    QString logsDir() const;
    QString xrayVersion() const { return m_xrayVersion; }

    void call(const QString &method, QJsonObject params, int timeoutMs, Reply reply);

    void setup(const QString &assetDir, Done done);
    void start(const QString &config, Done done);
    void stop(Done done);
    void check(const QString &config, Done done);
    void stats(const QStringList &tags, std::function<void(const CoreStats &, const QString &error)> done);
    /** Delay in ms of HTTP requests to [url] through a temporary core running [config]. */
    /** With [everyAddress] each address of the server's name is measured, the best counts. */
    void delay(const QString &config, const QString &url, int timeoutMs, const QString &httpMethod, int mode,
               std::function<void(qint64 ms, const QString &error)> done, bool everyAddress = false);
    /**
     * TCP handshake ([icmp] false) or ICMP echo to the server, sent by the core so it bypasses a
     * running tunnel. An older core answers UnknownMethod.
     */
    void serverPing(bool icmp, const QString &host, int port, int timeoutMs, std::function<void(qint64 ms, const QString &error)> done);
    /** The core's default sing-box configuration for [optionsConfig]'s limcoreTun (C4). */
    void tunTemplate(const QString &optionsConfig, std::function<void(const QString &config, const QString &error)> done);
    static bool isUnknownMethod(const QString &error) { return error.startsWith(QLatin1String("unknown method")); }

    /**
     * Downloads a routing profile's geo files (a missing URL takes the bundled file), up to three
     * minutes each, through [proxy] (the running core's SOCKS inbound) if given. The child
     * process saves them to [dir]; the service to its own %ProgramData%\LimCore\geo\<id>. A
     * file that doesn't parse as a geo list leaves the older one. The answer is the folder.
     */
    void geo(const QString &profileId, const QString &geoipUrl, const QString &geositeUrl, const QString &userAgent, const QString &dir,
             const QString &assetDir, const QString &proxy, std::function<void(const QString &folder, const QString &error)> done);

    /**
     * After the system slept: the channel to the service is set up again where it is kept open
     * (Linux: the hold connection, which a restarted service closed); on Windows every request
     * opens its own pipe connection anyway.
     */
    void renewService();
    /** Whether the service answers within [timeoutMs]. */
    static inline const QString ServiceTimeoutError = QStringLiteral("the LimCore service didn't answer in time");
    static inline const QString ServiceUnavailableError = QStringLiteral("LimCore service is not available: ");

    /** Every [heartbeatMs] while the service is in use the app pulses (A3.1); tests shorten it. */
    int heartbeatMs = 2000;
    /** After "restarting": how often and how many times the service is looked for again (A3.2). */
    int restartPollMs = 250;
    int restartPolls = 40;
    /** The SHA-256 of the core this app ships (sent in hello); tests set their own. */
    QString build;
    /** What the service said in hello: whether it has the rights a TUN needs (true until it says otherwise). */
    bool serviceElevated() const { return m_serviceElevated; }
    /** Hello to the service: its version and rights; an older service on a newer file restarts. */
    void sayHello();

    void pingService(int timeoutMs, std::function<void(bool)> done);
    /** Ends the core process (on app exit). */
    void shutdown();

signals:
    void viaServiceChanged();
    void xrayVersionChanged();
    /** An event the service sent with a heartbeat answer (A3.5): shutdown, tunnelStopped, tunnelDied. */
    void serviceEvent(const QString &kind, const QString &detail);
    /** Heartbeats fail twice in a row: [hung] (no answer in time) or the service is gone. */
    void serviceLost(bool hung, const QString &error);
    /** The service restarted itself into the updated core: back after [ms], or not ([ok] false). */
    void serviceRestarted(bool ok, qint64 ms);

private:
    struct Pending {
        Reply reply;
        QTimer *timer = nullptr;
    };
    bool ensureStarted(QString &error);
    void readOutput();
    void processEnded();
    void finish(qint64 id, const QJsonObject &result, const QString &error);
    void exchange(const QByteArray &request, int timeoutMs, std::function<void(const QByteArray &line, const QString &error)> done);
#ifndef Q_OS_WIN
    /**
     * Linux: a connection to the service kept open while the app runs. The service stops the
     * tunnel as soon as it closes, so the VPN never outlives the app (closed, crashed, killed,
     * or a Steam Deck switching to Game Mode and ending the desktop session).
     */
    void hold();
    void releaseHold();
    QLocalSocket *m_hold = nullptr;
#endif

    void beat();
    void waitForRestart();

    QTimer m_heartbeat;
    QString m_clientId;
    quint64 m_eventSeq = 0;
    int m_beatFailures = 0;
    bool m_beatPending = false;
    bool m_pulses = false;
    bool m_serviceElevated = true;
    QProcess *m_process = nullptr;
    QByteArray m_buffer;
    QHash<qint64, Pending> m_pending;
    qint64 m_nextId = 1;
    bool m_viaService = false;
    QString m_xrayVersion;
    QString m_exe;
    QString m_workDir;
#ifdef Q_OS_WIN
    QString m_pipeName = QStringLiteral("limcore");
#else
    // The systemd unit's socket (service_linux.go).
    QString m_pipeName = QStringLiteral("/run/limcore/core.sock");
#endif
};

}  // namespace limcore
