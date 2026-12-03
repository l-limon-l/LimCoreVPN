#pragma once

#include "data/Models.h"
#include "data/ProfileRepository.h"
#include "data/RoutingProfile.h"
#include "data/Settings.h"
#include "parser/SubscriptionParser.h"
#include "xray/XrayConfigBuilder.h"

#include <QPair>
#include <functional>
#include <optional>

namespace limcore {

/** How the desktop app points Windows at the core (setting desktop_tunnel_mode). */
struct TunnelMode {
    enum Value { Mixed, SystemProxy, Tun, ProxyOnly };
    Value value = Tun;

    /** Xray's tun inbound (Wintun) carries every app; needs the LimCore service. */
    bool usesTun() const { return value == Tun || value == Mixed; }
    /** The Windows system proxy points at the core's HTTP inbound. */
    bool setsSystemProxy() const { return value == SystemProxy || value == Mixed; }

    QString name() const;
    static TunnelMode fromName(const QString &name);
    bool operator==(const TunnelMode &) const = default;
};

/** The routing profile a connection uses, and whose it is. */
struct ActiveRouting {
    RoutingEntry entry;
    QString ownerId;
    /** A JSON config keeps its own routing: only the profile's geo files and Tunnel DNS are used. */
    bool restricted = false;
};

/**
 * How Settings shape the config a server runs with, and what providers may change in them
 * (the Kotlin apps' ConnectionOptions).
 */
class ConnectionOptions {
public:
    ConnectionOptions(Settings &settings, ProfileRepository &repository) : m_settings(settings), m_repository(repository) {}

    /** A subscription download's routing: its header and body links (RoutingManager::applyProvider). */
    std::function<void(const Subscription &, const SubscriptionMeta &)> onProviderRouting = [](const Subscription &, const SubscriptionMeta &) {};
    /** The owners' routing profiles (RoutingManager); none: no routing at all. */
    void setRouting(const RoutingStore *store) { m_routing = store; }
    /** The folder with a profile's geo files (RoutingManager::geoDir). */
    std::function<QString(const QString &profileId)> geoDirOf = [](const QString &) { return QString(); };
    /** Whether an owner is a subscription of full Xray JSON configs (RoutingManager::isJsonOwner). */
    std::function<bool(const QString &ownerId)> jsonOwner = [](const QString &) { return false; };
    /** "Запустить" in the geo error dialog: connections leave the routing profile out until the user disconnects. */
    void setWithoutRouting(bool on) { m_withoutRouting = on; }
    bool withoutRouting() const { return m_withoutRouting; }

    TunnelMode tunnelMode() const { return m_forcedMode ? *m_forcedMode : TunnelMode::fromName(m_settings.text(QStringLiteral("desktop_tunnel_mode"))); }
    /** A mode that wins over the setting (Linux --headless: TUN, the only one Game Mode can use). */
    void forceTunnelMode(std::optional<TunnelMode> mode) { m_forcedMode = mode; }
    /** Without a TUN the core's SOCKS inbound is the main one (Android's ConnectionMode.PROXY). */
    bool proxyMode() const { return !tunnelMode().usesTun(); }

    /**
     * C12: why per-app proxy can't (fully) work with these settings, for the line under its row:
     * "provider" (TUN through tun2proxy, which has no process rules), "custom" (sing-box with the
     * user's own configuration), "systemProxy" (only apps that use the system proxy), "proxyOnly"
     * (only apps pointed at the local proxy) or "" (works for every app).
     */
    static QString perAppLimit(const QString &tunnelMode, const QString &tunProvider, const QString &tunCustom);

    /**
     * Options from Settings applied on top of every server config. Delay tests run a second
     * core next to the connection, so they get no local proxy (its ports are taken) and no
     * routing profile (they measure the server itself). A subscription can turn routing off
     * or pick its own profile for its servers.
     */
    ConfigTweaks configTweaks(const Profile *profile = nullptr, bool forDelayTest = false);
    /** The main inbound in proxy-only mode: the SOCKS port and authorization from Settings → Inbounds. */
    LocalInbound proxyModeInbound(const Profile *profile);
    /** The SOCKS/HTTP inbounds from Settings → Inbounds with their authorization resolved. */
    std::optional<LocalProxy> localProxy(const Profile *profile);
    /** Credentials of the "auto" authorization mode, generated on first use and kept. */
    QPair<QString, QString> autoProxyCredentials(const QString &protocol = QStringLiteral("socks"));
    /** The account an inbound ("socks" or "http") gets for [profile] from its authorization mode; empty = none. */
    QPair<QString, QString> inboundAccount(const QString &protocol, const Profile *profile);

    /** App-wide settings and the routing a provider sends; true if a connection should restart. */
    bool applyProviderHeaders(const Subscription &subscription, const SubscriptionMeta &meta, bool firstDownload);
    SubscriptionDefaults subscriptionDefaults() const;
    /**
     * The routing profile [profile]'s connection uses: the selected one of its owner (its
     * subscription, or the server list) while routing is on there and the profile's geo files
     * have arrived. JSON subscriptions are always on unless their provider turned it off.
     */
    std::optional<ActiveRouting> routingFor(const Profile *profile) const;
    /** The owner of a server's routing: its subscription, or the server list. */
    static QString ownerOf(const Profile &profile);
    /** User-Agents for geo file downloads (Happ's names), by setting key. */
    static QString geoUserAgent(const QString &key);

private:
    std::optional<TunnelMode> m_forcedMode;
    const RoutingStore *m_routing = nullptr;
    bool m_withoutRouting = false;

    Settings &m_settings;
    ProfileRepository &m_repository;
};

}  // namespace limcore
