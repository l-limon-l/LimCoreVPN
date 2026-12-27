#include "core/DiagnosticReport.h"
#include "core/LogArchive.h"
#include "core/Scrubber.h"

#include <QBuffer>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QRegularExpression>
#include <QtCore/private/qzipwriter_p.h>

namespace limcore {
namespace {

constexpr qint64 ReportLimit = 512 * 1024 * 1024;
constexpr qsizetype BlockLimit = 1024 * 1024;
constexpr qsizetype ReadSize = 256 * 1024;

QByteArray makeSummary(const QString &details, const Telemetry::ClientInfo &client)
{
    static const QRegularExpression metric(QStringLiteral(R"(\b([A-Za-z][A-Za-z0-9]*)=(\d+))"));
    QJsonObject metrics;
    auto matches = metric.globalMatch(details);
    while (matches.hasNext()) {
        auto match = matches.next();
        bool ok = false;
        const auto value = match.captured(2).toLongLong(&ok);
        if (ok) metrics.insert(match.captured(1), value);
    }
    const QJsonObject summary{
        {QStringLiteral("schema"), 1}, {QStringLiteral("metrics"), metrics}, {QStringLiteral("platform"), client.platform},
        {QStringLiteral("version"), client.version}, {QStringLiteral("os"), scrub(client.os)}, {QStringLiteral("arch"), client.arch},
        {QStringLiteral("details"), QJsonArray::fromStringList(details.split(QLatin1Char('\n')))}
    };
    return QJsonDocument(summary).toJson(QJsonDocument::Compact);
}

class Writer {
    DiagnosticReport &report;
    QFile spool;
    QList<QPair<QString, QByteArray>> pending;
    qint64 bytes = 0;

    bool write(const QString &name, const QByteArray &text)
    {
        // Strip Qt's four-byte size prefix. An empty field denotes an empty file.
        const QByteArray data = text.isEmpty() ? QByteArray() : qCompress(text, 3).mid(4);
        if (!text.isEmpty() && data.isEmpty()) return false;
        report.blocks.append({name, spool.pos(), data.size()});
        return spool.write(data) == data.size();
    }

public:
    explicit Writer(DiagnosticReport &out) : report(out) {}

    bool add(const QString &name, const QByteArray &text)
    {
        if (text.size() > BlockLimit) {
            report.error = QStringLiteral("diagnostic entry too large");
            return false;
        }
        bytes += text.size();
        if (bytes > ReportLimit) {
            report.error = QStringLiteral("diagnostic report too large");
            return false;
        }
        if (bytes <= 4 * 1024 * 1024) {
            pending.append({name, text});
            return true;
        }
        if (!spool.isOpen()) {
            report.directory = std::make_shared<QTemporaryDir>();
            if (!report.directory->isValid()) return false;
            spool.setFileName(report.path());
            if (!spool.open(QIODevice::WriteOnly | QIODevice::NewOnly)) return false;
            for (const auto &block : std::as_const(pending))
                if (!write(block.first, block.second)) return false;
            pending.clear();
        }
        return write(name, text);
    }

    bool finish()
    {
        if (spool.isOpen()) return spool.flush();
        QMap<QString, QByteArray> entries;
        for (const auto &block : std::as_const(pending)) entries[block.first] += block.second;
        QBuffer buffer(&report.zip);
        if (!buffer.open(QIODevice::WriteOnly)) return false;
        QZipWriter zip(&buffer);
        for (auto it = entries.cbegin(); it != entries.cend(); ++it) zip.addFile(it.key(), it.value());
        zip.close();
        return zip.status() == QZipWriter::NoError && !report.zip.isEmpty();
    }
};

}  // namespace

DiagnosticReport prepareDiagnostic(const QMap<QString, QString> &logs, const QMap<QString, QString> &files,
                                   const QSet<QString> &ids, const Telemetry::ClientInfo &client, const Telemetry::Task &task)
{
    DiagnosticReport report;
    report.error = QStringLiteral("diagnostic storage error");
    Writer writer(report);
    const auto clean = [&ids](QString text) {
        for (const auto &id : ids)
            if (!id.isEmpty()) text.replace(id, QStringLiteral("<hwid>"), Qt::CaseInsensitive);
        text.replace(QChar::Null, QChar::ReplacementCharacter);
        return scrub(text);
    };
    const auto summary = makeSummary(clean(logs.value(QStringLiteral("summary"))), client);
    if (summary.size() > ReadSize) return {QStringLiteral("diagnostic entry too large")};
    static const QStringList sources{
        QStringLiteral("app.log"), QStringLiteral("xray-error.log"), QStringLiteral("xray-access.log"),
        QStringLiteral("service.log"), QStringLiteral("core-console.log"), QStringLiteral("runtime.log"),
        QStringLiteral("plugin.log"), QStringLiteral("cpu.log"), QStringLiteral("crash.log")
    };
    qint64 budget = ReportLimit;
    for (const auto &name : sources) {
        if (!logs.contains(name) && !files.contains(name)) continue;
        if (task && task->cancelled) return {QStringLiteral("cancelled")};
        QFile file(files.value(name));
        QBuffer fallback;
        QIODevice *input = &file;
        if (!files.contains(name) || !file.open(QIODevice::ReadOnly)) {
            if (files.contains(name) && file.exists()) return {QStringLiteral("could not read complete log")};
            fallback.setData(logs.value(name, QStringLiteral("[unavailable]")).toUtf8());
            fallback.open(QIODevice::ReadOnly);
            input = &fallback;
        }
        // Freeze the length before reading. An append cannot prolong the snapshot
        // and a short read must never look like a successfully delivered file.
        qint64 remaining = input->size();
        if (remaining < 0) return {QStringLiteral("could not read complete log")};
        if (remaining > budget) return {QStringLiteral("diagnostic report too large")};
        budget -= remaining;
        QByteArray pending;
        do {
            if (task && task->cancelled) return {QStringLiteral("cancelled")};
            const auto count = qMin<qint64>(remaining, qMin(ReadSize, BlockLimit - pending.size()));
            const auto block = input->read(count);
            if (block.size() != count) return {QStringLiteral("could not read complete log")};
            pending += block;
            remaining -= count;
            // Never split UTF-8, a credential or a device identifier across blocks.
            const auto end = remaining ? pending.lastIndexOf('\n') + 1 : pending.size();
            if (!end && remaining) {
                if (pending.size() >= BlockLimit) return {QStringLiteral("diagnostic entry too large")};
                continue;
            }
            if (!writer.add(name, clean(QString::fromUtf8(pending.constData(), end)).toUtf8())) return report;
            pending.remove(0, end);
        } while (remaining);
    }
#ifdef Q_OS_WIN
    const auto wer = recentWerCrashes();
    if (!wer.isEmpty() && !writer.add(QStringLiteral("windows-wer.log"), clean(wer).toUtf8())) return report;
#endif
    if (!writer.add(QStringLiteral("summary.json"), summary) || !writer.finish()) return report;
    report.error.clear();
    return report;
}

QByteArray DiagnosticReport::part(int n, QJsonObject metadata) const
{
    const auto &block = blocks.at(n);
    QFile file(path());
    if (!file.open(QIODevice::ReadOnly) || !file.seek(block.offset)) return {};
    const auto data = file.read(block.length);
    if (data.size() != block.length) return {};
    metadata.insert(QStringLiteral("n"), n);
    metadata.insert(QStringLiteral("last"), n + 1 == blocks.size());
    metadata.insert(QStringLiteral("name"), block.name);
    metadata.insert(QStringLiteral("data"), QString::fromLatin1(data.toBase64()));
    return QJsonDocument(metadata).toJson(QJsonDocument::Compact);
}

}  // namespace limcore
