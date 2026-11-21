#include "core/CpuWatch.h"

#include <QDateTime>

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
        const double cores = add(QDateTime::currentMSecsSinceEpoch(), cpu);
        if (cores >= 0) emit busy(cores);
    });
}

void CpuWatch::start()
{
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

double CpuWatch::add(qint64 atMs, qint64 cpuMs)
{
    m_samples.append({atMs, cpuMs});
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
    m_reportedAt = atMs;
    m_samples = {last};
    return cores;
}
