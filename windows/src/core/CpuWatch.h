#pragma once

#include <QList>
#include <QObject>
#include <QTimer>
#include <QElapsedTimer>
#include <atomic>
#include <functional>
#include <memory>

// The app's own CPU watch, like the core's (cpuwatch.go): every 15 s it reads how much processor
// time LimCore has used and, when it took half a core or more for a whole minute, says so once
// (then not again for 6 hours). The window does nothing heavy by itself, so traffic doesn't count
// here: a busy minute means an animation, a model or a timer gone wrong. AppController turns it
// into the same "high-cpu" error report as the core's.
class CpuWatch : public QObject {
    Q_OBJECT
public:
    static constexpr int SampleEveryMs = 15'000;
    static constexpr int Window = 4; // samples: one minute
    static constexpr double BusyCores = 0.5;
    static constexpr qint64 ReportEveryMs = 6LL * 60 * 60 * 1000;

    explicit CpuWatch(QObject *parent = nullptr);
    void start();
    struct Frames {
        std::atomic<quint64> count{0};
        std::atomic<quint32> threadId{0};
        void swapped();
    };
    const std::shared_ptr<Frames> frames = std::make_shared<Frames>();
    std::function<QString()> takeActivity;
    QString details() const { return m_details; }

    // Processor time (user + kernel) this process has used, in ms; -1 when unknown.
    static qint64 processCpuMs();

    // One sample; returns the cores used over the last window when that is a busy minute due for
    // a report, else a negative number. Public for the test.
    double add(qint64 atMs, qint64 cpuMs);

signals:
    void busy(double cores);

private:
    struct Sample {
        qint64 at;
        qint64 cpu;
        qint64 gui;
        qint64 render;
        quint32 renderId;
        quint64 frames;
        QString activity;
    };
    QString describeWindow() const;
    QString m_details;
    QElapsedTimer m_clock;
    QTimer m_timer;
    QList<Sample> m_samples;
    qint64 m_reportedAt = -1;
};
