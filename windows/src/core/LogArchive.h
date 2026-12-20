#pragma once
#include <QMap>
#include <QString>

namespace limcore {
QString summarizeWer(const QByteArray &report);
QString recentWerCrashes();
// Complete files, including access logs, provider logs and rotated logs.
bool writeLogArchive(const QString &path, const QString &summary,
                     const QMap<QString, QString> &directories, QString *error = nullptr);
}
