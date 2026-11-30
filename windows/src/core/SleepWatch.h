#pragma once

#include <QObject>
#include <QTimer>
#include <functional>

namespace limcore {

/**
 * Tells when the system goes to sleep and wakes up (docs/happ-spec/happ-desktop.md A1.1).
 * - The system's own notice: Windows' suspend/resume notification (both resume kinds), Linux
 *   logind's PrepareForSleep(true/false) on the system bus.
 * - A gap in a regular timer: more than [gapMs] between two ticks means the machine slept (a
 *   sleep the system didn't announce, Linux without logind). Also caught: the app's own event
 *   loop stalled that long, which is checked the same way and is harmless.
 * Every wake gets a number; a recovery started for an older number gives up.
 */
class SleepWatch : public QObject {
    Q_OBJECT

public:
    explicit SleepWatch(QObject *parent = nullptr);
    ~SleepWatch() override;

    int tickMs = 5000;
    int gapMs = 30000;
    /** Wall-clock milliseconds (tests set their own). */
    std::function<qint64()> clock;

    /** Subscribes to the system's notices and starts the gap timer. */
    void start();
    void stop();

    quint64 lastWake() const { return m_wake; }

    /** The system goes to sleep (from the platform's notice; public for tests). */
    void systemSleeping();
    /** The system woke up (from the platform's notice; public for tests). */
    void systemResumed();
    /** One timer tick (public for tests). */
    void tick();

signals:
    void aboutToSleep();
    /** The system woke up: wake number [id], at [atMs] by clock. */
    void woke(quint64 id, qint64 atMs);

private:
    void wake(const char *how);
    /** logind's PrepareForSleep (Linux; a slot for QDBusConnection::connect). */
    Q_SLOT void onPrepareForSleep(bool sleeping);

    QTimer m_timer;
    qint64 m_lastTick = 0;
    qint64 m_lastWakeAt = 0;
    quint64 m_wake = 0;
    bool m_sleeping = false;
    void *m_registration = nullptr;
};

}  // namespace limcore
