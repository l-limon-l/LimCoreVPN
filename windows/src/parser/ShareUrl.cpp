#include "parser/ShareUrl.h"

#include <QByteArray>
#include <QRegularExpression>
#include <QUrl>

namespace limcore {

QString before(const QString &s, const QString &delimiter)
{
    const int i = s.indexOf(delimiter);
    return i < 0 ? s : s.left(i);
}

QString after(const QString &s, const QString &delimiter, const QString &missing)
{
    const int i = s.indexOf(delimiter);
    return i < 0 ? missing : s.mid(i + delimiter.size());
}

QString ShareUrl::decode(const QString &value)
{
    QString v = value;
    v.replace(QLatin1Char('+'), QLatin1String("%2B"));
    return QUrl::fromPercentEncoding(v.toUtf8());
}

QMap<QString, QString> ShareUrl::parseQuery(const QString &query)
{
    QMap<QString, QString> result;
    for (const QString &pair : query.split(QLatin1Char('&'), Qt::SkipEmptyParts))
        result.insert(decode(before(pair, QStringLiteral("="))), decode(after(pair, QStringLiteral("="))));
    return result;
}

std::optional<ShareUrl> ShareUrl::parse(const QString &link)
{
    const int schemeEnd = link.indexOf(QLatin1String("://"));
    if (schemeEnd <= 0) return std::nullopt;
    ShareUrl url;
    url.scheme = link.left(schemeEnd).toLower();
    QString rest = link.mid(schemeEnd + 3);

    url.fragment = decode(after(rest, QStringLiteral("#")));
    rest = before(rest, QStringLiteral("#"));
    url.query = parseQuery(after(rest, QStringLiteral("?")));
    rest = before(rest, QStringLiteral("?"));
    if (rest.contains(QLatin1Char('/'))) url.path = QLatin1Char('/') + after(rest, QStringLiteral("/"));
    rest = before(rest, QStringLiteral("/"));

    const int at = rest.lastIndexOf(QLatin1Char('@'));
    url.userInfo = at >= 0 ? decode(rest.left(at)) : QString();
    const QString hostPort = rest.mid(at + 1);

    QString portText;
    if (hostPort.startsWith(QLatin1Char('['))) {
        const int close = hostPort.indexOf(QLatin1Char(']'));
        if (close < 0) return std::nullopt;
        url.host = hostPort.mid(1, close - 1);
        portText = after(hostPort, QStringLiteral("]:"));
    } else {
        const int colon = hostPort.lastIndexOf(QLatin1Char(':'));
        url.host = colon < 0 ? hostPort : hostPort.left(colon);
        portText = colon < 0 ? QString() : hostPort.mid(colon + 1);
    }
    bool ok = false;
    url.port = portText.toInt(&ok);
    if (!ok || url.host.isEmpty()) return std::nullopt;
    return url;
}

std::optional<QString> decodeBase64(const QString &text)
{
    QString clean = text.trimmed();
    clean.remove(QLatin1Char('\n'));
    clean.remove(QLatin1Char('\r'));
    if (clean.isEmpty()) return std::nullopt;
    while (clean.endsWith(QLatin1Char('='))) clean.chop(1);
    const bool urlSafe = clean.contains(QLatin1Char('-')) || clean.contains(QLatin1Char('_'));
    static const QRegularExpression standard(QStringLiteral("^[A-Za-z0-9+/]*$"));
    static const QRegularExpression safe(QStringLiteral("^[A-Za-z0-9_-]*$"));
    if (!(urlSafe ? safe : standard).match(clean).hasMatch()) return std::nullopt;
    // A single trailing character can't come from base64.
    if (clean.size() % 4 == 1) return std::nullopt;
    const auto options = (urlSafe ? QByteArray::Base64UrlEncoding : QByteArray::Base64Encoding) | QByteArray::AbortOnBase64DecodingErrors;
    const auto decoded = QByteArray::fromBase64Encoding(clean.toLatin1(), options);
    if (!decoded) return std::nullopt;
    return QString::fromUtf8(*decoded);
}

}  // namespace limcore
