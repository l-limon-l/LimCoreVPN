#pragma once

#include <QMap>
#include <QString>
#include <optional>

namespace limcore {

/**
 * Lenient parser for share links (scheme://userinfo@host:port/path?query#fragment). QUrl
 * rejects or rewrites many real-world links (unescaped characters in names and the like).
 */
struct ShareUrl {
    QString scheme;
    QString userInfo;
    QString host;
    int port = 0;
    QString path;
    QMap<QString, QString> query;
    QString fragment;

    QString param(const QString &name) const { return query.value(name); }

    /** Empty if [link] has no scheme, host or numeric port. */
    static std::optional<ShareUrl> parse(const QString &link);
    static QMap<QString, QString> parseQuery(const QString &query);
    /** Percent-decoding that keeps '+' (links put it in base64 keys). */
    static QString decode(const QString &value);
};

/** Standard or URL-safe base64, with or without padding; empty if [text] isn't base64. */
std::optional<QString> decodeBase64(const QString &text);

/** Kotlin's substringBefore/After with a missing delimiter returning the whole/empty text. */
QString before(const QString &s, const QString &delimiter);
QString after(const QString &s, const QString &delimiter, const QString &missing = QString());

}  // namespace limcore
