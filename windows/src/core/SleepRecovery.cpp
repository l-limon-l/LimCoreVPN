#include "core/SleepRecovery.h"

#include "core/AppLog.h"

#include <QDateTime>
#include <QTimer>

namespace limcore {

SleepRecovery::SleepRecovery(QObject *parent) : QObject(parent), clock([] { return QDateTime::currentMSecsSinceEpoch(); }) {}

void SleepRecovery::sleeping()
{
    m_sawSleep = true;
    // Asleep again in the middle of a recovery: it still has to bring the connection back.
    if (m_active) return AppLog::i(QStringLiteral("before sleep: a recovery is under way, it goes on after the wake"), AppLog::Tag::Core);
    m_wasConnected = connectionUp();
    m_profileId = selectedId();
    AppLog::i(m_wasConnected ? QStringLiteral("before sleep: connected, it is kept as it is") : QStringLiteral("before sleep: not connected"), AppLog::Tag::Core);
}

void SleepRecovery::woke(quint64 id, qint64 atMs)
{
    // A wake without a sleep notice (the timer's gap): the connection as it is now is what to keep.
    if (m_active) {
        // A recovery of an earlier wake is under way: what it restores still holds.
        m_wasConnected = true;
    } else if (!m_sawSleep) {
        m_wasConnected = connectionUp();
        m_profileId = selectedId();
    }
    m_sawSleep = false;
    m_wake = id;
    m_wakeAt = atMs;
    m_active = m_wasConnected;
    if (!m_active) return;
    QTimer::singleShot(0, this, [this, id] { stage1(id); });
}

void SleepRecovery::stage1(quint64 id)
{
    if (!current(id)) return;
    if (clock() - m_wakeAt > stage1LimitMs) {
        AppLog::i(QStringLiteral("wake %1: stage 1 cancelled, too late").arg(id), AppLog::Tag::Core);
        return end(false);
    }
    renewService();
    tunnelAlive([this, id](bool alive) {
        if (!current(id)) return;
        if (alive && connected()) {
            AppLog::i(QStringLiteral("wake %1: the tunnel survived the sleep, no reconnect").arg(id), AppLog::Tag::Core);
            m_wasConnected = false;
            keep();
            return end(true);
        }
        AppLog::i(QStringLiteral("wake %1: the tunnel didn't survive the sleep, reconnecting in %2 s").arg(id).arg(stage2DelayMs / 1000), AppLog::Tag::Core);
        QTimer::singleShot(stage2DelayMs, this, [this, id] { stage2(id); });
    });
}

void SleepRecovery::stage2(quint64 id)
{
    if (!current(id)) return;
    if (clock() - m_wakeAt > stage2LimitMs) {
        AppLog::i(QStringLiteral("wake %1: stage 2 cancelled, too late").arg(id), AppLog::Tag::Core);
        return end(false);
    }
    m_wasConnected = false;
    attempt(id, 1);
}

void SleepRecovery::attempt(quint64 id, int n)
{
    if (!current(id)) return;
    AppLog::i(QStringLiteral("wake %1: reconnecting, attempt %2 of %3").arg(id).arg(n).arg(maxAttempts), AppLog::Tag::Core);
    reconnect();
    QTimer::singleShot(attemptCheckMs * n, this, [this, id, n] {
        if (!current(id)) return;
        if (connected()) {
            AppLog::i(QStringLiteral("wake %1: connected again").arg(id), AppLog::Tag::Core);
            return end(true);
        }
        if (selectedId() != m_profileId) {
            AppLog::i(QStringLiteral("wake %1: another server was chosen, no more attempts").arg(id), AppLog::Tag::Core);
            return end(false);
        }
        if (n >= maxAttempts) {
            AppLog::e(QStringLiteral("wake %1: attempt %2 failed, giving up").arg(id).arg(n), AppLog::Tag::Core);
            return end(false);
        }
        AppLog::i(QStringLiteral("wake %1: attempt %2 failed, retrying").arg(id).arg(n), AppLog::Tag::Core);
        attempt(id, n + 1);
    });
}

void SleepRecovery::cancel()
{
    m_wasConnected = false;
    if (!m_active) return;
    AppLog::i(QStringLiteral("wake %1: recovery cancelled").arg(m_wake), AppLog::Tag::Core);
    m_active = false;
}

void SleepRecovery::end(bool ok)
{
    m_active = false;
    emit finished(ok);
}

}  // namespace limcore
