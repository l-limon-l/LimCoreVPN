#pragma once

#include <QObject>
#include <QString>
#include <functional>

namespace limcore {

/**
 * Brings the connection back after the system slept (docs/happ-spec/happ-desktop.md A1.2-1.5).
 * Before sleep it remembers whether a connection was up and to which server; nothing is turned
 * off. After a wake:
 * - stage 1 at once: the service channel is renewed and the tunnel checked; a tunnel that
 *   survived the sleep is kept (no reconnect);
 * - stage 2 three seconds later: otherwise the same server is connected again, up to three
 *   attempts, each checked 15 s × its number later.
 * A newer wake, a stage that comes too late, the user disconnecting or picking another server
 * end the recovery. The connection itself is reached through the hooks below (ConnectionManager
 * sets them; tests use their own).
 */
class SleepRecovery : public QObject {
    Q_OBJECT

public:
    explicit SleepRecovery(QObject *parent = nullptr);

    /** Whether a connection is up (connected or connecting). */
    std::function<bool()> connectionUp = [] { return false; };
    /** Whether the connection is fully established. */
    std::function<bool()> connected = [] { return false; };
    /** The selected server's id. */
    std::function<QString()> selectedId = [] { return QString(); };
    /** Renews the channel to the service (Linux: its hold connection). */
    std::function<void()> renewService = [] {};
    /** Whether the core still runs and its tunnel (or proxy) is still there. */
    std::function<void(std::function<void(bool alive)>)> tunnelAlive = [](std::function<void(bool)> done) { done(false); };
    /** The connection survived: resume its monitoring (statistics, watchdog). */
    std::function<void()> keep = [] {};
    /** Stop whatever runs and connect the selected server again. */
    std::function<void()> reconnect = [] {};
    /** Wall-clock milliseconds. */
    std::function<qint64()> clock;

    int stage1LimitMs = 35'000;
    int stage2DelayMs = 3'000;
    int stage2LimitMs = 33'000;
    int attemptCheckMs = 15'000;
    int maxAttempts = 3;

    /** The system goes to sleep: remember the connection. */
    void sleeping();
    /** The system woke up (SleepWatch::woke). */
    void woke(quint64 id, qint64 atMs);
    /** The user disconnected (or quit): no more attempts. */
    void cancel();
    /** A recovery is under way: a core found stopped then is no error of its own. */
    bool active() const { return m_active; }

signals:
    /** The recovery ended: the connection is up again (or survived), or the attempts ran out. */
    void finished(bool ok);

private:
    void stage1(quint64 id);
    void stage2(quint64 id);
    void attempt(quint64 id, int n);
    bool current(quint64 id) const { return id == m_wake && m_active; }
    void end(bool ok);

    bool m_wasConnected = false;
    bool m_sawSleep = false;
    QString m_profileId;
    quint64 m_wake = 0;
    qint64 m_wakeAt = 0;
    bool m_active = false;
};

}  // namespace limcore
