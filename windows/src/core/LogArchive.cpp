#include "core/LogArchive.h"
#include <QDir>
#include <QDirIterator>
#include <QFile>
#include <QFileInfo>
#include <QtCore/private/qzipwriter_p.h>

namespace limcore {
bool writeLogArchive(const QString &path, const QString &summary,
                     const QMap<QString, QString> &directories, QString *error)
{
    bool ok = true;
    {
        QZipWriter zip(path);
        zip.addFile(QStringLiteral("summary.txt"), summary.toUtf8());
        for (auto source = directories.cbegin(); source != directories.cend() && ok; ++source) {
            if (!QFileInfo::exists(source.value())) continue;
            QDir root(source.value());
            QDirIterator files(source.value(), QDir::Files | QDir::Hidden | QDir::NoSymLinks, QDirIterator::Subdirectories);
            while (files.hasNext()) {
                QFile file(files.next());
                if (!file.open(QIODevice::ReadOnly)) {
                    if (error) *error = file.errorString();
                    ok = false;
                    break;
                }
                zip.addFile(source.key() + QLatin1Char('/') + root.relativeFilePath(file.fileName()), &file);
                if (zip.status() != QZipWriter::NoError) { ok = false; break; }
            }
        }
        zip.close();
        if (zip.status() != QZipWriter::NoError) ok = false;
    }
    if (!ok) {
        QFile::remove(path);
        if (error && error->isEmpty()) *error = QStringLiteral("Unable to write log archive");
    }
    return ok;
}
}
