#pragma once

// The data LimCore keeps: servers (share links or full Xray JSON configs), subscriptions and
// the selection. Stored as profiles.json in the same shape the Kotlin apps use, so the file
// can move between them.

#include <QJsonObject>
#include <QList>
#include <QString>
#include <QStringList>
#include <optional>

namespace limcore {

enum class Protocol { Vless, Vmess, Trojan, Shadowsocks };

QString protocolName(Protocol p);   // "VLESS" as stored in JSON
QString protocolLabel(Protocol p);  // "VMess" as shown
std::optional<Protocol> protocolFromName(const QString &name);

/** A proxy server parsed from a share link: everything needed to build an Xray outbound. */
struct Outbound {
    Protocol protocol = Protocol::Vless;
    QString address;
    int port = 0;
    /** UUID for VLESS/VMess, password for Trojan/Shadowsocks. */
    QString credential;
    /** VLESS encryption, VMess security or Shadowsocks method. */
    QString encryption;
    QString flow;
    /** tcp, ws, grpc, xhttp, httpupgrade, kcp. */
    QString network = QStringLiteral("tcp");
    /** none, tls, reality. */
    QString security = QStringLiteral("none");
    QString sni;
    QString fingerprint;
    QStringList alpn;
    bool allowInsecure = false;
    /** SHA-256 of the server's certificate (or a CA of its chain), comma-separated; link key `pcs`. */
    QString pinnedPeerCertSha256;
    /** Names the certificate is checked against instead of the SNI, comma-separated; link key `vcn`. */
    QString verifyPeerCertByName;
    QString publicKey;
    QString shortId;
    QString spiderX;
    QString headerType;
    QString host;
    QString path;
    QString serviceName;
    QString mode;
    QString authority;
    /** Raw JSON of xhttp "extra" settings. */
    QString xhttpExtra;

    bool operator==(const Outbound &) const = default;

    QJsonObject toJson() const;
    static Outbound fromJson(const QJsonObject &o);
};

/**
 * One server the user can connect to: a complete Xray JSON config from a subscription
 * (xrayJson; the usual case, may contain balancers) or a parsed share link (outbound).
 */
struct Profile {
    QString id;
    QString name;
    QString subscriptionId;  // empty: added by hand
    std::optional<Outbound> outbound;
    QString xrayJson;  // empty: a share link
    /** Server used for latency tests; empty if unknown. */
    QString address;
    int port = 0;
    /** Provider's note shown under the name, e.g. "Wi-Fi / LTE". */
    QString description;
    /** Protocol summary of a JSON config's first proxy outbound. */
    QString transport;

    bool isJson() const { return !xrayJson.isEmpty(); }
    /** A routing.balancers array with at least one object excludes this profile from failover. */
    bool isBalancer() const;
    /** "VLESS / TCP / REALITY | JSON", as Happ shows it under the server name. */
    QString summary() const;

    QJsonObject toJson() const;
    static Profile fromJson(const QJsonObject &o);
};

enum class ServerSort { None, Ping, Name };
enum class AutoConnectType { LastUsed, LowestDelay, Random };

/** The provider's info block (sub-info-color/text/button-text/button-link). */
struct SubscriptionInfo {
    QString text;
    QString color = QStringLiteral("blue");  // red, blue or green
    QString buttonText;
    QString buttonUrl;
};

struct Subscription {
    QString id;
    QString url;
    QString name;
    qint64 updatedAt = 0;  // ms since epoch
    /** Bytes; 0 means unknown. */
    qint64 upload = 0;
    qint64 download = 0;
    /** Bytes; 0 means unlimited. */
    qint64 total = 0;
    /** Unix seconds; 0 means never. */
    qint64 expire = 0;
    int updateIntervalHours = 0;
    QString supportUrl;
    QString webPageUrl;
    QString announce;
    bool pingOnOpen = false;
    /** ping-result: "TIME", "ICON" or empty; the user's choice in Settings → Ping wins. */
    QString pingResult;
    /** ping-color: "LATENCY", "AVAILABILITY" or empty; the user's choice wins. */
    QString pingColor;
    /** Name given by the user; overrides the provider's profile-title. */
    QString customName;
    bool pinned = false;
    bool hideSettings = false;
    /** The URL is never shown in the app. */
    bool encrypted = false;
    /** The user's own choice in «Edit» for hideSettings / encrypted; empty = none, the provider's headers apply. */
    std::optional<bool> hideSettingsByUser, encryptedByUser;
    /** Accept any TLS certificate when downloading. */
    bool allowInsecure = false;
    /** Also send the HWID as a cookie. */
    bool hwidInCookie = false;
    std::optional<bool> sendHwid;  // empty: as in Settings
    bool autoUpdate = true;
    int autoUpdateHours = 0;
    int effectiveIntervalHours(int globalHours) const
    {
        if (autoUpdateHours > 0) return autoUpdateHours;
        if (globalHours > 0) return globalHours;
        return updateIntervalHours > 0 ? updateIntervalHours : 24;
    }
    bool updateOnOpen = false;
    std::optional<ServerSort> sort;
    std::optional<int> requestTimeoutSeconds;
    // Routing before per-owner profiles (read once by RoutingStore::migrate; routing.json has it now).
    bool routingEnabled = true;
    QString routingProfileId;  // empty: the one active in Settings
    bool hwidRequired = false;
    std::optional<bool> autoSwitch;
    bool autoConnect = false;
    AutoConnectType autoConnectType = AutoConnectType::LastUsed;
    bool expireNotify = false;
    bool expireBanner = false;
    QString renewUrl;
    std::optional<SubscriptionInfo> info;
    QString fallbackUrl;
    QString userAgent;
    /** The provider sent change-user-agent in the last update: the field is its, not the user's (C9). */
    bool userAgentByProvider = false;
    /** «Уведомление после обновления» for this subscription; empty: as in Settings (C9). */
    std::optional<bool> notifyUpdates;
    // Device data sent for this subscription only (advanced settings); empty = the app-wide value.
    QString deviceHwid, deviceOs, deviceOsVersion, deviceModel;

    QString title() const { return customName.trimmed().isEmpty() ? name : customName; }

    QJsonObject toJson() const;
    static Subscription fromJson(const QJsonObject &o);

    static constexpr int DefaultRequestTimeout = 15;
};

/** Everything the app persists in profiles.json. */
struct StoredData {
    QList<Subscription> subscriptions;
    QList<Profile> profiles;
    QString selectedProfileId;

    QJsonObject toJson() const;
    static StoredData fromJson(const QJsonObject &o);

    const Profile *profile(const QString &id) const;
};

QString serverSortName(ServerSort s);
std::optional<ServerSort> serverSortFromName(const QString &name);
/** LAST_USED, LOWEST_DELAY, RANDOM (the settings' connect_to and profiles.json). */
QString autoConnectTypeName(AutoConnectType t);
AutoConnectType autoConnectTypeFromName(const QString &name);

}  // namespace limcore
