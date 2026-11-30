#include "core/SleepWatch.h"

#include "core/AppLog.h"

#include <QDateTime>
#include <QPointer>

#ifdef Q_OS_WIN
#include <windows.h>
#include <powrprof.h>
#endif
#ifdef Q_OS_LINUX
#include <QDBusConnection>
#endif

namespace limcore {

namespace {
/** Two resume notices this close without a sleep between them are one wake (Windows sends two kinds). */
constexpr qint64 SameWakeMs = 10'000;

#ifdef Q_OS_WIN
ULONG CALLBACK powerNotice(PVOID context, ULONG type, PVOID)
{
    // Called on a system thread: hand over to the watch's own.
    auto *watch = static_cast<SleepWatch *>(context);
    if (type == PBT_APMSUSPEND)
        QMetaObject::invokeMethod(watch, &SleepWatch::systemSleeping, Qt::QueuedConnection);
    else if (type == PBT_APMRESUMEAUTOMATIC || type == PBT_APMRESUMESUSPEND)
        QMetaObject::invokeMethod(watch, &SleepWatch::systemResumed, Qt::QueuedConnection);
    return ERROR_SUCCESS;
}
#endif
}  // namespace

SleepWatch::SleepWatch(QObject *parent) : QObject(parent), clock([] { return QDateTime::currentMSecsSinceEpoch(); })
{
    connect(&m_timer, &QTimer::timeout, this, &SleepWatch::tick);
}

SleepWatch::~SleepWatch() { stop(); }

void SleepWatch::start()
{
    stop();
    m_lastTick = clock();
    m_timer.start(tickMs);
#ifdef Q_OS_WIN
    // A callback, not a window message: LimCore often has no visible window (tray), and Qt's
    // internal windows are message-only ones, which get no broadcasts.
    DEVICE_NOTIFY_SUBSCRIBE_PARAMETERS params{powerNotice, this};
    HPOWERNOTIFY handle = nullptr;
    if (PowerRegisterSuspendResumeNotification(DEVICE_NOTIFY_CALLBACK, &params, &handle) == ERROR_SUCCESS) m_registration = handle;
    else AppLog::i(QStringLiteral("sleep notices unavailable, only the timer notices sleep"), AppLog::Tag::Init);
#endif
#ifdef Q_OS_LINUX
    const bool subscribed = QDBusConnection::systemBus().connect(QStringLiteral("org.freedesktop.login1"), QStringLiteral("/org/freedesktop/login1"),
                                                                 QStringLiteral("org.freedesktop.login1.Manager"), QStringLiteral("PrepareForSleep"), this,
                                                                 SLOT(onPrepareForSleep(bool)));
    if (subscribed) m_registration = this;
    else AppLog::i(QStringLiteral("logind isn't reachable, only the timer notices sleep"), AppLog::Tag::Init);
#endif
}

void SleepWatch::stop()
{
    m_timer.stop();
    if (!m_registration) return;
#ifdef Q_OS_WIN
    PowerUnregisterSuspendResumeNotification(static_cast<HPOWERNOTIFY>(m_registration));
#endif
#ifdef Q_OS_LINUX
    QDBusConnection::systemBus().disconnect(QStringLiteral("org.freedesktop.login1"), QStringLiteral("/org/freedesktop/login1"),
                                            QStringLiteral("org.freedesktop.login1.Manager"), QStringLiteral("PrepareForSleep"), this,
                                            SLOT(onPrepareForSleep(bool)));
#endif
    m_registration = nullptr;
}

void SleepWatch::onPrepareForSleep(bool sleeping)
{
    if (sleeping) systemSleeping();
    else systemResumed();
}

void SleepWatch::systemSleeping()
{
    if (m_sleeping) return;
    m_sleeping = true;
    AppLog::i(QStringLiteral("the system is going to sleep"), AppLog::Tag::Init);
    emit aboutToSleep();
}

void SleepWatch::systemResumed()
{
    if (!m_sleeping && m_lastWakeAt > 0 && clock() - m_lastWakeAt < SameWakeMs) return;
    wake("system notice");
}

void SleepWatch::tick()
{
    const qint64 now = clock();
    const qint64 gap = now - m_lastTick;
    const bool wokeSinceLastTick = m_lastWakeAt >= m_lastTick;
    m_lastTick = now;
    if (gap > gapMs && !wokeSinceLastTick) {
        AppLog::i(QStringLiteral("the timer missed %1 s").arg(gap / 1000), AppLog::Tag::Init);
        wake("timer gap");
    }
}

void SleepWatch::wake(const char *how)
{
    m_sleeping = false;
    m_lastWakeAt = clock();
    m_lastTick = qMax(m_lastTick, m_lastWakeAt);
    ++m_wake;
    AppLog::i(QStringLiteral("the system woke up (%1), wake %2").arg(QLatin1String(how)).arg(m_wake), AppLog::Tag::Init);
    emit woke(m_wake, m_lastWakeAt);
}

}  // namespace limcore
