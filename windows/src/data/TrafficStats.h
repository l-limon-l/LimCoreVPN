#pragma once

#include <QDate>
#include <QMap>
#include <QObject>
#include <QString>

namespace limcore {

struct TrafficAmount {
    qint64 upload = 0;
    qint64 download = 0;

    qint64 total() const { return upload + download; }
    TrafficAmount operator+(const TrafficAmount &o) const { return {upload + o.upload, download + o.download}; }
    bool operator==(const TrafficAmount &) const = default;
};

struct TrafficSummary {
    TrafficAmount today, month, total;
    QString since;  // first day with traffic, empty if none
};

/** Tunnel traffic per day (ISO date → bytes), kept in traffic.json like the Kotlin apps. */
class TrafficStats : public QObject {
    Q_OBJECT

public:
    explicit TrafficStats(const QString &file, QObject *parent = nullptr);

    const QMap<QString, TrafficAmount> &days() const { return m_days; }
    void add(qint64 upload, qint64 download, const QDate &date = QDate::currentDate());
    /** Writes the file if anything was added since the last time. */
    void flush();
    void reset();

    static TrafficSummary summarize(const QMap<QString, TrafficAmount> &days, const QDate &today = QDate::currentDate());

signals:
    void changed();

private:
    QString m_file;
    QMap<QString, TrafficAmount> m_days;
    bool m_dirty = false;
};

}  // namespace limcore
