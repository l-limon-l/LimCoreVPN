#include "core/AppLog.h"

#include <QDateTime>
#include <QFile>
#include <QMetaEnum>
#include <QThread>

namespace limcore {

AppLog &AppLog::instance()
{
    static AppLog log;
    return log;
}

QString AppLog::tagName(Tag tag)
{
    return QString::fromLatin1(QMetaEnum::fromType<Tag>().valueToKey(int(tag))).toUpper();
}

void AppLog::add(Tag tag, bool error, const QString &message)
{
    // Lines may come from other threads; the model lives on the main one.
    if (QThread::currentThread() != thread()) {
        QMetaObject::invokeMethod(this, [this, tag, error, message] { add(tag, error, message); }, Qt::QueuedConnection);
        return;
    }
    const QString text = QStringLiteral("[%1] [%2]%3: %4")
                             .arg(QDateTime::currentDateTime().toString(QStringLiteral("dd.MM HH:mm:ss")), tagName(tag),
                                  error ? QStringLiteral(" ERROR") : QString(), message);
    if (m_lines.size() >= MaxLines) {
        beginRemoveRows({}, 0, 0);
        m_lines.removeFirst();
        endRemoveRows();
    }
    beginInsertRows({}, int(m_lines.size()), int(m_lines.size()));
    m_lines.append({tag, error, text});
    endInsertRows();
    if (!m_file.isEmpty()) {
        QFile f(m_file);
        if (f.size() > 4'000'000) f.resize(0);
        if (f.open(QIODevice::Append | QIODevice::Text)) f.write(text.toUtf8() + '\n');
    }
    emit added(text);
}

void AppLog::clear()
{
    beginResetModel();
    m_lines.clear();
    endResetModel();
    if (!m_file.isEmpty()) QFile(m_file).resize(0);
}

QString AppLog::text() const
{
    QStringList all;
    for (const auto &line : m_lines) all << line.text;
    return all.join(QLatin1Char('\n'));
}

int AppLog::rowCount(const QModelIndex &parent) const { return parent.isValid() ? 0 : int(m_lines.size()); }

QVariant AppLog::data(const QModelIndex &index, int role) const
{
    if (!index.isValid() || index.row() >= m_lines.size()) return {};
    const Line &line = m_lines[index.row()];
    switch (role) {
    case TagRole: return tagName(line.tag);
    case ErrorRole: return line.error;
    case TextRole:
    case Qt::DisplayRole: return line.text;
    default: return {};
    }
}

QHash<int, QByteArray> AppLog::roleNames() const
{
    return {{TagRole, "tag"}, {ErrorRole, "error"}, {TextRole, "text"}};
}

}  // namespace limcore
