#pragma once

#include "data/Models.h"
#include "data/Settings.h"
#include "parser/SubscriptionParser.h"

namespace limcore {

/**
 * Applies what a provider sends in subscription response headers, the way Happ does:
 * per-subscription options in apply(), app-wide settings in applyAppSettings(). A header that
 * isn't sent leaves the current value alone.
 */
namespace ProviderHeaders {

Subscription apply(const Subscription &subscription, const SubscriptionMeta &meta, qint64 nowMs);

/** new-url replaces the address; new-domain keeps the path and swaps the host. */
QString movedUrl(const QString &url, const SubscriptionMeta &meta);

/**
 * App-wide settings a provider may set (ping, fragmentation, noise, mux, autostart, per-app
 * proxy, excluded routes, inbound authorization…). True if a running tunnel should restart.
 */
bool applyAppSettings(Settings &settings, const QMap<QString, QString> &headers);

}  // namespace ProviderHeaders

}  // namespace limcore
