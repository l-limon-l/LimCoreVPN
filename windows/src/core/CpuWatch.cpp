#include "core/CpuWatch.h"

#include <QStringList>

#ifdef Q_OS_WIN
#include <windows.h>
#else
#include <sys/resource.h>
#endif

CpuWatch::CpuWatch(QObject *parent) : QObject(parent)
{
    m_timer.setInterval(SampleEveryMs);
    connect(&m_timer, &QTimer::timeout, this, [this] {
        const qint64 cpu = processCpuMs();
        if (cpu < 0) return m_timer.stop();
        const double cores = add(m_clock.elapsed(), cpu);
        if (cores >= 0) emit busy(cores);
    });
}

void CpuWatch::start()
{
    m_clock.start();
    m_timer.start();
}

qint64 CpuWatch::processCpuMs()
{
#ifdef Q_OS_WIN
    FILETIME creation, exit, kernel, user;
    if (!GetProcessTimes(GetCurrentProcess(), &creation, &exit, &kernel, &user)) return -1;
    const auto ticks = [](const FILETIME &t) { return (qint64(t.dwHighDateTime) << 32) | t.dwLowDateTime; };
    return (ticks(kernel) + ticks(user)) / 10'000; // 100 ns units
#else
    rusage usage{};
    if (getrusage(RUSAGE_SELF, &usage) != 0) return -1;
    const auto ms = [](const timeval &t) { return qint64(t.tv_sec) * 1000 + t.tv_usec / 1000; };
    return ms(usage.ru_utime) + ms(usage.ru_stime);
#endif
}

void CpuWatch::Frames::swapped()
{
#ifdef Q_OS_WIN
    threadId.store(GetCurrentThreadId(), std::memory_order_relaxed);
#endif
    count.fetch_add(1, std::memory_order_relaxed);
}

#ifdef Q_OS_WIN
static qint64 threadMs(HANDLE thread)
{
    FILETIME creation, exit, kernel, user;
    if (!GetThreadTimes(thread, &creation, &exit, &kernel, &user)) return -1;
    const auto ticks = [](FILETIME t) { return (qint64(t.dwHighDateTime) << 32) | t.dwLowDateTime; };
    return (ticks(kernel) + ticks(user)) / 10'000;
}
#endif

QString CpuWatch::describeWindow() const
{
    QStringList lines{QStringLiteral("CPU ms per interval, oldest first (main window FPS)")};
    for (int i = 1; i < m_samples.size(); ++i) {
        const auto &a = m_samples[i - 1];
        const auto &b = m_samples[i];
        const qint64 elapsed = b.at - a.at;
        if (elapsed <= 0) continue;
        const auto delta = [](qint64 start, qint64 end) {
            return start >= 0 && end >= start ? QString::number(end - start) : QStringLiteral("n/a");
        };
        QString render = QStringLiteral("n/a");
        QString other = QStringLiteral("n/a");
        if (a.renderId && a.renderId == b.renderId) {
            render = delta(a.render, b.render);
#ifdef Q_OS_WIN
            const bool shared = b.renderId == GetCurrentThreadId();
            if (shared) render = QStringLiteral("in-GUI");
            if (a.gui >= 0 && b.gui >= a.gui && a.render >= 0 && b.render >= a.render) {
                const auto known = b.gui - a.gui + (shared ? 0 : b.render - a.render);
                // Process and thread times are read separately and can round differently.
                other = QString::number(qMax<qint64>(0, b.cpu - a.cpu - known));
            }
#endif
        }
        lines << QStringLiteral("%1ms total=%2 GUI=%3 render=%4 other=%5 FPS=%6 %7")
                     .arg(elapsed).arg(b.cpu - a.cpu).arg(delta(a.gui, b.gui), render, other)
                     .arg(1000.0 * (b.frames - a.frames) / elapsed, 0, 'f', 1).arg(b.activity);
    }
    return lines.join(QLatin1Char('\n'));
}

double CpuWatch::add(qint64 atMs, qint64 cpuMs)
{
    const quint32 renderId = frames->threadId.load();
    qint64 gui = -1, render = -1;
#ifdef Q_OS_WIN
    gui = threadMs(GetCurrentThread());
    if (renderId == GetCurrentThreadId()) {
        render = gui;
    } else if (renderId) {
        if (HANDLE thread = OpenThread(THREAD_QUERY_LIMITED_INFORMATION, FALSE, renderId)) {
            if (GetProcessIdOfThread(thread) == GetCurrentProcessId()) render = threadMs(thread);
            CloseHandle(thread);
        }
    }
#endif
    m_samples.append({atMs, cpuMs, gui, render, renderId, frames->count.load(),
                      takeActivity ? takeActivity() : QString()});
    if (m_samples.size() <= Window) return -1;
    m_samples = m_samples.mid(m_samples.size() - Window - 1);
    const Sample first = m_samples.first(), last = m_samples.last();
    const qint64 span = last.at - first.at;
    if (span <= 0 || last.cpu < first.cpu) { // the clock jumped back
        m_samples = {last};
        return -1;
    }
    const double cores = double(last.cpu - first.cpu) / double(span);
    if (cores < BusyCores) return -1;
    if (m_reportedAt >= 0 && atMs - m_reportedAt < ReportEveryMs) return -1;
    m_details = describeWindow();
    m_reportedAt = atMs;
    m_samples = {last};
    return cores;
}
