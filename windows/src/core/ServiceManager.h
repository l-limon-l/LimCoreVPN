#pragma once

#include <QObject>
#include <functional>

namespace limcore {

class CoreClient;

/**
 * The LimCore service (limcore-core.exe -service, LimCoreService): whether it is installed,
 * running and as new as the core this app ships; installing, updating and removing it (each
 * asks for administrator rights once, through UAC). On Linux it is the systemd unit
 * limcore.service, set up through pkexec (../linux/src/ServiceManager.cpp).
 */
class ServiceManager : public QObject {
    Q_OBJECT
    Q_PROPERTY(State state READ state NOTIFY stateChanged)
    Q_PROPERTY(bool busy READ busy NOTIFY busyChanged)

public:
    enum class State { Unknown, NotInstalled, Running, NeedsUpdate, Stopped };
    Q_ENUM(State)

    explicit ServiceManager(CoreClient *core, QObject *parent = nullptr);

    State state() const { return m_state; }
    bool busy() const { return m_busy; }
    /** Why the last install/uninstall failed, for the user (empty: no reason known). */
    QString lastError() const { return m_lastError; }

    static bool isInstalled();
    /** The installed core differs from the one this app ships (the app was updated). */
    static bool isOutdated();

    /** Checks the service and, if it answers, points the core client at it. */
    Q_INVOKABLE void refresh();
    /** Copies the core into Program Files and registers the service (UAC prompt). */
    Q_INVOKABLE void install();
    Q_INVOKABLE void uninstall();
    /** A3.4: stop the service (kill it if it doesn't stop in time) and start it again, with
     *  administrator rights. resetFinished tells how it went. */
    Q_INVOKABLE void reset();
    enum class ResetOutcome { Done, Forced, Refused, Failed };
    Q_ENUM(ResetOutcome)

signals:
    void stateChanged();
    void busyChanged();
    /** After install/uninstall; false if it failed or UAC was declined. */
    void finished(bool ok);
    void resetFinished(ResetOutcome outcome);

private:
    void setState(State state);
    void setBusy(bool busy);
    /** Runs limcore-core.exe with [args] as administrator; [done] gets its exit code, -1 if it didn't run (refused). */
    void runElevated(const QString &args, std::function<void(int code)> done);

    CoreClient *m_core;
    State m_state = State::Unknown;
    bool m_busy = false;
    QString m_lastError;
};

}  // namespace limcore
