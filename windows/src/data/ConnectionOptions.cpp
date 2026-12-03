#include "data/ConnectionOptions.h"

#include "core/GeoData.h"
#include "data/ProviderHeaders.h"
#include "parser/ShareUrl.h"

#include <QRandomGenerator>

namespace limcore {

namespace {

const QString Alphanumeric = QStringLiteral("abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789");

QString token(int length)
{
    QString s;
    for (int i = 0; i < length; ++i) s += Alphanumeric[QRandomGenerator::system()->bounded(int(Alphanumeric.size()))];
    return s;
}

}  // namespace

QString TunnelMode::name() const
{
    switch (value) {
    case Mixed: return QStringLiteral("MIXED");
    case SystemProxy: return QStringLiteral("SYSTEM_PROXY");
    case Tun: return QStringLiteral("TUN");
    case ProxyOnly: return QStringLiteral("PROXY_ONLY");
    }
    return {};
}

TunnelMode TunnelMode::fromName(const QString &name)
{
    if (name == QLatin1String("MIXED")) return {Mixed};
    if (name == QLatin1String("SYSTEM_PROXY")) return {SystemProxy};
    if (name == QLatin1String("PROXY_ONLY")) return {ProxyOnly};
    return {Tun};
}

QString ConnectionOptions::perAppLimit(const QString &tunnelMode, const QString &tunProvider, const QString &tunCustom)
{
    const TunnelMode mode = TunnelMode::fromName(tunnelMode);
    if (mode.usesTun() && tunProvider == QLatin1String("TUN2PROXY")) return QStringLiteral("provider");
    if (mode.usesTun() && tunProvider == QLatin1String("SINGBOX") && !tunCustom.trimmed().isEmpty()) return QStringLiteral("custom");
    if (mode.value == TunnelMode::SystemProxy) return QStringLiteral("systemProxy");
    if (mode.value == TunnelMode::ProxyOnly) return QStringLiteral("proxyOnly");
    return {};
}

namespace {

/** Torrent clients that go direct with "Bypass torrents" (Xray process rules: exe names). */
const QStringList TorrentClients = [] {
    QStringList names{
        QStringLiteral("qbittorrent"), QStringLiteral("utorrent"), QStringLiteral("bittorrent"), QStringLiteral("utweb"),
        QStringLiteral("transmission-qt"), QStringLiteral("transmission-gtk"), QStringLiteral("transmission-daemon"),
        QStringLiteral("deluge"), QStringLiteral("deluged"), QStringLiteral("ktorrent"), QStringLiteral("tixati"),
        QStringLiteral("biglybt"), QStringLiteral("vuze"), QStringLiteral("frostwire"), QStringLiteral("aria2c"),
        QStringLiteral("fdm"), QStringLiteral("motrix"), QStringLiteral("picotorrent"), QStringLiteral("fragments"),
    };
#ifdef Q_OS_WIN
    for (QString &name : names) name += QStringLiteral(".exe");
#endif
    return names;
}();

}  // namespace

ConfigTweaks ConnectionOptions::configTweaks(const Profile *profile, bool forDelayTest)
{
    ConfigTweaks t;
    t.fragment = m_settings.fragment();
    t.mux = m_settings.mux();
    t.sniffing = forDelayTest || m_settings.flag(QStringLiteral("sniffing"));
    if (!forDelayTest && m_settings.flag(QStringLiteral("local_dns"))) t.localDnsPort = m_settings.number(QStringLiteral("local_dns_port"));
    if (forDelayTest) return t;
    t.dnsThroughVpn = m_settings.flag(QStringLiteral("dns_through_vpn"));
    if (m_settings.flag(QStringLiteral("torrent_bypass"))) {
        t.torrentBypass = true;
        t.torrentProcesses = TorrentClients;
    }
    // As in Happ, a routing profile's rules don't apply to a JSON config (it routes on its own);
    // only the profile's geo files (ConnectionManager::prepareAssets) and Tunnel DNS are used for it.
    if (const auto routing = routingFor(profile); routing && !routing->restricted) {
        t.routing = routing->entry.profile;
        const QString dir = geoDirOf(routing->entry.profile.id);
        if (!dir.isEmpty()) {
            t.geoipTags = GeoData::tagSet(dir + QStringLiteral("/geoip.dat"));
            t.geositeTags = GeoData::tagSet(dir + QStringLiteral("/geosite.dat"));
        }
        const QString ipMode = m_settings.text(QStringLiteral("ip_mode"));
        t.dnsQueryStrategy = ipMode == QLatin1String("IPV4") ? QStringLiteral("UseIPv4") : QStringLiteral("UseIP");
    }
    if (auto proxy = localProxy(profile)) {
        // In proxy-only mode the SOCKS inbound is the core's main inbound (see proxyModeInbound).
        if (proxyMode()) {
            proxy->socks.reset();
            if (proxy->http) t.localProxy = proxy;
        } else {
            t.localProxy = proxy;
        }
    }
    return t;
}

QPair<QString, QString> ConnectionOptions::inboundAccount(const QString &protocol, const Profile *profile)
{
    const bool socks = protocol == QLatin1String("socks");
    // As in Happ: while connections are shared with the LAN, the inbounds take no authorization.
    if (m_settings.flag(QStringLiteral("allow_lan"))) return {};
    const QString auth = m_settings.text(socks ? QStringLiteral("socks_auth") : QStringLiteral("http_auth"));
    if (auth == QLatin1String("MANUAL")) {
        return socks ? QPair<QString, QString>{m_settings.text(QStringLiteral("local_proxy_user")), m_settings.text(QStringLiteral("local_proxy_password"))}
                     : QPair<QString, QString>{m_settings.text(QStringLiteral("http_user")), m_settings.text(QStringLiteral("http_password"))};
    }
    if (auth == QLatin1String("FROM_JSON")) {
        // A JSON config's own account if its inbound has one; links get generated ones (Happ).
        if (profile && profile->isJson()) {
            if (auto account = XrayConfigBuilder::jsonInboundAccount(profile->xrayJson, protocol)) return *account;
            return {};
        }
        return autoProxyCredentials(protocol);
    }
    if (auth == QLatin1String("AUTO")) return autoProxyCredentials(protocol);
    return {};
}

LocalInbound ConnectionOptions::proxyModeInbound(const Profile *profile)
{
    const auto account = inboundAccount(QStringLiteral("socks"), profile);
    return LocalInbound::proxy(m_settings.number(QStringLiteral("local_socks_port")), m_settings.flag(QStringLiteral("allow_lan")), account.first,
                               account.second);
}

std::optional<LocalProxy> ConnectionOptions::localProxy(const Profile *profile)
{
    auto inbound = [&](bool enabled, int port, const QString &protocol) -> std::optional<ProxyInbound> {
        if (!enabled) return std::nullopt;
        const auto [user, password] = inboundAccount(protocol, profile);
        return ProxyInbound{port, user, password};
    };
    const auto &s = m_settings;
    LocalProxy proxy;
    // As in Happ, the SOCKS5 inbound is always there; HTTP has its switch.
    proxy.socks = inbound(true, s.number(QStringLiteral("local_socks_port")), QStringLiteral("socks"));
    proxy.http = inbound(s.flag(QStringLiteral("local_http")), s.number(QStringLiteral("local_http_port")), QStringLiteral("http"));
    if (!proxy.socks && !proxy.http) return std::nullopt;
    proxy.allowLan = s.flag(QStringLiteral("allow_lan"));
    return proxy;
}

QPair<QString, QString> ConnectionOptions::autoProxyCredentials(const QString &protocol)
{
    // Each inbound has its own generated account (Happ: happ-socks / happ-http).
    const bool socks = protocol != QLatin1String("http");
    const QString userKey = socks ? QStringLiteral("auto_proxy_user") : QStringLiteral("auto_http_user");
    const QString passwordKey = socks ? QStringLiteral("auto_proxy_password") : QStringLiteral("auto_http_password");
    if (m_settings.text(userKey).isEmpty()) {
        m_settings.set(userKey, QStringLiteral("limcore_") + token(6));
        m_settings.set(passwordKey, token(20));
    }
    return {m_settings.text(userKey), m_settings.text(passwordKey)};
}

QString ConnectionOptions::ownerOf(const Profile &profile) { return profile.subscriptionId.isEmpty() ? RoutingStore::ServerList : profile.subscriptionId; }

std::optional<ActiveRouting> ConnectionOptions::routingFor(const Profile *profile) const
{
    if (!profile || !m_routing || m_withoutRouting) return std::nullopt;
    const QString ownerId = ownerOf(*profile);
    const RoutingOwner *owner = m_routing->owner(ownerId);
    if (!owner || owner->providerDisabled) return std::nullopt;
    // A JSON subscription's routing isn't the user's switch: on unless its provider turned it off.
    if (!owner->enabled && !jsonOwner(ownerId)) return std::nullopt;
    const RoutingEntry *entry = owner->selectedEntry();
    // A new profile waits for its geo files: until then the connection goes without it.
    if (!entry || entry->notAvailable) return std::nullopt;
    return ActiveRouting{*entry, ownerId, profile->isJson()};
}

bool ConnectionOptions::applyProviderHeaders(const Subscription &subscription, const SubscriptionMeta &meta, bool firstDownload)
{
    // Like Happ, app-wide settings from a provider are taken when the subscription is added;
    // later updates don't override what the user changed since.
    const bool tunnelChanged = firstDownload && ProviderHeaders::applyAppSettings(m_settings, meta.headers);
    // Routing changes apply on the next connect, as the user's own.
    onProviderRouting(subscription, meta);
    return tunnelChanged;
}

QString ConnectionOptions::geoUserAgent(const QString &key)
{
    static const QHash<QString, QString> agents{
        {QStringLiteral("chrome-android"), QStringLiteral("Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Mobile Safari/537.36")},
        {QStringLiteral("chrome-win"), QStringLiteral("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36")},
        {QStringLiteral("safari-mac"), QStringLiteral("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Safari/605.1.15")},
        {QStringLiteral("safari-ios"), QStringLiteral("Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1")},
        {QStringLiteral("firefox"), QStringLiteral("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:142.0) Gecko/20100101 Firefox/142.0")},
        {QStringLiteral("limcore"), QStringLiteral("LimCore/") + QStringLiteral(LIMCORE_VERSION)},
    };
    return agents.value(key, agents.value(QStringLiteral("chrome-win")));
}

SubscriptionDefaults ConnectionOptions::subscriptionDefaults() const
{
    SubscriptionDefaults d;
    d.sendHwid = m_settings.flag(QStringLiteral("sub_send_hwid"));
    d.device = m_settings.customDevice();
    d.timeoutSeconds = m_settings.number(QStringLiteral("sub_timeout"));
    d.sort = serverSortFromName(m_settings.text(QStringLiteral("sub_sort"))).value_or(ServerSort::None);
    d.rejectDuplicates = m_settings.flag(QStringLiteral("reject_duplicates"));
    return d;
}

}  // namespace limcore
