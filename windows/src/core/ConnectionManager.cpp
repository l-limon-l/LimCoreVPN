#include "core/ConnectionManager.h"

#include "core/AppLog.h"
#include "core/Lang.h"
#include "core/AppPaths.h"
#include "system/SystemProxy.h"
#include "vpn/Ipv4Routes.h"
#include "xray/ServerResolver.h"

#include <QDateTime>
#include <QElapsedTimer>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSaveFile>
#include <QSet>

namespace limcore {

namespace {

QJsonObject parse(const QString &json) { return QJsonDocument::fromJson(json.toUtf8()).object(); }
QString compact(const QJsonObject &o) { return QString::fromUtf8(QJsonDocument(o).toJson(QJsonDocument::Compact)); }
QString str(const QJsonObject &o, const char *key) { return o.value(QLatin1String(key)).toString(); }

QList<QJsonObject> objects(const QJsonValue &v)
{
    QList<QJsonObject> result;
    for (const auto &e : v.toArray())
        if (e.isObject()) result << e.toObject();
    return result;
}

QJsonArray toArray(const QList<QJsonObject> &list)
{
    QJsonArray a;
    for (const auto &o : list) a << o;
    return a;
}

/**
 * Puts [added] after the config's leading DNS rules (or in place of everything after them
 * when [replaceRest]) and adds the per-app freedom outbound the rules may point at.
 */
QJsonObject withDirectRules(QJsonObject config, const QList<QJsonObject> &added, bool replaceRest)
{
    QList<QJsonObject> outbounds = objects(config.value(QStringLiteral("outbounds")));
    QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
    const QList<QJsonObject> rules = objects(routing.value(QStringLiteral("rules")));
    QSet<QString> dnsTags;
    for (const auto &o : outbounds)
        if (str(o, "protocol") == QLatin1String("dns") && !str(o, "tag").isEmpty()) dnsTags.insert(str(o, "tag"));
    // The config's DNS rules (to its dns outbound) come first wherever they were: a chosen
    // app's own lookups must reach the DNS outbound, not follow the app through the proxy to
    // a resolver only the local network has (and with "only these apps" they'd be dropped).
    QList<QJsonObject> dnsRules, otherRules;
    for (const auto &r : rules)
        (r.contains(QStringLiteral("outboundTag")) && dnsTags.contains(str(r, "outboundTag")) ? dnsRules : otherRules) << r;
    QList<QJsonObject> newRules = dnsRules + added;
    if (!replaceRest) newRules += otherRules;
    bool hasDirect = false;
    for (const auto &o : outbounds) hasDirect = hasDirect || str(o, "tag") == DesktopConfig::PerAppDirectTag;
    if (!hasDirect) outbounds << QJsonObject{{QStringLiteral("tag"), DesktopConfig::PerAppDirectTag}, {QStringLiteral("protocol"), QStringLiteral("freedom")}};
    routing.insert(QStringLiteral("rules"), toArray(newRules));
    config.insert(QStringLiteral("routing"), routing);
    config.insert(QStringLiteral("outbounds"), toArray(outbounds));
    return config;
}

QJsonObject withIpv6Blocked(QJsonObject config)
{
    QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
    QJsonArray rules = routing.value(QStringLiteral("rules")).toArray();
    rules.prepend(QJsonObject{
        {QStringLiteral("inboundTag"), QJsonArray{XrayConfigBuilder::TunTag}},
        {QStringLiteral("ip"), QJsonArray{QStringLiteral("::/0")}},
        {QStringLiteral("outboundTag"), DesktopConfig::Block6Tag},
    });
    routing.insert(QStringLiteral("rules"), rules);
    QJsonArray outbounds = config.value(QStringLiteral("outbounds")).toArray();
    outbounds << QJsonObject{{QStringLiteral("tag"), DesktopConfig::Block6Tag}, {QStringLiteral("protocol"), QStringLiteral("blackhole")}};
    config.insert(QStringLiteral("routing"), routing);
    config.insert(QStringLiteral("outbounds"), outbounds);
    return config;
}

bool isIpv4(const QString &value) { return Cidr::parse(value.trimmed() + QStringLiteral("/32")).has_value(); }

}  // namespace

namespace DesktopConfig {

QString withWindowsTun(const QString &configJson, int mtu, const QString &dns, const QString &excludedRoutes, bool ipv4Only)
{
    QJsonObject config = parse(configJson);
    QList<Cidr> excluded;
    for (const QString &line : excludedRoutes.split(QLatin1Char('\n')))
        if (auto cidr = Cidr::parse(line.trimmed())) excluded << *cidr;
    QJsonArray routes;
    for (const Cidr &route : Ipv4Routes::complement(excluded)) routes << route.toString();
    routes << QStringLiteral("::/0");
    QJsonArray inbounds;
    for (const auto &v : config.value(QStringLiteral("inbounds")).toArray()) {
        QJsonObject inbound = v.toObject();
        if (!v.isObject() || str(inbound, "protocol") != QLatin1String("tun")) {
            inbounds << v;
            continue;
        }
        QJsonObject settings{
            {QStringLiteral("name"), TunName},
            {QStringLiteral("mtu"), mtu},
            {QStringLiteral("gateway"), QJsonArray{TunAddress4, TunAddress6}},
            {QStringLiteral("autoSystemRoutingTable"), routes},
            {QStringLiteral("autoOutboundsInterface"), QStringLiteral("auto")},
        };
        if (!dns.isEmpty()) settings.insert(QStringLiteral("dns"), QJsonArray{dns});
        inbound.insert(QStringLiteral("settings"), settings);
        inbounds << inbound;
    }
    config.insert(QStringLiteral("inbounds"), inbounds);
    if (ipv4Only) config = withIpv6Blocked(config);
    return compact(config);
}

QString withPerApp(const QString &configJson, const QString &mode, const QStringList &apps)
{
    QStringList chosen;
    for (const QString &app : apps)
        if (!app.trimmed().isEmpty()) chosen << app.trimmed();
    if (mode == QLatin1String("OFF") || chosen.isEmpty()) return configJson;
    const QJsonObject config = parse(configJson);
    const QList<QJsonObject> outbounds = objects(config.value(QStringLiteral("outbounds")));
    const QList<QJsonObject> rules = objects(config.value(QStringLiteral("routing")).toObject().value(QStringLiteral("rules")));
    // "Proxy" means wherever the config sends everything else: its catch-all balancer or first proxy.
    static const QSet<QString> CatchAllKeys{QStringLiteral("balancerTag"), QStringLiteral("network"), QStringLiteral("type"), QStringLiteral("ruleTag")};
    QPair<QString, QString> target;
    for (auto it = rules.crbegin(); it != rules.crend(); ++it) {
        if (!it->contains(QStringLiteral("balancerTag"))) continue;
        bool catchAll = true;
        for (const QString &key : it->keys()) catchAll = catchAll && CatchAllKeys.contains(key);
        if (catchAll) {
            target = {QStringLiteral("balancerTag"), str(*it, "balancerTag")};
            break;
        }
    }
    if (target.first.isEmpty()) {
        for (const auto &o : outbounds) {
            const QString protocol = str(o, "protocol");
            if (protocol == QLatin1String("freedom") || protocol == QLatin1String("blackhole") || protocol == QLatin1String("dns")) continue;
            if (!str(o, "tag").isEmpty()) target = {QStringLiteral("outboundTag"), str(o, "tag")};
            break;
        }
    }
    if (target.first.isEmpty()) return configJson;
    QJsonObject rule{{QStringLiteral("process"), QJsonArray::fromStringList(chosen)}};
    if (mode == QLatin1String("BYPASS")) rule.insert(QStringLiteral("outboundTag"), PerAppDirectTag);
    else rule.insert(target.first, target.second);
    QList<QJsonObject> added{rule};
    // Only the chosen apps use the proxy: whatever else reaches the core goes direct.
    const bool only = mode == QLatin1String("ON");
    if (only) added << QJsonObject{{QStringLiteral("network"), QStringLiteral("tcp,udp")}, {QStringLiteral("outboundTag"), PerAppDirectTag}};
    return compact(withDirectRules(config, added, only));
}

QString withoutTunIpv6(const QString &configJson)
{
    QJsonObject config = parse(configJson);
    QJsonArray inbounds;
    for (const auto &v : config.value(QStringLiteral("inbounds")).toArray()) {
        QJsonObject inbound = v.toObject();
        if (str(inbound, "protocol") == QLatin1String("tun")) {
            QJsonObject settings = inbound.value(QStringLiteral("settings")).toObject();
            for (const char *key : {"gateway", "autoSystemRoutingTable"}) {
                QJsonArray kept;
                for (const auto &e : settings.value(QLatin1String(key)).toArray())
                    if (!e.toString().contains(QLatin1Char(':'))) kept << e;
                settings.insert(QLatin1String(key), kept);
            }
            inbound.insert(QStringLiteral("settings"), settings);
        }
        inbounds << (v.isObject() ? QJsonValue(inbound) : v);
    }
    config.insert(QStringLiteral("inbounds"), inbounds);
    return compact(config);
}

}  // namespace DesktopConfig

namespace {

#ifdef Q_OS_LINUX
/** Whether the system has IPv6 at all (it can be turned off in the kernel or by sysctl). */
bool ipv6Enabled()
{
    if (!QFile::exists(QStringLiteral("/proc/net/if_inet6"))) return false;
    QFile all(QStringLiteral("/proc/sys/net/ipv6/conf/all/disable_ipv6"));
    return !all.open(QIODevice::ReadOnly) || all.readAll().trimmed() != "1";
}
#endif

}  // namespace

ConnectionManager::ConnectionManager(Settings &settings, ProfileRepository &repository, ConnectionOptions &options, TrafficStats &traffic,
                                     CoreClient &core, QObject *parent)
    : QObject(parent), m_settings(settings), m_repository(repository), m_options(options), m_trafficStats(traffic), m_core(core)
{
    m_statsTimer.setInterval(1000);
    connect(&m_statsTimer, &QTimer::timeout, this, &ConnectionManager::pollStats);
    m_reconnectTimer.setSingleShot(true);
    m_reconnectTimer.setInterval(500);
    connect(&m_reconnectTimer, &QTimer::timeout, this, [this] {
        if (holdReconnect()) return m_reconnectTimer.start();
        if (isUp()) connectSelected();
    });
}

void ConnectionManager::setStatus(State state, const QString &name, std::optional<TunnelMode> mode, qint64 since, const QString &error)
{
    m_state = state;
    m_profileName = name;
    m_mode = mode;
    m_since = since;
    m_error = error;
    emit statusChanged();
}

void ConnectionManager::toggle()
{
    if (isUp()) disconnectNow();
    else connectSelected();
}

void ConnectionManager::connectSelected()
{
    enqueue([this](auto finished) { connectStep(finished); });
}

void ConnectionManager::disconnectNow()
{
    m_reconnectTimer.stop();
    enqueue([this](auto finished) { disconnectStep(finished); });
}

void ConnectionManager::reconnectIfActive()
{
    if (isUp()) m_reconnectTimer.start();
}

void ConnectionManager::clearError()
{
    if (m_error.isEmpty()) return;
    m_error.clear();
    emit statusChanged();
}

void ConnectionManager::enqueue(Step step)
{
    m_queue.push_back(std::move(step));
    if (!m_running) runNext();
}

void ConnectionManager::runNext()
{
    if (m_queue.empty()) {
        m_running = false;
        return;
    }
    m_running = true;
    Step step = std::move(m_queue.front());
    m_queue.pop_front();
    step([this] { QMetaObject::invokeMethod(this, &ConnectionManager::runNext, Qt::QueuedConnection); });
}

void ConnectionManager::restoreSystemProxy()
{
    if (!m_systemProxySet) return;
    SystemProxy::restore();
    m_systemProxySet = false;
}

void ConnectionManager::connectStep(std::function<void()> finished)
{
    const Profile *selected = m_repository.selectedProfile();
    if (!selected) {
        setStatus(State::Disconnected, {}, std::nullopt, 0, Lang::t(QStringLiteral("Нет выбранного сервера"), QStringLiteral("No server selected")));
        return finished();
    }
    const Profile profile = *selected;
    const TunnelMode mode = m_options.tunnelMode();
    // A TUN needs administrator rights: the LimCore service has them; without it only an
    // elevated app can run one itself.
    if (mode.usesTun() && !m_core.viaService() && !isAdmin()) {
        AppLog::i(QStringLiteral("TUN needs the LimCore service (not installed, app not elevated)"), AppLog::Tag::Tun);
        setStatus(State::Disconnected, {}, std::nullopt, 0, ErrorNeedsService);
        return finished();
    }
#ifdef Q_OS_WIN
    // An old service may not understand what this app sends; it's updated with one UAC prompt.
    // (On Linux it keeps working: updating it asks for a password, which a Steam Deck's Game
    // Mode can't, and the service only adds to its requests.)
    if (m_core.viaService() && serviceOutdated()) {
        AppLog::i(QStringLiteral("the installed service is older than the app's core"), AppLog::Tag::Service);
        setStatus(State::Disconnected, {}, std::nullopt, 0, ErrorServiceOutdated);
        return finished();
    }
#endif
    stopStats();
    restoreSystemProxy();
    setStatus(State::Connecting, profile.name, mode);
    const QString config = buildConfig(profile, mode);
    prepareAssets(profile, [this, config, profile, mode, finished](const QString &geoError) {
        if (!geoError.isEmpty()) {
            // Happ runs without the profile's files in that case; so do we, and say why.
            AppLog::e(QStringLiteral("geo files of the routing profile: ") + geoError, AppLog::Tag::Core);
        }
        startResolved(config, profile, mode, finished);
    });
}

void ConnectionManager::startResolved(const QString &config, const Profile &profile, TunnelMode mode, std::function<void()> finished)
{
    if (!m_settings.flag(QStringLiteral("resolve_server"))) return startCore(config, profile.name, mode, finished);
    // Happ's "Включить резолвинг сервера": server domains are replaced by IPs looked up over DoH.
    ServerResolver::resolve(&m_network, ServerResolver::serverDomains(config), m_settings.text(QStringLiteral("resolve_dns_domain")).trimmed(),
                            m_settings.text(QStringLiteral("resolve_dns_ip")).trimmed(),
                            [this, config, name = profile.name, mode, finished](const QMap<QString, QString> &ips) {
                                QStringList pairs;
                                for (auto it = ips.cbegin(); it != ips.cend(); ++it) pairs << it.key() + QStringLiteral(" → ") + it.value();
                                AppLog::i(QStringLiteral("resolved servers: ") + (pairs.isEmpty() ? QStringLiteral("none") : pairs.join(QStringLiteral(", "))),
                                          AppLog::Tag::Core);
                                startCore(ServerResolver::apply(config, ips), name, mode, finished);
                            });
}

void ConnectionManager::prepareAssets(const Profile &profile, std::function<void(const QString &)> then)
{
    const auto routing = m_options.routingFor(&profile);
    const bool service = m_core.viaService();
    if (!routing || !routing->hasGeoFiles()) {
        // The bundled data (the service keeps its own and ignores this folder).
        return m_core.setup(AppPaths::coreDir(), [then](const QString &) { then({}); });
    }
    const QString dir = AppPaths::geoDir(routing->id, service);
    auto use = [this, then](const QString &folder) { m_core.setup(folder, [then](const QString &e) { then(e); }); };
    if (QFile::exists(dir + QStringLiteral("/geoip.dat")) && QFile::exists(dir + QStringLiteral("/geosite.dat"))) return use(dir);
    AppLog::i(QStringLiteral("downloading the geo files of ") + routing->name, AppLog::Tag::Core);
    m_core.geo(routing->id, routing->geoipUrl, routing->geositeUrl, ConnectionOptions::geoUserAgent(m_settings.text(QStringLiteral("geo_user_agent"))),
               dir, AppPaths::coreDir(), [this, use, then](const QString &folder, const QString &error) {
                   if (!error.isEmpty()) {
                       m_core.setup(AppPaths::coreDir(), [then, error](const QString &) { then(error); });
                       return;
                   }
                   use(folder);
               });
}

void ConnectionManager::startCore(const QString &config, const QString &name, TunnelMode mode, std::function<void()> finished)
{
    QSaveFile last(AppPaths::logsDir() + QStringLiteral("/last-config.json"));
    if (last.open(QIODevice::WriteOnly)) {
        last.write(config.toUtf8());
        last.commit();
    }
    QJsonObject extra;
#ifdef Q_OS_LINUX
    // The service keeps the tunnel when the app is gone (and saves it for the next boot); meta
    // lets a later run of the app show it as its own.
    if (m_core.viaService()) {
        const bool keep = m_settings.flag(QStringLiteral("linux_keep_connected"));
        extra.insert(QStringLiteral("persist"), keep);
        extra.insert(QStringLiteral("boot"), keep && m_settings.flag(QStringLiteral("linux_connect_at_boot")));
        extra.insert(QStringLiteral("meta"), compact(QJsonObject{{QStringLiteral("name"), name}, {QStringLiteral("mode"), mode.name()}}));
    }
#endif
    m_core.start(config, extra, [this, config, name, mode, finished](const QString &error) {
        const AppLog::Tag tag = mode.usesTun() ? AppLog::Tag::Tun : AppLog::Tag::Core;
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("connect %1 (%2): %3").arg(name, mode.name(), error), tag);
            m_core.stop([](const QString &) {});
            // Windows' "The object already exists": another VPN's adapter holds the address.
            const bool addressTaken = error.contains(QLatin1String("unable to set ips"))
                || error.contains(QLatin1String("failed to add interface address")) || error.contains(QLatin1String("failed to add system route"));
            const QString message = mode.usesTun() && addressTaken
                ? Lang::t(QStringLiteral("Не удалось создать адаптер TUN: его адрес занят другим VPN (например, Happ в режиме TUN). "
                                         "Отключите его и подключитесь снова."),
                          QStringLiteral("Couldn't create the TUN adapter: its address is taken by another VPN (for example Happ in TUN mode). "
                                         "Turn it off and connect again."))
                : error;
            setStatus(State::Disconnected, {}, std::nullopt, 0, message);
            return finished();
        }
        if (mode.setsSystemProxy()) {
            SystemProxy::enable(m_settings.number(QStringLiteral("local_http_port")), m_settings.flag(QStringLiteral("desktop_bypass_local")),
                                m_settings.text(QStringLiteral("desktop_proxy_exceptions")));
            m_systemProxySet = true;
        }
        m_settings.set(QStringLiteral("was_connected"), true);
        setStatus(State::Connected, name, mode, QDateTime::currentMSecsSinceEpoch());
        AppLog::i(QStringLiteral("connected to %1: %2 via %3").arg(name, mode.name(), m_core.viaService() ? QStringLiteral("service") : QStringLiteral("child process")),
                  AppLog::Tag::Core);
        if (mode.usesTun()) {
            const int routes = int(m_settings.text(QStringLiteral("excluded_routes")).split(QLatin1Char('\n'), Qt::SkipEmptyParts).size());
            const int mtu = m_settings.number(QStringLiteral("vpn_mtu"));
            AppLog::i(QStringLiteral("adapter %1, DNS %2, MTU %3, %4, excluded routes: %5")
                          .arg(DesktopConfig::TunName,
                               m_settings.flag(QStringLiteral("desktop_tun_dns")) ? tunDnsServer() : QStringLiteral("off"))
                          .arg(mtu > 0 ? mtu : XrayConfigBuilder::TunMtu)
                          .arg(m_settings.text(QStringLiteral("ip_mode")))
                          .arg(routes),
                      AppLog::Tag::Tun);
        }
        startStats(config);
        finished();
    });
}

void ConnectionManager::adopt(const QJsonObject &status)
{
    if (isUp() || !status.value(QStringLiteral("running")).toBool()) return;
    const QJsonObject meta = parse(status.value(QStringLiteral("meta")).toString());
    const QString name = str(meta, "name");
    if (name.isEmpty()) return;
    const TunnelMode mode = TunnelMode::fromName(str(meta, "mode"));
    QFile last(AppPaths::logsDir() + QStringLiteral("/last-config.json"));
    const QString config = last.open(QIODevice::ReadOnly) ? QString::fromUtf8(last.readAll()) : QString();
    if (mode.setsSystemProxy()) {
        SystemProxy::enable(m_settings.number(QStringLiteral("local_http_port")), m_settings.flag(QStringLiteral("desktop_bypass_local")),
                            m_settings.text(QStringLiteral("desktop_proxy_exceptions")));
        m_systemProxySet = true;
    }
    setStatus(State::Connected, name, mode, status.value(QStringLiteral("since")).toInteger());
    AppLog::i(QStringLiteral("the service still runs %1 (%2): shown as connected").arg(name, mode.name()), AppLog::Tag::Core);
    startStats(config);
}

void ConnectionManager::disconnectStep(std::function<void()> finished)
{
    if (m_state == State::Disconnected) return finished();
    m_state = State::Disconnecting;
    emit statusChanged();
    stopStats();
    restoreSystemProxy();
    m_core.stop([this, finished](const QString &error) {
        if (!error.isEmpty()) AppLog::e(QStringLiteral("stop core: ") + error, AppLog::Tag::Core);
        m_settings.set(QStringLiteral("was_connected"), false);
        m_trafficStats.flush();
        setStatus(State::Disconnected);
        m_traffic.clear();
        emit trafficChanged();
        AppLog::i(QStringLiteral("disconnected"), AppLog::Tag::Core);
        finished();
    });
}

void ConnectionManager::shutdown()
{
    stopStats();
    m_trafficStats.flush();
    if (m_systemProxySet || SystemProxy::hasStaleBackup()) SystemProxy::restore();
    m_systemProxySet = false;
}

QString ConnectionManager::tunDnsServer() const
{
    // The active routing profile's remote DNS (asked through the tunnel like everything else), else the VPN DNS, else 1.1.1.1.
    const RoutingState routing = m_settings.routing();
    if (const auto *active = routing.active(); active && isIpv4(active->remoteDnsIp)) return active->remoteDnsIp.trimmed();
    const QString vpnDns = m_settings.text(QStringLiteral("vpn_dns"));
    return isIpv4(vpnDns) ? vpnDns.trimmed() : QStringLiteral("1.1.1.1");
}

QString ConnectionManager::buildConfig(const Profile &profile, TunnelMode mode)
{
    const LocalInbound inbound = mode.usesTun() ? LocalInbound::tun() : m_options.proxyModeInbound(&profile);
    ConfigTweaks tweaks = m_options.configTweaks(&profile);
    if (mode.setsSystemProxy()) {
        // WinINet can't authenticate to a proxy: while the system proxy is on, the HTTP inbound
        // it points at runs without authorization (as in Happ).
        LocalProxy proxy = tweaks.localProxy.value_or(LocalProxy{std::nullopt, std::nullopt, m_settings.flag(QStringLiteral("allow_lan"))});
        proxy.http = ProxyInbound{m_settings.number(QStringLiteral("local_http_port")), {}, {}};
        tweaks.localProxy = proxy;
    }
    QString config = XrayConfigBuilder::applyTweaks(XrayConfigBuilder::build(profile, inbound), tweaks);
    const QString ipMode = m_settings.text(QStringLiteral("ip_mode"));
    if (mode.usesTun()) {
        const int mtu = m_settings.number(QStringLiteral("vpn_mtu"));
        config = DesktopConfig::withWindowsTun(config, mtu > 0 ? mtu : XrayConfigBuilder::TunMtu,
                                               m_settings.flag(QStringLiteral("desktop_tun_dns")) ? tunDnsServer() : QString(),
                                               m_settings.text(QStringLiteral("excluded_routes")), ipMode == QLatin1String("IPV4"));
    }
#ifdef Q_OS_LINUX
    if (mode.usesTun() && !ipv6Enabled()) config = DesktopConfig::withoutTunIpv6(config);
#endif
    if (ipMode == QLatin1String("IPV6")) config = XrayConfigBuilder::preferIpv6(config);
    config = DesktopConfig::withPerApp(config, m_settings.text(QStringLiteral("per_app_mode")), m_settings.list(QStringLiteral("per_app_packages")));
    const QString logs = AppPaths::logsDir();
    return XrayConfigBuilder::withLogs(config, logs + QStringLiteral("/xray-error.log"), logs + QStringLiteral("/xray-access.log"),
                                       m_settings.text(QStringLiteral("core_log_level")));
}

void ConnectionManager::startStats(const QString &config)
{
    m_directTags = XrayConfigBuilder::directOutboundTags(config);
    m_proxyTags.clear();
    // Proxied: everything that isn't direct, blocked or DNS.
    for (const auto &o : objects(parse(config).value(QStringLiteral("outbounds")))) {
        const QString protocol = str(o, "protocol");
        if (protocol != QLatin1String("freedom") && protocol != QLatin1String("blackhole") && protocol != QLatin1String("dns") && !str(o, "tag").isEmpty())
            m_proxyTags << str(o, "tag");
    }
    m_lastStats.reset();
    m_lastStatsTime = QDateTime::currentMSecsSinceEpoch();
    m_ticks = 0;
    m_statsTimer.start();
}

void ConnectionManager::stopStats()
{
    m_statsTimer.stop();
    m_lastStats.reset();
}

void ConnectionManager::pollStats()
{
    if (m_statsPending) return;
    if (++m_ticks % 60 == 0) m_trafficStats.flush();
    m_statsPending = true;
    QStringList all = m_directTags + m_proxyTags;
    all.removeDuplicates();
    m_core.stats(all, [this](const CoreStats &stats, const QString &error) {
        m_statsPending = false;
        if (!error.isEmpty() || !m_statsTimer.isActive()) return;
        const qint64 now = QDateTime::currentMSecsSinceEpoch();
        const double seconds = qMax(0.2, (now - m_lastStatsTime) / 1000.0);
        auto sum = [](const std::optional<CoreStats> &s, const QStringList &tags) {
            qint64 total = 0;
            if (s)
                for (const QString &tag : tags) total += s->outbounds.value(tag);
            return total;
        };
        const qint64 proxyNow = sum(stats, m_proxyTags), directNow = sum(stats, m_directTags);
        const qint64 proxyDelta = qMax<qint64>(0, proxyNow - sum(m_lastStats, m_proxyTags));
        const qint64 directDelta = qMax<qint64>(0, directNow - sum(m_lastStats, m_directTags));
        // Outbound counters don't tell directions apart; the inbound's do (for the TUN/SOCKS inbound).
        const double upShare = stats.uplink + stats.downlink > 0 ? double(stats.uplink) / double(stats.uplink + stats.downlink) : 0.1;
        auto up = [upShare](qint64 bytes) { return qint64(bytes * upShare); };
        auto down = [upShare](qint64 bytes) { return bytes - qint64(bytes * upShare); };
        const qint64 proxySpeed = qint64(proxyDelta / seconds), directSpeed = qint64(directDelta / seconds);
        m_traffic = {
            {QStringLiteral("proxyUp"), up(proxySpeed)},       {QStringLiteral("proxyDown"), down(proxySpeed)},
            {QStringLiteral("directUp"), up(directSpeed)},     {QStringLiteral("directDown"), down(directSpeed)},
            {QStringLiteral("proxyUpTotal"), up(proxyNow)},    {QStringLiteral("proxyDownTotal"), down(proxyNow)},
            {QStringLiteral("directUpTotal"), up(directNow)},  {QStringLiteral("directDownTotal"), down(directNow)},
        };
        emit trafficChanged();
        if (m_lastStats) m_trafficStats.add(up(proxyDelta + directDelta), down(proxyDelta + directDelta));
        m_lastStats = stats;
        m_lastStatsTime = now;
        if (!stats.running) {
            AppLog::e(QStringLiteral("core stopped unexpectedly"), AppLog::Tag::Core);
            stopStats();
            disconnectNow();
        }
    });
}

}  // namespace limcore
