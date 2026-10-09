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

/**
 * How Settings shape the config a server runs with, and what providers may change in them
 * (the Kotlin apps' ConnectionOptions).
 */
class ConnectionOptions {
public:
    ConnectionOptions(Settings &settings, ProfileRepository &repository) : m_settings(settings), m_repository(repository) {}

    /** A routing profile was added or changed: its own geo files (if any) should be downloaded. */
    std::function<void(const RoutingProfile &)> onRoutingProfileChanged = [](const RoutingProfile &) {};

    TunnelMode tunnelMode() const { return m_forcedMode ? *m_forcedMode : TunnelMode::fromName(m_settings.text(QStringLiteral("desktop_tunnel_mode"))); }
    /** A mode that wins over the setting (Linux --headless: TUN, the only one Game Mode can use). */
    void forceTunnelMode(std::optional<TunnelMode> mode) { m_forcedMode = mode; }
    /** Without a TUN the core's SOCKS inbound is the main one (Android's ConnectionMode.PROXY). */
    bool proxyMode() const { return !tunnelMode().usesTun(); }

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

    /** Imports a routing profile (Happ's payload); one with the same name is replaced. */
    std::optional<RoutingProfile> addRoutingProfile(const QString &payload, bool activate);
    /** App-wide settings and the routing profile a provider sends; true if a connection should restart. */
    bool applyProviderHeaders(const Subscription &subscription, const SubscriptionMeta &meta, bool firstDownload);
    SubscriptionDefaults subscriptionDefaults() const;
    /** The routing profile that applies to [profile]'s connection (its subscription's or the active one). */
    std::optional<RoutingProfile> routingFor(const Profile *profile) const;
    /** User-Agents for geo file downloads (Happ's names), by setting key. */
    static QString geoUserAgent(const QString &key);

private:
    std::optional<TunnelMode> m_forcedMode;

    Settings &m_settings;
    ProfileRepository &m_repository;
};

}  // namespace limcore
