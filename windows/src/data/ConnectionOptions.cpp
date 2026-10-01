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

ConfigTweaks ConnectionOptions::configTweaks(const Profile *profile, bool forDelayTest)
{
    ConfigTweaks t;
    t.fragment = m_settings.fragment();
    t.mux = m_settings.mux();
    t.sniffing = forDelayTest || m_settings.flag(QStringLiteral("sniffing"));
    if (!forDelayTest && m_settings.flag(QStringLiteral("local_dns"))) t.localDnsPort = m_settings.number(QStringLiteral("local_dns_port"));
    if (forDelayTest) return t;
    if (auto routing = routingFor(profile)) t.routing = forServer(*routing, profile);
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

LocalInbound ConnectionOptions::proxyModeInbound(const Profile *profile)
{
    const QString auth = m_settings.text(QStringLiteral("socks_auth"));
    QPair<QString, QString> account;
    if (auth == QLatin1String("MANUAL")) {
        account = {m_settings.text(QStringLiteral("local_proxy_user")), m_settings.text(QStringLiteral("local_proxy_password"))};
    } else if (auth == QLatin1String("AUTO")) {
        account = autoProxyCredentials();
    } else if (auth == QLatin1String("FROM_JSON") && profile && profile->isJson()) {
        account = XrayConfigBuilder::jsonInboundAccount(profile->xrayJson, QStringLiteral("socks")).value_or(QPair<QString, QString>());
    }
    return LocalInbound::proxy(m_settings.number(QStringLiteral("local_socks_port")), m_settings.flag(QStringLiteral("allow_lan")), account.first,
                               account.second);
}

std::optional<LocalProxy> ConnectionOptions::localProxy(const Profile *profile)
{
    auto inbound = [&](bool enabled, int port, const QString &auth, const QString &user, const QString &password,
                       const QString &protocol) -> std::optional<ProxyInbound> {
        if (!enabled) return std::nullopt;
        if (auth == QLatin1String("MANUAL")) return ProxyInbound{port, user, password};
        if (auth == QLatin1String("AUTO")) {
            const auto [u, p] = autoProxyCredentials();
            return ProxyInbound{port, u, p};
        }
        if (auth == QLatin1String("FROM_JSON") && profile && profile->isJson())
            if (auto account = XrayConfigBuilder::jsonInboundAccount(profile->xrayJson, protocol)) return ProxyInbound{port, account->first, account->second};
        return ProxyInbound{port, {}, {}};
    };
    const auto &s = m_settings;
    LocalProxy proxy;
    proxy.socks = inbound(s.flag(QStringLiteral("local_proxy")), s.number(QStringLiteral("local_socks_port")), s.text(QStringLiteral("socks_auth")),
                          s.text(QStringLiteral("local_proxy_user")), s.text(QStringLiteral("local_proxy_password")), QStringLiteral("socks"));
    proxy.http = inbound(s.flag(QStringLiteral("local_http")), s.number(QStringLiteral("local_http_port")), s.text(QStringLiteral("http_auth")),
                         s.text(QStringLiteral("http_user")), s.text(QStringLiteral("http_password")), QStringLiteral("http"));
    if (!proxy.socks && !proxy.http) return std::nullopt;
    proxy.allowLan = s.flag(QStringLiteral("allow_lan"));
    return proxy;
}

QPair<QString, QString> ConnectionOptions::autoProxyCredentials()
{
    if (m_settings.text(QStringLiteral("auto_proxy_user")).isEmpty()) {
        m_settings.set(QStringLiteral("auto_proxy_user"), QStringLiteral("limcore_") + token(6));
        m_settings.set(QStringLiteral("auto_proxy_password"), token(20));
    }
    return {m_settings.text(QStringLiteral("auto_proxy_user")), m_settings.text(QStringLiteral("auto_proxy_password"))};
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
