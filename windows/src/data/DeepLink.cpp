#include "data/DeepLink.h"

#include "parser/ShareUrl.h"

#include <QUrl>

namespace limcore {

namespace {

/** "https%3A%2F%2F…" is decoded; an already plain URL keeps its own %-escapes. */
QString decodeIfEncoded(const QString &value)
{
    if (!value.contains(QLatin1String("://")) && value.toUpper().contains(QLatin1String("%3A")))
        return QUrl::fromPercentEncoding(value.toUtf8());
    return value;
}

}  // namespace

std::optional<DeepLink> DeepLink::parse(const QString &link)
{
    const QString text = link.trimmed();
    if (!text.contains(QLatin1String("://"))) return std::nullopt;
    const QString scheme = before(text, QStringLiteral("://")).toLower();
    const bool incy = scheme == QLatin1String("incy");
    if (!incy && scheme != QLatin1String("happ") && scheme != QLatin1String("limcore")) return std::nullopt;
    const QString rest = after(text, QStringLiteral("://"));
    const QString authority = before(rest, QStringLiteral("/")).toLower();
    const QString payload = after(rest, QStringLiteral("/"));
    if (authority == QLatin1String("add") || (incy ? authority == QLatin1String("import") : authority == QLatin1String("add_without_ui"))) {
        const QString data = decodeIfEncoded(payload).trimmed();
        if (data.isEmpty()) return std::nullopt;
        // Only unwrap one link. Commands and nested imports are not subscription data.
        for (const char *prefix : {"happ://", "incy://", "limcore://", "v2raytun://"})
            if (data.startsWith(QLatin1String(prefix), Qt::CaseInsensitive)) return std::nullopt;
        return DeepLink{Kind::Add, data, false, authority != QLatin1String("add_without_ui")};
    }
    // Incy routing is handled separately by RoutingImport. Don't alias VPN control commands.
    if (incy) return std::nullopt;
    const QString host = before(authority, QStringLiteral("?"));
    const bool withUi = !host.endsWith(QLatin1String("_without_ui"));
    QString action = host;
    if (!withUi) action.chop(int(QStringLiteral("_without_ui").size()));

    if (action == QLatin1String("routing")) {
        const QString what = before(payload, QStringLiteral("/")).toLower();
        const QString data = decodeIfEncoded(payload.contains(QLatin1Char('/')) ? after(payload, QStringLiteral("/")) : QString());
        if (what == QLatin1String("off")) return DeepLink{Kind::RoutingOff};
        if (data.trimmed().isEmpty()) return std::nullopt;
        if (what == QLatin1String("add")) return DeepLink{Kind::AddRouting, data, false};
        if (what == QLatin1String("onadd")) return DeepLink{Kind::AddRouting, data, true};
        return std::nullopt;
    }
    if (action == QLatin1String("connect")) return DeepLink{Kind::Connect, {}, false, withUi};
    if (action == QLatin1String("disconnect")) return DeepLink{Kind::Disconnect, {}, false, withUi};
    if (action == QLatin1String("toggle")) return DeepLink{Kind::Toggle, {}, false, withUi};
    if (action == QLatin1String("open")) return DeepLink{Kind::Open};
    if (action == QLatin1String("scan")) return DeepLink{Kind::Scan};
    if (action == QLatin1String("close")) return DeepLink{Kind::Close, {}, false, withUi};
    if (host.startsWith(QLatin1String("crypt"))) return DeepLink{Kind::Encrypted};
    return std::nullopt;
}

}  // namespace limcore
