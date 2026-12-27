#pragma once

#include "core/Telemetry.h"

#include <QTemporaryDir>

namespace limcore {

// Small reports keep the existing ZIP transport. Larger ones have a temporary
// file of independently compressed, already scrubbed blocks for exact retries.
struct DiagnosticReport {
    struct Block {
        QString name;
        qint64 offset;
        qsizetype length;
    };
    QString error;
    QByteArray zip;
    std::shared_ptr<QTemporaryDir> directory;
    QList<Block> blocks;

    QString path() const { return directory->filePath(QStringLiteral("report")); }
    QByteArray part(int n, QJsonObject metadata) const;
};

DiagnosticReport prepareDiagnostic(const QMap<QString, QString> &logs, const QMap<QString, QString> &files,
                                   const QSet<QString> &ids, const Telemetry::ClientInfo &client, const Telemetry::Task &task);

}  // namespace limcore
