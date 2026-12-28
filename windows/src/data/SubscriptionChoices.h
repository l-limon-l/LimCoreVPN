#pragma once

#include "data/DeepLink.h"
#include "data/Models.h"

#include <QStringList>
#include <QUrl>
#include <QUrlQuery>
#include <optional>

namespace limcore {

inline bool isWebAddress(const QUrl &url)
{
    return url.isValid() && !url.host().isEmpty() && url.port() != 0
           && (url.scheme() == QLatin1String("http") || url.scheme() == QLatin1String("https"));
}

/**
 * A subscription URL may be wrapped in an app link or base64-encoded (standard or URL-safe,
 * padding optional). Leave commands, single-server links and other data to their own parsers.
 */
inline QString decodedSubscriptionLink(const QString &text)
{
    const QString trimmed = text.trimmed();
    if (trimmed.isEmpty() || trimmed.size() > 8192) return text;
    if (trimmed.contains(QStringLiteral("://"))) {
        const auto link = DeepLink::parse(trimmed);
        if (link && link->kind == DeepLink::Kind::Add && isWebAddress(QUrl(link->payload, QUrl::StrictMode)))
            return link->payload;
        return text;
    }
    for (const QChar c : trimmed)
        if (!(c.isLetterOrNumber() && c.unicode() < 128) && c != QLatin1Char('+') && c != QLatin1Char('/') && c != QLatin1Char('-') && c != QLatin1Char('_') && c != QLatin1Char('='))
            return text;
    const auto options = (trimmed.contains(QLatin1Char('-')) || trimmed.contains(QLatin1Char('_')) ? QByteArray::Base64UrlEncoding : QByteArray::Base64Encoding)
                         | QByteArray::AbortOnBase64DecodingErrors;
    const auto decoded = QByteArray::fromBase64Encoding(trimmed.toLatin1(), options);
    if (!decoded) return text;
    const QString link = QString::fromUtf8(*decoded).trimmed();
    const bool web = link.startsWith(QLatin1String("https://")) || link.startsWith(QLatin1String("http://"));
    for (const QChar c : link)
        if (c.isSpace() || c.unicode() < 32) return text;
    const QUrl parsed(link, QUrl::StrictMode);
    return web && isWebAddress(parsed) ? link : text;
}

/**
 * B4: a subscription link that asks for a full reset of the app carries the query parameter
 * reset-app=1 (or true/yes). Returns the link without it (that is what gets added, so the reset
 * can't repeat), or nothing for an ordinary link or anything that isn't one http(s) link.
 */
inline std::optional<QString> resetDemand(const QString &text)
{
    const QString trimmed = text.trimmed();
    if (trimmed.contains(QLatin1Char('\n')) || trimmed.contains(QLatin1Char(' '))) return std::nullopt;
    QUrl url(trimmed, QUrl::StrictMode);
    if (!isWebAddress(url)) return std::nullopt;
    QUrlQuery query(url);
    const QString key = QStringLiteral("reset-app");
    if (!query.hasQueryItem(key)) return std::nullopt;
    const QString value = query.queryItemValue(key).toLower();
    query.removeAllQueryItems(key);
    url.setQuery(query.isEmpty() ? QString() : query.query(QUrl::FullyEncoded), QUrl::StrictMode);
    if (value != QLatin1String("1") && value != QLatin1String("true") && value != QLatin1String("yes")) return std::nullopt;
    return url.toString(QUrl::FullyEncoded);
}

/** What «Подключаться при открытии» connects to (C9): servers to choose from and how. */
struct AutoConnectPlan {
    /** The subscription that asked for it; empty: the app-wide setting. */
    QString subscriptionId;
    QStringList ids;
    AutoConnectType type = AutoConnectType::LastUsed;
};

/**
 * A subscription's own «Подключаться при открытии» (the user's switch in its settings, or the
 * provider's subscription-autoconnect) wins and picks among that subscription's servers; else the
 * app-wide switch among all of them (as the Android app). Nothing: don't connect.
 */
inline std::optional<AutoConnectPlan> autoConnectPlan(const StoredData &data, bool connectOnOpen, AutoConnectType appWide)
{
    for (const Subscription &s : data.subscriptions) {
        if (!s.autoConnect) continue;
        AutoConnectPlan plan{s.id, {}, s.autoConnectType};
        for (const Profile &p : data.profiles)
            if (p.subscriptionId == s.id) plan.ids << p.id;
        if (!plan.ids.isEmpty()) return plan;
    }
    if (!connectOnOpen) return std::nullopt;
    AutoConnectPlan plan{QString(), {}, appWide};
    for (const Profile &p : data.profiles) plan.ids << p.id;
    if (plan.ids.isEmpty()) return std::nullopt;
    return plan;
}

/** «Уведомление после обновления»: the subscription's own choice, else Settings → Subscriptions. */
inline bool notifiesAfterUpdate(const Subscription &s, bool appWide) { return s.notifyUpdates.value_or(appWide); }

}  // namespace limcore
