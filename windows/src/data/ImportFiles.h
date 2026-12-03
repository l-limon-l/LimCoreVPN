#pragma once

#include <QFile>
#include <QFileInfo>
#include <QStringList>
#include <optional>

namespace limcore::ImportFiles {

/** Files larger than this aren't configurations (a subscription body is a few hundred KB). */
inline constexpr qint64 MaxTextBytes = 8 * 1024 * 1024;

/**
 * B12: «Добавить → QR-код → Выбрать файл» takes configuration files too. For .json/.txt/.conf the
 * file's text (UTF-8, without a BOM; empty when unreadable or over [MaxTextBytes]); nothing for any
 * other file, which is then read as a picture with QR codes.
 */
inline std::optional<QString> text(const QString &path)
{
    static const QStringList kinds{QStringLiteral("json"), QStringLiteral("txt"), QStringLiteral("conf")};
    if (!kinds.contains(QFileInfo(path).suffix().toLower())) return std::nullopt;
    QFile file(path);
    if (file.size() > MaxTextBytes || !file.open(QIODevice::ReadOnly)) return QString();
    QString result = QString::fromUtf8(file.readAll());
    if (result.startsWith(QChar(0xFEFF))) result.remove(0, 1);
    return result;
}

}  // namespace limcore::ImportFiles
