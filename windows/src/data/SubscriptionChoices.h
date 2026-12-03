#pragma once

#include "data/Models.h"

#include <QStringList>
#include <QUrl>
#include <QUrlQuery>
#include <optional>

namespace limcore {

/**
 * B4: a subscription link that asks for a full reset of the app carries the query parameter
 * reset-app=1 (or true/yes). Returns the link without it (that is what gets added, so the reset
 * can't repeat), or nothing for an ordinary link or anything that isn't one http(s) link.
 */
inline std::optional<QString> resetDemand(const QString &text)
{
    const QString trimmed = text.trimmed();
    if (trimmed.contains(QLatin1Char('\n')) || trimmed.contains(QLatin1Char(' '))) return std::nullopt;
    QUrl url(trimmed);
    if (!url.isValid() || (url.scheme() != QLatin1String("https") && url.scheme() != QLatin1String("http")) || !url.hasQuery()) return std::nullopt;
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
