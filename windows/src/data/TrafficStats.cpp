#include "data/TrafficStats.h"

#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSaveFile>

namespace limcore {

TrafficStats::TrafficStats(const QString &file, QObject *parent) : QObject(parent), m_file(file)
{
    QFile f(file);
    if (!f.open(QIODevice::ReadOnly)) return;
    const QJsonObject days = QJsonDocument::fromJson(f.readAll()).object();
    for (auto it = days.begin(); it != days.end(); ++it) {
        const QJsonObject day = it.value().toObject();
        m_days.insert(it.key(), {day.value(QStringLiteral("upload")).toInteger(), day.value(QStringLiteral("download")).toInteger()});
    }
}

void TrafficStats::add(qint64 upload, qint64 download, const QDate &date)
{
    if (upload <= 0 && download <= 0) return;
    TrafficAmount &day = m_days[date.toString(Qt::ISODate)];
    day = day + TrafficAmount{qMax<qint64>(upload, 0), qMax<qint64>(download, 0)};
    m_dirty = true;
    emit changed();
}

void TrafficStats::flush()
{
    if (!m_dirty) return;
    QJsonObject days;
    for (auto it = m_days.cbegin(); it != m_days.cend(); ++it)
        days.insert(it.key(), QJsonObject{{QStringLiteral("upload"), it->upload}, {QStringLiteral("download"), it->download}});
    QSaveFile f(m_file);
    if (!f.open(QIODevice::WriteOnly)) return;
    const auto data = QJsonDocument(days).toJson(QJsonDocument::Compact);
    if (f.write(data) == data.size() && f.commit()) m_dirty = false;
}

void TrafficStats::reset()
{
    m_days.clear();
    m_dirty = true;
    flush();
    emit changed();
}

TrafficSummary TrafficStats::summarize(const QMap<QString, TrafficAmount> &days, const QDate &today)
{
    TrafficSummary s;
    const QString day = today.toString(Qt::ISODate);
    const QString month = day.left(7);
    s.today = days.value(day);
    for (auto it = days.cbegin(); it != days.cend(); ++it) {
        if (it.key().startsWith(month)) s.month = s.month + *it;
        s.total = s.total + *it;
    }
    if (!days.isEmpty()) s.since = days.firstKey();
    return s;
}

}  // namespace limcore
