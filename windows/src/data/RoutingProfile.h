#pragma once

#include <QJsonObject>
#include <QList>
#include <QMap>
#include <QString>
#include <QPair>
#include <QStringList>
#include <functional>
#include <optional>

namespace limcore {

struct StoredData;

/**
 * A routing profile in the spirit of Happ's (docs/happ-spec/routing.md): domains/IPs that go
 * through the proxy, direct or are blocked (Xray syntax: domain:, full:, regexp:, geosite:,
 * geoip:, CIDRs) in the order routeOrder names, whether everything else uses the proxy, the
 * remote and domestic DNS servers and the profile's own geo files. A profile belongs to one
 * owner (the server list or a subscription), where its name is its identity.
 */
struct RoutingProfile {
    /** Stable id: names the profile's geo folder (AppPaths::geoDir), which the service keys by it. */
    QString id;
    QString name;
    QStringList directDomains, directIps, proxyDomains, proxyIps, blockDomains, blockIps;
    /** Xray routing.domainStrategy: AsIs, IPIfNonMatch or IPOnDemand. */
    QString domainStrategy = QStringLiteral("IPIfNonMatch");
    /** Off: only what the rules send through the proxy uses it, everything else goes direct. */
    bool globalProxy = true;
    /** Which outbound's lists come first: one of RouteOrders. */
    QString routeOrder = DefaultRouteOrder;
    /** DNS through the proxy: DoH (URL) or DoU (plain IP). */
    QString remoteDnsType = QStringLiteral("DoH");
    QString remoteDnsDomain;
    QString remoteDnsIp;
    /** DNS for direct domains, queried outside the tunnel. */
    QString domesticDnsType = QStringLiteral("DoU");
    QString domesticDnsDomain;
    QString domesticDnsIp;
    /** Static host → IP entries. */
    QMap<QString, QString> dnsHosts;
    /** Empty: a copy of the bundled file (profiles from before LimCore had per-profile geo URLs). */
    QString geoipUrl;
    QString geositeUrl;
    bool fakeDns = false;
    /** The payload's LastUpdated (unix seconds), import time if it had none. */
    qint64 lastUpdated = 0;

    /** A new profile with Happ's defaults: LAN direct, Cloudflare/Google DoH, Loyalsoldier geo files. */
    static RoutingProfile create(const QString &name);

    bool hasDns() const;
    bool isEmpty() const;
    bool hasGeoFiles() const { return !geoipUrl.trimmed().isEmpty() || !geositeUrl.trimmed().isEmpty(); }
    /** The rules of one outbound ("proxy", "direct", "block"), sites or IPs. */
    QStringList sites(const QString &outbound) const;
    QStringList ips(const QString &outbound) const;
    void setRules(const QString &outbound, const QStringList &sites, const QStringList &ips);
    /** Same rules, DNS and URLs (ignores id, name and lastUpdated). */
    bool sameContent(const RoutingProfile &other) const;

    /** Our stored form (the Kotlin apps' RoutingProfile JSON plus routeOrder/lastUpdated). */
    QJsonObject toJson() const;
    static RoutingProfile fromJson(const QJsonObject &o);

    /** Happ's payload object (5.4): its keys in Happ's order, which QJsonObject's sorting gives. */
    QJsonObject happJson() const;
    /** happ://routing/add/ + base64 of the pretty-printed payload; Happ, INCY and LimCore read it. */
    static QString exportLink(const RoutingProfile &profile);
    /** The same payload as plain JSON. */
    static QString exportJson(const RoutingProfile &profile);

    /**
     * The list editor's text (2.4): one piece per line or comma; geoip:, IPv4/IPv6 addresses and
     * networks are IPs, everything else (geosite:, domain:, regexp:, full:, plain names) is sites.
     */
    static QPair<QStringList, QStringList> classify(const QString &text);
    static QString addLocalNetworks(const QString &text);
    static bool isIpRule(const QString &rule);

    static inline const QString DnsDoh = QStringLiteral("DoH");
    static inline const QString DnsDou = QStringLiteral("DoU");
    static inline const QString DefaultRouteOrder = QStringLiteral("block-direct-proxy");
    static const QStringList RouteOrders;
    static const QStringList DomainStrategies;
    /** The LAN networks Happ puts into Direct IP (also the list editor's "Add LAN addresses"). */
    static const QStringList LanNetworks;
    static const QString DefaultGeoipUrl;
    static const QString DefaultGeositeUrl;
    static constexpr int MaxNameLength = 127;
};

/** What a routing link or payload asks for (5.1). */
struct RoutingImport {
    enum class Action { Add, OnAdd, Off };
    Action action = Action::Add;
    std::optional<RoutingProfile> profile;
    /** Empty, or the message for the user: invalid data, invalid name. */
    QString error;
    /** v2RayTun: rules that couldn't be expressed (port/network-only, unknown outbound). */
    int skippedRules = 0;
    /** Converted from v2RayTun's routing object. */
    bool v2rayTun = false;
    /** The payload had LastUpdated (v2RayTun's never does). */
    bool hasLastUpdated = false;

    bool ok() const { return action == Action::Off || profile.has_value(); }

    /**
     * happ://, limcore://, incy:// routing/add|onadd/<base64>, routing/off,
     * v2raytun://import_route/<base64>, a bare base64 payload (Happ's or v2RayTun's routing
     * object) or the JSON itself. Keys are case-insensitive.
     */
    static RoutingImport parse(const QString &text);
    /** Whether [text] is one of the routing links above (subscription body lines). */
    static bool isLink(const QString &text);
    /** Happ/INCY payload JSON (5.2). */
    static RoutingImport fromHapp(const QJsonObject &payload);
    /** v2RayTun's Xray routing object (6.2). */
    static RoutingImport fromV2RayTun(const QJsonObject &routing);
};

/** Download state of one geo file (kept per profile, not exported). */
struct GeoFileState {
    /** Unix seconds of the last good download; 0 = never. */
    qint64 time = 0;
    qint64 size = 0;
};

/** A profile with what LimCore keeps beside it: geo state, the provider's default and a pending update. */
struct RoutingEntry {
    RoutingProfile profile;
    GeoFileState geoip, geosite;
    /** The geo files are missing or damaged (red icon, the editor's strip). */
    bool geoError = false;
    /** A new profile whose geo files haven't been downloaded yet: not selectable. */
    bool notAvailable = false;
    /** The profile as last imported ("Set default rules", provider updates). */
    std::optional<RoutingProfile> snapshot;
    /** An update waiting for its geo files; replaces the profile once they are in (5.3). */
    std::optional<RoutingProfile> pending;
    /** When a provider update last refreshed the geo files (at most weekly). */
    qint64 providerGeoAt = 0;
    /** Old snapshots use the original folder. Flip only after both files pass validation. */
    bool geoAlternate = false;

    QJsonObject toJson() const;
    static RoutingEntry fromJson(const QJsonObject &o);
};

/** One owner's routing: the server list (ServerList) or a subscription by id. */
struct RoutingOwner {
    QString id;
    /** «Включить маршрутизацию». */
    bool enabled = false;
    /** The selected profile's name. */
    QString selected;
    /** «Игнорировать импорт роутинга»: the provider's routing payloads are skipped. */
    bool ignoreProfile = false;
    /** The provider turned routing off (routing-enable: 0 or routing/off). */
    bool providerDisabled = false;
    QList<RoutingEntry> profiles;

    RoutingEntry *find(const QString &name);
    const RoutingEntry *find(const QString &name) const;
    const RoutingEntry *selectedEntry() const { return find(selected); }

    QJsonObject toJson() const;
    static RoutingOwner fromJson(const QJsonObject &o);
};

/** Routing profiles before per-owner profiles: one global list and the active one (settings "routing"). */
struct RoutingState {
    QList<RoutingProfile> profiles;
    QString activeId;

    const RoutingProfile *active() const;
    const RoutingProfile *find(const QString &id) const;

    QJsonObject toJson() const;
    static RoutingState fromJson(const QJsonObject &o);
};

/** Every owner's routing, kept in routing.json. */
struct RoutingStore {
    /** The owner id of the server list (Happ's subscription id 0). */
    static inline const QString ServerList = QStringLiteral("0");

    QList<RoutingOwner> owners;

    RoutingOwner *owner(const QString &id);
    const RoutingOwner *owner(const QString &id) const;
    /** The owner, added if it isn't there yet. */
    RoutingOwner &ensure(const QString &id);
    /** The entry with this profile id in any owner. */
    const RoutingEntry *byId(const QString &profileId) const;

    QJsonObject toJson() const;
    static RoutingStore fromJson(const QJsonObject &o);

    /**
     * Today's global profiles moved to the owners (spec 7): all to the server list, the active one
     * selected there; profiles a subscription was tied to move to it; subscriptions that used the
     * active one get a copy of it. [newId] makes the ids of copies (their geo folders differ);
     * [copies] gets copy id → original id, so their files can be copied.
     */
    static RoutingStore migrate(const RoutingState &old, const StoredData &data, const std::function<QString()> &newId,
                               QMap<QString, QString> *copies = nullptr);
};

/** Xray "fragment" of the TLS ClientHello (and optional UDP noise) against DPI. */
struct FragmentSettings {
    bool enabled = false;
    /** "tlshello" or a packet range such as "1-3". */
    QString packets = QStringLiteral("tlshello");
    QString length = QStringLiteral("50-100");
    QString interval = QStringLiteral("10-20");
    QString maxSplit = QStringLiteral("100-200");
    /** UDP noise before connections (freedom "noises"), independent of fragmentation. */
    bool noises = false;
    /**
     * rand, randrange, str, hex or base64. noisePacket holds one noise per line: a length range
     * (rand, randrange) or the packet itself.
     */
    QString noiseType = QStringLiteral("rand");
    QString noisePacket = QStringLiteral("10-20");
    /** randrange: the bytes' range, "0-255" (C5). */
    QString noiseRange = QStringLiteral("0-255");
    QString noiseDelay = QStringLiteral("10-16");

    /** Whether the "fragment" freedom outbound is needed at all. */
    bool active() const { return enabled || noises; }
};

/** Xray mux options (Happ: TCP connections, XUDP connections, QUIC handling). */
struct MuxSettings {
    bool enabled = false;
    /** -1…1024; -1 turns TCP multiplexing off. */
    int concurrency = 8;
    int xudpConcurrency = 16;
    /** reject, allow or skip. */
    QString xudpProxyUDP443 = QStringLiteral("reject");
};

}  // namespace limcore
