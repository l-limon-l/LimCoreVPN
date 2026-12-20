#include "core/LogArchive.h"
#include <algorithm>
#include <functional>
#include <QDateTime>
#include <QRegularExpression>
#include <QStringConverter>
#include <QDir>
#include <QDirIterator>
#include <QFile>
#include <QFileInfo>
#include <QtCore/private/qzipwriter_p.h>

namespace limcore {

// Report.wer can contain account names, full paths and a list of loaded modules.
// Extract only bounded APPCRASH signature fields for the two LimCore executables.
QString summarizeWer(const QByteArray &report)
{
    if (report.isEmpty() || report.size() > 262144) return {};
    QStringDecoder decoder(report.startsWith("\xFF\xFE") ? QStringConverter::Utf16LE : QStringConverter::Utf8);
    const QString text = decoder.decode(report);
    QMap<QString, QString> fields;
    for (const auto &line : text.split(QLatin1Char('\n'))) {
        const auto sep = line.indexOf(QLatin1Char('='));
        if (sep > 0) fields.insert(line.left(sep), line.mid(sep + 1).trimmed());
    }
    const auto exe = fields.value(QStringLiteral("Sig[0].Value")).toLower();
    if (fields.value(QStringLiteral("EventType")) != QLatin1String("APPCRASH") ||
        (exe != QLatin1String("limcore.exe") && exe != QLatin1String("limcore-core.exe"))) return {};
    static const QRegularExpression version(QStringLiteral(R"(^[0-9.]{1,32}$)"));
    static const QRegularExpression module(QStringLiteral(R"(^[A-Za-z0-9_.-]{1,90}\.(?:dll|exe)$)"), QRegularExpression::CaseInsensitiveOption);
    static const QRegularExpression hex(QStringLiteral(R"(^[0-9a-fA-F]{1,16}$)"));
    const auto get = [&](int index, const QRegularExpression &pattern) {
        const auto value = fields.value(QStringLiteral("Sig[%1].Value").arg(index));
        return pattern.match(value).hasMatch() ? value : QStringLiteral("?");
    };
    return QStringLiteral("%1 version=%2 module=%3 version=%4 exception=%5 offset=%6")
        .arg(exe, get(1, version), get(3, module), get(4, version), get(6, hex), get(7, hex));
}

QString recentWerCrashes()
{
    QStringList lines;
#ifdef Q_OS_WIN
    const auto cutoff = QDateTime::currentDateTimeUtc().addDays(-30);
    for (const auto &base : {qEnvironmentVariable("ProgramData"), qEnvironmentVariable("LOCALAPPDATA")}) {
        if (base.isEmpty()) continue;
        for (const auto &folder : {QStringLiteral("ReportArchive"), QStringLiteral("ReportQueue")}) {
            QDir root(base + QStringLiteral("/Microsoft/Windows/WER/") + folder);
            const auto reports = root.entryInfoList({QStringLiteral("AppCrash_LimCore.exe_*"), QStringLiteral("AppCrash_limcore-core.exe_*")},
                                                    QDir::Dirs | QDir::NoSymLinks | QDir::NoDotAndDotDot, QDir::Time);
            for (const auto &dir : reports.mid(0, 10)) {
                QFileInfo info(dir.filePath() + QStringLiteral("/Report.wer"));
                if (info.isSymLink() || !info.isFile() || info.lastModified() < cutoff) continue;
                QFile file(info.filePath());
                if (!file.open(QIODevice::ReadOnly)) continue;
                const auto summary = summarizeWer(file.read(262145));
                if (!summary.isEmpty()) lines << info.lastModified().toUTC().toString(Qt::ISODate) + QLatin1Char(' ') + summary;
            }
        }
    }
    lines.removeDuplicates();
    std::sort(lines.begin(), lines.end(), std::greater<QString>());
#endif
    return lines.mid(0, 10).join(QLatin1Char('\n'));
}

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
