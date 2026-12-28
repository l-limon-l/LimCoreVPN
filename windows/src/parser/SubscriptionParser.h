#pragma once

#include "data/Models.h"
#include "data/RoutingProfile.h"
#include "parser/ShareLinkParser.h"

#include <QList>
#include <QMap>
#include <QString>
#include <optional>

namespace limcore {

/** One entry of a subscription or import: a share link or a full Xray config. */
struct ImportedServer {
    QString name;
    std::optional<Outbound> outbound;  // a share link
    QString json;                      // a full Xray config
    QString address;
    int port = 0;
    /** Short note from the provider, e.g. "Wi-Fi / LTE" (Happ's meta.serverDescription). */
    QString description;
    /** "VLESS / TCP / REALITY" of the first proxy outbound. */
    QString transport;

    bool isJson() const { return !json.isEmpty(); }
};

/**
 * Metadata a subscription server reports through HTTP headers (Happ/Remnawave conventions).
 * Optional values are empty when the header is absent, so the user's own choice stays.
 */
struct SubscriptionMeta {
    std::optional<QString> title;
    qint64 upload = 0, download = 0, total = 0, expire = 0;
    int updateIntervalHours = 0;
    QString supportUrl;
    QString webPageUrl;
    QString announce;
    std::optional<bool> pingOnOpen, hideSettings, hideUrl, pinned;
    /** ping-result: "TIME" or "ICON"; the user's own choice still wins. */
    std::optional<QString> pingResult;
    /** ping-color: "LATENCY" or "AVAILABILITY"; the user's own choice still wins. */
    std::optional<QString> pingColor;
    std::optional<ServerSort> sort;
    std::optional<bool> updateOnOpen, autoUpdate;
    std::optional<int> requestTimeoutSeconds;
    std::optional<bool> routingEnabled;
    /** A routing profile to import (happ://routing/add/…, routing/off, or v2RayTun's base64). */
    std::optional<QString> routing;
    /** Routing links found as lines of the body (routingLinks()). */
    QStringList routingLinks;
    bool expandNow = false;
    /** subscriptions-collapse: false keeps the subscription open (it can't be collapsed). */
    std::optional<bool> autoSwitch;
    std::optional<bool> autoConnect;
    std::optional<AutoConnectType> autoConnectType;
    std::optional<bool> expireNotify, expireBanner;
    std::optional<QString> renewUrl;
    std::optional<SubscriptionInfo> info;
    std::optional<QString> newUrl, newDomain, fallbackUrl, userAgent;
    std::optional<bool> hwidRequired;
    /** All headers, lower-cased, for app-wide settings a provider may set. */
    QMap<QString, QString> headers;
};

namespace SubscriptionParser {

struct Body {
    QList<ImportedServer> servers;
    QMap<QString, QString> parameters;
    QStringList routingLinks;
};

/** Decode and scan once for the download path. */
Body parseBody(const QString &body);

/**
 * Parses a subscription body or pasted text: a JSON array/object of Xray configs, base64 of
 * share links, share links one per line, or a WireGuard / AmneziaWG .conf.
 */
QList<ImportedServer> parse(const QString &body);

/** Routing links (happ://routing/…, v2raytun://import_route/…) among the body's lines, plain or base64. */
QStringList routingLinks(const QString &body);
/**
 * Happ's parameters as "#name: value" lines of the body (plain or base64), for subscriptions served
 * without a panel; names lowercased. Response headers of the same name win over them.
 */
QMap<QString, QString> bodyParams(const QString &body);

/** Reads metadata from response headers; names are matched case-insensitively. */
SubscriptionMeta parseMeta(const QMap<QString, QString> &headers);

/** Happ's boolean headers: "1"/"true" or "0"/"false". */
std::optional<bool> flag(const QString &value);

}  // namespace SubscriptionParser

}  // namespace limcore
