#include "data/ConnectionOptions.h"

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

bool sameProfile(const RoutingProfile &a, const RoutingProfile &b) { return a.toJson() == b.toJson(); }

/** As in Happ, a JSON config keeps its own DNS; a routing profile's DNS applies to share links. */
RoutingProfile forServer(RoutingProfile routing, const Profile *profile)
{
    if (!profile || !profile->isJson()) return routing;
    routing.remoteDnsDomain.clear();
    routing.remoteDnsIp.clear();
    routing.domesticDnsDomain.clear();
    routing.domesticDnsIp.clear();
    routing.dnsHosts.clear();
    return routing;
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
    // byedpi runs with the connection (the core starts it), so delay tests go without it.
    if (m_settings.flag(QStringLiteral("byedpi"))) t.byedpiArgs = m_settings.text(QStringLiteral("byedpi_args")).trimmed();
    // As in Happ, a routing profile's rules don't apply to a JSON config (it routes on its own);
    // only the profile's geo files are used for it (ConnectionManager::prepareAssets).
    if (profile && profile->isJson()) {
    } else if (auto routing = routingFor(profile)) {
        t.routing = forServer(*routing, profile);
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

std::optional<RoutingProfile> ConnectionOptions::routingFor(const Profile *profile) const
{
    const RoutingState routing = m_settings.routing();
    auto active = [&]() -> std::optional<RoutingProfile> {
        if (const auto *p = routing.active()) return *p;
        return std::nullopt;
    };
    const Subscription *subscription = profile && !profile->subscriptionId.isEmpty() ? m_repository.subscription(profile->subscriptionId) : nullptr;
    if (!subscription) return active();
    if (!subscription->routingEnabled) return std::nullopt;
    if (const auto *own = subscription->routingProfileId.isEmpty() ? nullptr : routing.find(subscription->routingProfileId)) return *own;
    return active();
}

std::optional<RoutingProfile> ConnectionOptions::addRoutingProfile(const QString &payload, bool activate)
{
    auto imported = RoutingProfile::import(payload);
    if (!imported) return std::nullopt;
    RoutingState state = m_settings.routing();
    for (const auto &p : state.profiles)
        if (p.name == imported->name) imported->id = p.id;
    state.profiles.removeIf([&](const RoutingProfile &p) { return p.id == imported->id; });
    state.profiles << *imported;
    if (activate) state.activeId = imported->id;
    m_settings.setRouting(state);
    onRoutingProfileChanged(*imported);
    return imported;
}

bool ConnectionOptions::applyProviderHeaders(const Subscription &subscription, const SubscriptionMeta &meta, bool firstDownload)
{
    // Like Happ, app-wide settings from a provider are taken when the subscription is added;
    // later updates don't override what the user changed since.
    bool tunnelChanged = firstDownload && ProviderHeaders::applyAppSettings(m_settings, meta.headers);
    if (!meta.routing) return tunnelChanged;
    auto routing = RoutingProfile::import(after(*meta.routing, QStringLiteral("routing/onadd/"), *meta.routing));
    if (!routing) return tunnelChanged;
    RoutingState state = m_settings.routing();
    const RoutingProfile *same = nullptr;
    for (const auto &p : state.profiles)
        if (p.name == routing->name) same = &p;
    if (same) routing->id = same->id;
    if (!same || !sameProfile(*same, *routing)) {
        state.profiles.removeIf([&](const RoutingProfile &p) { return p.id == routing->id; });
        state.profiles << *routing;
        m_settings.setRouting(state);
        onRoutingProfileChanged(*routing);
        tunnelChanged = true;
    }
    if (subscription.routingProfileId != routing->id) {
        const QString id = routing->id;
        m_repository.updateSubscription(subscription.id, [id](Subscription &s) { s.routingProfileId = id; });
        tunnelChanged = true;
    }
    return tunnelChanged;
}

QString ConnectionOptions::geoUserAgent(const QString &key)
{
    static const QHash<QString, QString> agents{
        {QStringLiteral("chrome-android"), QStringLiteral("Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Mobile Safari/537.36")},
        {QStringLiteral("chrome-win"), QStringLiteral("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36")},
        {QStringLiteral("safari-mac"), QStringLiteral("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Safari/605.1.15")},
        {QStringLiteral("safari-ios"), QStringLiteral("Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1")},
        {QStringLiteral("firefox"), QStringLiteral("Mozilla/5.0 (X11; Linux x86_64; rv:142.0) Gecko/20100101 Firefox/142.0")},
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
