#pragma once

#include <QJsonObject>
#include <QList>
#include <QMap>
#include <QString>
#include <QStringList>
#include <optional>

namespace limcore {

/**
 * User routing applied on top of any server config, in the spirit of Happ's routing profiles:
 * domains/IPs that go direct, through the proxy or are blocked (Xray syntax: domain:, full:,
 * regexp:, geosite:, geoip:, CIDRs), whether everything else uses the proxy, DNS servers and
 * optional geo files of its own.
 */
struct RoutingProfile {
    QString id;
    QString name;
    QStringList directDomains, directIps, proxyDomains, proxyIps, blockDomains, blockIps;
    /** Xray routing.domainStrategy: AsIs, IPIfNonMatch or IPOnDemand. */
    QString domainStrategy = QStringLiteral("IPIfNonMatch");
    /** Off: only the proxy lists use the proxy, everything else goes direct. */
    bool globalProxy = true;
    /** DNS through the proxy: DoH (https URL or host) or DoU (plain IP). */
    QString remoteDnsType = QStringLiteral("DoH");
    QString remoteDnsDomain;
    QString remoteDnsIp;
    /** DNS for direct domains, queried outside the tunnel. */
    QString domesticDnsType = QStringLiteral("DoU");
    QString domesticDnsDomain;
    QString domesticDnsIp;
    /** Static host → IP entries. */
    QMap<QString, QString> dnsHosts;
    QString geoipUrl;
    QString geositeUrl;
    bool fakeDns = false;

    bool hasDns() const;
    bool isEmpty() const;
    bool hasGeoFiles() const { return !geoipUrl.trimmed().isEmpty() || !geositeUrl.trimmed().isEmpty(); }

    /** Our stored form (the Kotlin apps' RoutingProfile JSON). */
    QJsonObject toJson() const;
    static RoutingProfile fromJson(const QJsonObject &o);

    /**
     * Happ's format (Name, GlobalProxy, DirectSites…) or our JSON; plain, base64 or a
     * happ://routing/add|onadd link. Empty if nothing usable is found.
     */
    static std::optional<RoutingProfile> import(const QString &text);
    /** Happ's JSON format, so profiles move between LimCore and Happ. */
    static QString exportJson(const RoutingProfile &profile);
    static QString exportLink(const RoutingProfile &profile);

    static inline const QString DnsDoh = QStringLiteral("DoH");
    static inline const QString DnsDou = QStringLiteral("DoU");
    static const QStringList DomainStrategies;
};

/** Routing profiles and the active one (empty = the server config's routing only). */
struct RoutingState {
    QList<RoutingProfile> profiles;
    QString activeId;

    const RoutingProfile *active() const;
    const RoutingProfile *find(const QString &id) const;

    QJsonObject toJson() const;
    static RoutingState fromJson(const QJsonObject &o);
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
    /** rand, str, hex or base64. */
    QString noiseType = QStringLiteral("rand");
    QString noisePacket = QStringLiteral("10-20");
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
