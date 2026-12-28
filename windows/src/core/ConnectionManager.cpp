#include "core/ConnectionManager.h"

#include "core/AppLog.h"
#include "core/CoreErrors.h"
#include "core/Lang.h"
#include "core/LogArchive.h"
#include "core/AppPaths.h"
#include "system/Interception.h"
#include "system/PortOwner.h"
#include "system/SystemProxy.h"
#include "system/WindowsSystem.h"
#include "vpn/Ipv4Routes.h"
#include "xray/ServerResolver.h"

#include <QDateTime>
#include <QElapsedTimer>
#include <QEventLoop>
#include <QFutureWatcher>
#include <QtConcurrentRun>
#include <QPointer>
#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QSettings>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkInterface>
#include <QNetworkProxy>
#include <QNetworkReply>
#include <QRegularExpression>
#include <QSaveFile>
#include <QSet>
#include <QTcpServer>
#include <QUuid>

namespace limcore {

namespace {

QString proxyRestoreError()
{
    return Lang::t(QStringLiteral("Не удалось восстановить системный прокси. Настройки сохранены. Повторите сброс туннеля."),
                   QStringLiteral("Couldn’t restore the system proxy. The backup was kept. Try resetting the tunnel again."));
}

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
    // The native dispatcher restores sniffed names for cached IPv6 destinations
    // and resolves them as IPv4. Unidentified IPv6 literals remain blocked below.
    config.insert(QStringLiteral("limcoreIPv4Only"), true);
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

QString withXrayTun(const QString &configJson, int mtu, const QString &dns, const QString &excludedRoutes, bool ipv4Only)
{
    QJsonObject config = parse(configJson);
    QList<Cidr> excluded;
    QList<Cidr6> excluded6;
    for (const QString &line : excludedRoutes.split(QLatin1Char('\n'))) {
        if (auto cidr = Cidr::parse(line.trimmed())) excluded << *cidr;
        else if (auto cidr6 = Cidr6::parse(line.trimmed())) excluded6 << *cidr6;
    }
    QJsonArray routes;
    // Linux Xray adds routes at metric 1. A default uplink at metric 0 wins, and an
    // existing metric 1 route can prevent startup. Two /1s win by prefix length and
    // keep the physical default intact for outbound binding and route monitoring.
#ifdef Q_OS_LINUX
    constexpr bool splitDefault = true;
#else
    constexpr bool splitDefault = false;
#endif
    for (const Cidr &route : Ipv4Routes::complement(excluded)) {
        if (splitDefault && route.prefix == 0)
            routes << QStringLiteral("0.0.0.0/1") << QStringLiteral("128.0.0.0/1");
        else
            routes << route.toString();
    }
    // Keep the announced DNS in the tunnel even if an excluded prefix contains it.
    if (config.value(QStringLiteral("limcoreDnsThroughVpn")).toBool()) {
        const auto dnsHost = Cidr::parse(dns);
        if (dnsHost && std::any_of(excluded.cbegin(), excluded.cend(), [&](const Cidr &prefix) { return dnsHost->within(prefix); }))
            routes << dns + QStringLiteral("/32");
    }
    // IPv6 goes into the tunnel too (blackholed there in IPv4 mode), except the excluded IPv6 networks.
    for (const Cidr6 &route : Ipv6Routes::complement(excluded6)) {
        if (splitDefault && route.prefix == 0)
            routes << QStringLiteral("::/1") << QStringLiteral("8000::/1");
        else
            routes << route.toString();
    }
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

QString withTunProvider(const QString &configJson, const TunProvider &tun, bool ipv4Only)
{
    QJsonObject config = parse(configJson);
    QJsonArray excluded;
    for (const QString &line : tun.excludedRoutes.split(QLatin1Char('\n')))
        if (auto cidr = Cidr::parse(line.trimmed())) excluded << cidr->toString();
        else if (auto cidr6 = Cidr6::parse(line.trimmed())) excluded << cidr6->toString();
    QStringList apps;
    for (const QString &app : tun.perAppApps)
        if (!app.trimmed().isEmpty()) apps << app.trimmed();
    QJsonObject options{
        {QStringLiteral("provider"), tun.provider},
        {QStringLiteral("stack"), tun.stack},
        {QStringLiteral("name"), TunName},
        {QStringLiteral("address"), QJsonArray{TunAddress4, TunAddress6}},
        {QStringLiteral("mtu"), tun.mtu},
        {QStringLiteral("dns"), tun.dns},
        {QStringLiteral("excluded"), excluded},
    };
    QStringList block;
    for (const QString &app : tun.perAppBlock)
        if (!app.trimmed().isEmpty()) block << app.trimmed();
    const QJsonObject custom = tun.provider == QLatin1String("singbox") ? QJsonDocument::fromJson(tun.custom.toUtf8()).object() : QJsonObject{};
    if (!custom.isEmpty()) {
        options.insert(QStringLiteral("custom"), custom);
        // The user's routing decides; LimCore's per-app rules would fight it.
        apps.clear();
    }
    if (tun.provider == QLatin1String("singbox") && (!apps.isEmpty() || !block.isEmpty())) {
        QJsonObject perApp{{QStringLiteral("mode"), apps.isEmpty() ? QStringLiteral("OFF") : tun.perAppMode}, {QStringLiteral("apps"), QJsonArray::fromStringList(apps)}};
        if (!block.isEmpty()) perApp.insert(QStringLiteral("block"), QJsonArray::fromStringList(block));
        options.insert(QStringLiteral("perApp"), perApp);
    }
    config.insert(TunProviderKey, options);
    if (ipv4Only) config = withIpv6Blocked(config);
    return compact(config);
}

// Import only outbound dependencies. Keep DNS and the primary routing policy local.
QString withAppServer(const QString &configJson, const QString &secondaryJson, const QStringList &apps, int index)
{
    auto config = parse(configJson);
    const auto secondary = parse(secondaryJson);
    if (apps.isEmpty() || !XrayConfigBuilder::loopbackTags(secondary).isEmpty()) return configJson;
    const auto prefix = QStringLiteral("app-%1-").arg(index);
    const auto outKey = QStringLiteral("outbounds");
    const auto tagKey = QStringLiteral("tag");
    const auto routingKey = QStringLiteral("routing");
    const auto balKey = QStringLiteral("balancers");
    auto out = config.value(outKey).toArray();
    auto routing = config.value(routingKey).toObject();
    auto balancers = routing.value(balKey).toArray();
    for (const auto &v : out)
        if (str(v.toObject(), "tag").startsWith(prefix)) return configJson;
    for (const auto &v : balancers)
        if (str(v.toObject(), "tag").startsWith(prefix)) return configJson;

    QString first;
    QSet<QString> tags;
    const auto extra = objects(secondary.value(outKey));
    for (auto item : extra) {
        const auto protocol = str(item, "protocol");
        if (protocol.isEmpty() || protocol == QLatin1String("dns")) continue;
        auto tag = str(item, "tag");
        if (tag.isEmpty()) tag = QStringLiteral("unnamed-%1").arg(tags.size());
        if (tags.contains(tag)) return configJson;
        tags.insert(tag);
        if (first.isEmpty() && protocol != QLatin1String("freedom") && protocol != QLatin1String("blackhole"))
            first = prefix + tag;
        item.insert(tagKey, prefix + tag);
        const auto proxyKey = QStringLiteral("proxySettings");
        auto proxy = item.value(proxyKey).toObject();
        if (!str(proxy, "tag").isEmpty()) {
            proxy.insert(tagKey, prefix + str(proxy, "tag"));
            item.insert(proxyKey, proxy);
        }
        const auto streamKey = QStringLiteral("streamSettings");
        auto stream = item.value(streamKey).toObject();
        const auto sockKey = QStringLiteral("sockopt");
        auto sock = stream.value(sockKey).toObject();
        if (!str(sock, "dialerProxy").isEmpty()) {
            sock.insert(QStringLiteral("dialerProxy"), prefix + str(sock, "dialerProxy"));
            stream.insert(sockKey, sock);
            item.insert(streamKey, stream);
        }
        out.append(item);
    }
    if (first.isEmpty()) return configJson;
    config.insert(outKey, out);
    QJsonObject rule{{QStringLiteral("process"), QJsonArray::fromStringList(apps)}};
    const auto secondaryRouting = secondary.value(routingKey).toObject();
    const auto pools = objects(secondaryRouting.value(balKey));
    if (pools.isEmpty()) rule.insert(QStringLiteral("outboundTag"), first);
    else {
        if (pools.size() != 1) return configJson;
        auto pool = pools.first();
        const auto tag = str(pool, "tag");
        if (tag.isEmpty()) return configJson;
        const auto prefixed = [&](const QJsonArray &values) {
            QJsonArray result;
            for (const auto &v : values) result.append(prefix + v.toString());
            return result;
        };
        pool.insert(tagKey, prefix + tag);
        const auto selector = QStringLiteral("selector");
        pool.insert(selector, prefixed(pool.value(selector).toArray()));
        if (!str(pool, "fallbackTag").isEmpty())
            pool.insert(QStringLiteral("fallbackTag"), prefix + str(pool, "fallbackTag"));
        balancers.append(pool);
        routing.insert(balKey, balancers);
        config.insert(routingKey, routing);
        rule.insert(QStringLiteral("balancerTag"), prefix + tag);
        for (const auto &key : {QStringLiteral("observatory"), QStringLiteral("burstObservatory")}) {
            if (!secondary.contains(key)) continue;
            auto observer = secondary.value(key).toObject();
            const auto subjects = QStringLiteral("subjectSelector");
            auto list = prefixed(observer.take(subjects).toArray());
            if (config.contains(key)) {
                auto existing = config.value(key).toObject();
                auto original = existing.take(subjects).toArray();
                if (existing != observer) return configJson;
                for (const auto &v : list) original.append(v);
                list = original;
            }
            observer.insert(subjects, list);
            config.insert(key, observer);
        }
    }
    if (!XrayConfigBuilder::loopbackTags(config).isEmpty()) {
        QJsonArray inputs;
        for (const auto &v : objects(config.value(QStringLiteral("inbounds"))))
            if (!str(v, "tag").isEmpty()) inputs.append(str(v, "tag"));
        if (inputs.isEmpty()) return configJson;
        rule.insert(QStringLiteral("inboundTag"), inputs);
    }
    return compact(withDirectRules(config, {rule}, false));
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
            if (protocol == QLatin1String("freedom") || protocol == QLatin1String("blackhole") || protocol == QLatin1String("dns")
                || protocol == QLatin1String("loopback"))
                continue;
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
    if (XrayConfigBuilder::loopbackTags(config).isEmpty()) return compact(withDirectRules(config, added, only));
    // Loopback outbounds send their traffic through the rules again, still as the app's: the
    // process rule would return it to the loopback (or the proxy dialing through it) endlessly.
    // Only what comes into the core gets the per-app rules, the loopbacks keep the config's.
    QJsonArray entries;
    for (const auto &in : objects(config.value(QStringLiteral("inbounds"))))
        if (!str(in, "tag").isEmpty()) entries << str(in, "tag");
    if (!entries.contains(XrayConfigBuilder::TunTag)) entries << XrayConfigBuilder::TunTag;
    const QString dnsTag = str(config.value(QStringLiteral("dns")).toObject(), "tag");
    if (!dnsTag.isEmpty()) entries << dnsTag;
    for (auto &r : added) r.insert(QStringLiteral("inboundTag"), entries);
    return compact(withDirectRules(config, added, false));
}

QString withBlockedApps(const QString &configJson, const QStringList &apps)
{
    QStringList chosen;
    for (const QString &app : apps)
        if (!app.trimmed().isEmpty()) chosen << app.trimmed();
    if (chosen.isEmpty()) return configJson;
    QJsonObject config = parse(configJson);
    QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
    QJsonArray rules = routing.value(QStringLiteral("rules")).toArray();
    rules.prepend(QJsonObject{{QStringLiteral("process"), QJsonArray::fromStringList(chosen)}, {QStringLiteral("outboundTag"), BlockAppsTag}});
    routing.insert(QStringLiteral("rules"), rules);
    config.insert(QStringLiteral("routing"), routing);
    QJsonArray outbounds = config.value(QStringLiteral("outbounds")).toArray();
    outbounds << QJsonObject{{QStringLiteral("tag"), BlockAppsTag}, {QStringLiteral("protocol"), QStringLiteral("blackhole")}};
    config.insert(QStringLiteral("outbounds"), outbounds);
    return compact(config);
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

int watchPort(const QString &configJson)
{
    const QList<QJsonObject> list = objects(parse(configJson).value(QStringLiteral("inbounds")));
    auto reachable = [](const QJsonObject &in) {
        const QString protocol = str(in, "protocol");
        if (protocol != QLatin1String("socks") && protocol != QLatin1String("http") && protocol != QLatin1String("mixed")) return false;
        if (in.value(QStringLiteral("port")).toInt() <= 0) return false;
        // Listening on loopback or on every address: 127.0.0.1 reaches it.
        const QString listen = str(in, "listen");
        return listen.isEmpty() || listen == QLatin1String("127.0.0.1") || listen == QLatin1String("localhost") || listen == QLatin1String("0.0.0.0")
            || listen == QLatin1String("::");
    };
    for (const QString &tag : {WatchTag, XrayConfigBuilder::TunTag, XrayConfigBuilder::LocalSocksTag, XrayConfigBuilder::LocalHttpTag})
        for (const auto &in : list)
            if (str(in, "tag") == tag && reachable(in)) return in.value(QStringLiteral("port")).toInt();
    return 0;
}

QString withWatchInbound(const QString &configJson, int port, const QString &user, const QString &password)
{
    if (port <= 0 || watchPort(configJson) > 0) return configJson;
    QJsonObject config = parse(configJson);
    QJsonArray inbounds = config.value(QStringLiteral("inbounds")).toArray();
    inbounds << QJsonObject{
        {QStringLiteral("tag"), WatchTag},
        {QStringLiteral("protocol"), QStringLiteral("socks")},
        {QStringLiteral("listen"), QStringLiteral("127.0.0.1")},
        {QStringLiteral("port"), port},
        {QStringLiteral("settings"), QJsonObject{
             {QStringLiteral("auth"), QStringLiteral("password")},
             {QStringLiteral("accounts"), QJsonArray{QJsonObject{{QStringLiteral("user"), user}, {QStringLiteral("pass"), password}}}},
             {QStringLiteral("udp"), false},
         }},
    };
    config.insert(QStringLiteral("inbounds"), inbounds);
    return compact(config);
}

std::optional<QNetworkProxy> loopbackProxy(const QString &configJson)
{
    const int port = watchPort(configJson);
    if (port <= 0) return std::nullopt;
    for (const auto &in : objects(parse(configJson).value(QStringLiteral("inbounds")))) {
        if (in.value(QStringLiteral("port")).toInt() != port) continue;
        const QJsonObject account = in.value(QStringLiteral("settings")).toObject().value(QStringLiteral("accounts")).toArray().first().toObject();
        const auto type = str(in, "protocol") == QLatin1String("http") ? QNetworkProxy::HttpProxy : QNetworkProxy::Socks5Proxy;
        return QNetworkProxy(type, QStringLiteral("127.0.0.1"), quint16(port), str(account, "user"), str(account, "pass"));
    }
    return std::nullopt;
}

QVariantMap parseExitIp(const QByteArray &body)
{
    QString ip, country;
    for (const QByteArray &line : body.split('\n')) {
        if (line.startsWith("ip=")) ip = QString::fromLatin1(line.mid(3)).trimmed();
        else if (line.startsWith("loc=")) country = QString::fromLatin1(line.mid(4)).trimmed().toLower();
    }
    if (ip.isEmpty()) ip = QString::fromLatin1(body).trimmed();
    if (QHostAddress(ip).isNull()) return {};
    // Cloudflare's "XX"/"T1" (unknown, Tor) aren't countries.
    if (country.size() != 2 || country == QLatin1String("xx") || country == QLatin1String("t1")) country.clear();
    return {{QStringLiteral("ip"), ip}, {QStringLiteral("country"), country}};
}

}  // namespace DesktopConfig

namespace {

/** A TCP port free on 127.0.0.1 right now, for a loopback inbound of the core. */
int freeLoopbackPort()
{
    QTcpServer probe;
    probe.listen(QHostAddress::LocalHost, 0);
    const int port = probe.serverPort();
    probe.close();
    return port;
}

#ifdef Q_OS_WIN
/**
 * Part D (Happ 4.6.0): IPv6 turned off in Windows (Tcpip6 DisabledComponents: 0x10 off on every
 * non-tunnel interface, Wintun included; 0xFF everything) — the tunnel then gets no IPv6 address,
 * which Windows would refuse and the TUN wouldn't start.
 */
bool ipv6Enabled()
{
    const QSettings tcpip6(QStringLiteral("HKEY_LOCAL_MACHINE\\SYSTEM\\CurrentControlSet\\Services\\Tcpip6\\Parameters"), QSettings::NativeFormat);
    return DesktopConfig::ipv6OnInterfaces(tcpip6.value(QStringLiteral("DisabledComponents"), 0).toUInt());
}
#endif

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
#if defined(Q_OS_LINUX) || defined(Q_OS_WIN)
    connect(&m_core, &CoreClient::viaServiceChanged, this, [this] {
        if (m_core.viaService()) lockdown(3, [](bool) {});
    });
    if (m_core.viaService()) lockdown(3, [](bool) {});
#endif
    m_statsTimer.setInterval(1000);
    connect(&m_statsTimer, &QTimer::timeout, this, &ConnectionManager::pollStats);
    m_reconnectTimer.setSingleShot(true);
    m_reconnectTimer.setInterval(500);
    connect(&m_reconnectTimer, &QTimer::timeout, this, [this] {
        if (holdReconnect()) return m_reconnectTimer.start();
        if (isUp()) connectSelected();
    });
    connect(&m_watchdog, &CoreWatchdog::hung, this, &ConnectionManager::restartHungCore);
    // The main window's statistics turned on while connected: their IP now, not at the next connect.
    connect(&m_settings, &Settings::changed, this, [this](const QString &key) {
        if (key == QLatin1String("main_stats")) lookupExitIp();
    });

    connect(&m_core, &CoreClient::serviceEvent, this, &ConnectionManager::serviceEvent);
    connect(&m_core, &CoreClient::serviceLost, this, [this](bool hung, const QString &) { serviceLost(hung); });
    connect(&m_core, &CoreClient::serviceRestarted, this, [this](bool ok, qint64) {
        if (!ok && m_state == State::Disconnected) setStatus(State::Disconnected, {}, std::nullopt, 0, serviceRestartFailedText());
    });

    m_sleep.connectionUp = [this] { return isUp(); };
    m_sleep.connected = [this] { return m_state == State::Connected; };
    m_sleep.selectedId = [this] {
        const Profile *p = m_repository.selectedProfile();
        return p ? p->id : QString();
    };
    m_sleep.renewService = [this] { m_core.renewService(); };
    m_sleep.tunnelAlive = [this](std::function<void(bool)> done) { checkTunnel(std::move(done)); };
    m_sleep.keep = [this] { monitor(); };
    m_sleep.reconnect = [this] { enqueue([this](std::function<void()> finished) { restartStep(finished); }); };
}

QString ConnectionManager::serviceUnavailableText(const QString &detail)
{
    QString text = Lang::t(QStringLiteral("Служба LimCore недоступна: она не установлена или не запущена."),
                           QStringLiteral("The LimCore service isn't available: it isn't installed or isn't running."));
    if (!detail.trimmed().isEmpty()) text += QLatin1Char(' ') + Lang::t(QStringLiteral("Ошибка: %1"), QStringLiteral("Error: %1")).arg(detail.trimmed());
    return text;
}

QString ConnectionManager::serviceHungText()
{
    return Lang::t(QStringLiteral("Служба LimCore не отвечает. Перезапустите службу или компьютер."),
                   QStringLiteral("The LimCore service doesn't answer. Restart the service or the computer."));
}

QString ConnectionManager::serviceStoppedText(const QString &reason)
{
    if (reason == QLatin1String("system shutdown"))
        return Lang::t(QStringLiteral("Соединение прервано: система завершает работу."), QStringLiteral("Disconnected: the system is shutting down."));
    if (reason == QLatin1String("restart for update"))
        return Lang::t(QStringLiteral("Соединение прервано: служба LimCore перезапускается после обновления. Подключитесь снова."),
                       QStringLiteral("Disconnected: the LimCore service restarts after an update. Connect again."));
    return Lang::t(QStringLiteral("Соединение прервано: служба LimCore неожиданно остановилась."),
                   QStringLiteral("Disconnected: the LimCore service stopped unexpectedly."));
}

QString ConnectionManager::serviceNoRightsText()
{
    return Lang::t(QStringLiteral("Служба LimCore работает без прав администратора, которые нужны для режима TUN. Переустановите службу."),
                   QStringLiteral("The LimCore service runs without the administrator rights TUN mode needs. Reinstall the service."));
}

QString ConnectionManager::serviceRestartFailedText()
{
    return Lang::t(QStringLiteral("Служба LimCore не перезапустилась после обновления. Перезагрузите компьютер или переустановите LimCore."),
                   QStringLiteral("The LimCore service didn't restart after the update. Restart the computer or reinstall LimCore."));
}

QString ConnectionManager::serviceErrorText(const QString &error)
{
    if (error == CoreClient::ServiceTimeoutError) return serviceHungText();
    if (error.startsWith(CoreClient::ServiceUnavailableError)) return serviceUnavailableText(error.mid(CoreClient::ServiceUnavailableError.size()));
    return error;
}

void ConnectionManager::serviceEvent(const QString &kind, const QString &detail)
{
    if (kind == QLatin1String("shutdown")) {
        if (isUp() && m_core.viaService()) dropConnection(serviceStoppedText(detail));
    } else if (kind == QLatin1String("tunnelStopped")) {
        if (isUp() && m_core.viaService())
            dropConnection(Lang::t(QStringLiteral("Служба LimCore остановила туннель: %1"), QStringLiteral("The LimCore service stopped the tunnel: %1")).arg(detail));
    } else if (kind == QLatin1String("tunnelDied")) {
        // The TUN provider exited by itself and the service's own restarts (A5) didn't help: the whole
        // connection comes up again.
        if (m_state == State::Connected) {
            AppLog::e(QStringLiteral("the TUN provider exited: ") + detail, AppLog::Tag::Tun);
            enqueue([this](std::function<void()> finished) {
                if (m_state != State::Connected) return finished();
                restartStep(finished);
            });
        }
    }
}

void ConnectionManager::serviceLost(bool hung)
{
    // Right after a wake the service may be slow, and the recovery checks it anyway.
    if (!isUp() || !m_core.viaService() || m_sleep.active()) return;
    dropConnection(hung ? serviceHungText() : serviceStoppedText({}));
}

void ConnectionManager::dropConnection(const QString &message)
{
    AppLog::e(QStringLiteral("connection lost: ") + message, AppLog::Tag::Service);
    m_sleep.cancel();
    m_reconnectTimer.stop();
    m_options.setWithoutRouting(false);
    enqueue([this, message](std::function<void()> finished) {
        stopSession([this, message, finished](const QString &problem) {
            showDisconnected(problem.isEmpty() ? message : problem);
            finished();
        });
    });
}

void ConnectionManager::prepareForSleep()
{
    m_sleep.sleeping();
    // The core keeps running; only the polling stops (its requests would fail while asleep).
    stopStats();
}

void ConnectionManager::resumeFromSleep(quint64 wakeId, qint64 atMs)
{
    m_sleep.woke(wakeId, atMs);
    // Nothing to recover but a connection that is up: polling goes on as before.
    if (!m_sleep.active() && m_state == State::Connected && !m_statsTimer.isActive()) monitor();
}

void ConnectionManager::checkTunnel(std::function<void(bool)> done)
{
    if (m_state != State::Connected || m_runningConfig.isEmpty() || !m_runningMode) return done(false);
    m_core.stats({}, [this, done](const CoreStats &stats, const QString &error) {
        if (!error.isEmpty() || !stats.running) {
            AppLog::i(QStringLiteral("after the wake the core isn't running") + (error.isEmpty() ? QString() : QStringLiteral(": ") + error), AppLog::Tag::Core);
            return done(false);
        }
        if (m_runningMode && m_runningMode->usesTun()) {
            // The core is there; the adapter may not be (Windows removes it on some wakes).
            const QNetworkInterface adapter = QNetworkInterface::interfaceFromName(DesktopConfig::TunName);
            const bool up = adapter.isValid() && adapter.flags().testFlag(QNetworkInterface::IsUp);
            if (!up) AppLog::i(QStringLiteral("after the wake the core runs but the %1 adapter is gone").arg(DesktopConfig::TunName), AppLog::Tag::Tun);
            return done(up);
        }
        // A proxy mode: the core must answer on its inbound.
        const int port = DesktopConfig::watchPort(m_runningConfig);
        if (port <= 0) return done(true);
        CoreWatchdog::probeOnce(this, port, 3000, [done](bool answered) { done(answered); });
    });
}

void ConnectionManager::checkInterception(qint64 since)
{
    // Only the same connection, still up.
    if (m_state != State::Connected || m_since != since || !m_runningMode || !m_runningMode->usesTun()) return;
    std::optional<Interception::Finding> finding;
    if (qEnvironmentVariableIsSet("LIMCORE_DEBUG_INTERCEPT")) {
        // Shows the window without an antivirus (for checking it).
        finding = Interception::Finding{0, QStringLiteral("C:/Program Files/Example AV/netfilter.exe"), QStringLiteral("Example Antivirus"), {}};
    } else {
#ifdef Q_OS_WIN
        finding = Interception::detect({QStringLiteral("limcore-core.exe"), QStringLiteral("sing-box.exe"), QStringLiteral("tun2proxy-bin.exe")});
#else
        finding = Interception::detect({QStringLiteral("limcore-core"), QStringLiteral("sing-box"), QStringLiteral("tun2proxy-bin")});
#endif
    }
    if (!finding) return;
    QStringList files = finding->ourFiles;
    if (files.isEmpty()) {
        // The service's processes may not be readable without administrator rights: its own folder.
        const QString dir = m_core.viaService() ? AppPaths::serviceInstallDir() : AppPaths::coreDir();
        for (const char *name : {"limcore-core", "sing-box", "tun2proxy-bin"}) {
#ifdef Q_OS_WIN
            const QString path = dir + QLatin1Char('/') + QLatin1String(name) + QStringLiteral(".exe");
#else
            const QString path = dir + QLatin1Char('/') + QLatin1String(name);
#endif
            if (QFile::exists(path)) files << QDir::toNativeSeparators(path);
        }
    }
    AppLog::e(QStringLiteral("%1 (%2) sends LimCore's connections back into the TUN").arg(finding->product, finding->file), AppLog::Tag::Tun);
    emit trafficIntercepted(finding->product, QDir::toNativeSeparators(finding->file), files);
}

void ConnectionManager::monitor()
{
    if (m_runningConfig.isEmpty()) return;
    startStats(m_runningConfig);
    // The watchdog probes the core's own loopback inbound (the one added for it in Xray TUN).
    if (const int port = DesktopConfig::watchPort(m_runningConfig); port > 0) {
        m_watchdog.start(port);
        AppLog::i(QStringLiteral("core watchdog on 127.0.0.1:%1").arg(port), AppLog::Tag::Core);
    }
    lookupExitIp();
}

void ConnectionManager::clearExitIp()
{
    if (m_exitNetwork) {
        m_exitNetwork->deleteLater();
        m_exitNetwork = nullptr;
    }
    if (!m_exitIp.isEmpty()) {
        m_exitIp.clear();
        emit exitIpChanged();
    }
}

void ConnectionManager::lookupExitIp()
{
    clearExitIp();
    if (!m_settings.flag(QStringLiteral("main_stats")) || m_state != State::Connected) return;
    const auto proxy = DesktopConfig::loopbackProxy(m_runningConfig);
    if (!proxy) return;
    // The lookup belongs to this connection only. Destroying its manager
    // also cancels the request when the connection or preference changes.
    m_exitNetwork = new QNetworkAccessManager(this);
    m_exitNetwork->setProxy(*proxy);
    requestExitIp(0);
}

void ConnectionManager::requestExitIp(int attempt)
{
    static const QStringList urls{QStringLiteral("https://www.cloudflare.com/cdn-cgi/trace"), QStringLiteral("https://api.ipify.org")};
    auto *network = m_exitNetwork;
    QNetworkRequest request{QUrl(urls.at(attempt))};
    request.setTransferTimeout(10'000);
    QNetworkReply *reply = network->get(request);
    connect(reply, &QNetworkReply::finished, this, [this, network, reply, attempt] {
        reply->deleteLater();
        if (network != m_exitNetwork) return;
        const auto found = reply->error() == QNetworkReply::NoError ? DesktopConfig::parseExitIp(reply->readAll()) : QVariantMap{};
        if (found.isEmpty() && attempt + 1 < urls.size()) return requestExitIp(attempt + 1);
        m_exitNetwork = nullptr;
        network->deleteLater();
        if (found.isEmpty()) return;
        m_exitIp = found;
        emit exitIpChanged();
    });
}

void ConnectionManager::setStatus(State state, const QString &name, std::optional<TunnelMode> mode, qint64 since, const QString &error)
{
    // A replacement may be rejected before the new core starts. Keep
    // startup recovery and the on-screen state in sync on every exit path.
    if (state == State::Disconnected || state == State::Connected)
        m_settings.set(QStringLiteral("was_connected"), state == State::Connected);
    if (state != State::Connected && !m_traffic.isEmpty()) {
        m_traffic.clear();
        emit trafficChanged();
    }
    m_state = state;
    m_profileName = name;
    m_mode = mode;
    m_since = since;
    m_error = error;
    emit statusChanged();
}

void ConnectionManager::toggle()
{
    if (isUp()) return disconnectNow();
    m_options.setWithoutRouting(false);
    connectSelected();
}

void ConnectionManager::connectSelected()
{
    emit connectionRequested();
    m_portCleanupTried = false;
    enqueue([this](auto finished) {
        // A rejected replacement must not leave the old core and desktop
        // proxy running behind a disconnected status.
        if (m_runningMode) restartStep(finished);
        else connectStep(finished);
    });
}

void ConnectionManager::disconnectNow() { requestDisconnect(false, {}); }

void ConnectionManager::resetTunnel(std::function<void(bool)> done) { requestDisconnect(true, std::move(done)); }

void ConnectionManager::requestDisconnect(bool force, std::function<void(bool)> done)
{
    emit connectionRequested();
    m_sleep.cancel();
    m_reconnectTimer.stop();
    m_options.setWithoutRouting(false);
    enqueue([this, force, done](auto finished) {
        auto afterStop = [this, done, finished](bool stopped) {
            auto complete = [done, finished, stopped](bool unlocked) {
                if (done) done(stopped && unlocked);
                finished();
            };
#if defined(Q_OS_LINUX) || defined(Q_OS_WIN)
            if (m_settings.flag(QStringLiteral("kill_switch_active"))) return lockdown(0, complete);
#endif
            complete(true);
        };
        if (!force && m_state == State::Disconnected && !m_systemProxySet && !SystemProxy::hasStaleBackup())
            return afterStop(true);
        m_state = State::Disconnecting;
        emit statusChanged();
        stopSession([this, afterStop](const QString &problem) {
            showDisconnected(problem);
            afterStop(problem.isEmpty());
        });
    });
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
    if (m_shuttingDown) return;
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

void ConnectionManager::recoverProxy()
{
    if (!SystemProxy::hasStaleBackup()) return;
    enqueue([this](auto finished) {
        changeProxy(false, [this, finished](bool ok) {
            if (!ok) setStatus(State::Disconnected, {}, std::nullopt, 0, proxyRestoreError());
            finished();
        });
    });
}

void ConnectionManager::changeProxy(bool enable, std::function<void(bool)> done)
{
    if (m_shuttingDown) return;
    if (!enable && !m_systemProxySet && !SystemProxy::hasStaleBackup()) return done(true);
    // Each operation lives inside one connection queue step. No worker
    // touches the settings map or the manager, even during shutdown.
    const int port = m_settings.number(QStringLiteral("local_http_port"));
    const bool bypass = m_settings.flag(QStringLiteral("desktop_bypass_local"));
    const auto exceptions = m_settings.text(QStringLiteral("desktop_proxy_exceptions"));
    auto *watcher = new QFutureWatcher<bool>(this);
    connect(watcher, &QFutureWatcher<bool>::finished, this, [this, watcher, enable, done] {
        watcher->deleteLater();
        if (m_shuttingDown) return;
        const bool ok = watcher->result();
        m_systemProxySet = ok ? enable : SystemProxy::hasStaleBackup();
        done(ok);
    });
    m_proxyJob = QtConcurrent::run([enable, port, bypass, exceptions] {
        return enable ? SystemProxy::enable(port, bypass, exceptions) : SystemProxy::restore();
    });
    watcher->setFuture(m_proxyJob);
}

void ConnectionManager::connectStep(std::function<void()> finished)
{
    if (const QString gate = updateGate(); !gate.isEmpty()) {
        AppLog::i(QStringLiteral("not connecting: this version is ") + gate, AppLog::Tag::Core);
        setStatus(State::Disconnected, {}, std::nullopt, 0, gate == QLatin1String("blocked") ? ErrorVersionBlocked : ErrorUpdateRequired);
        return finished();
    }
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
    // An old service may not understand what this app sends, or lacks fixes of its own; it's
    // updated with one UAC prompt (Linux: a password, so not in Game Mode, see serviceOutdated).
    if (m_core.viaService() && serviceOutdated()) {
        AppLog::i(QStringLiteral("the installed service is older than the app's core"), AppLog::Tag::Service);
        setStatus(State::Disconnected, {}, std::nullopt, 0, ErrorServiceOutdated);
        return finished();
    }
    // B3: Xray refuses plaintext to public addresses; say why before it does, in words.
    if (const QString plaintext = XrayConfigBuilder::plaintextReason(profile); !plaintext.isEmpty()) {
        AppLog::e(QStringLiteral("plaintext server, not connecting"), AppLog::Tag::Core);
        setStatus(State::Disconnected, {}, std::nullopt, 0, plaintext);
        return finished();
    }
    // A6: one port for both proxies can't work (the second inbound can't bind).
    const bool httpInbound = mode.setsSystemProxy() || m_settings.flag(QStringLiteral("local_http"));
    if (httpInbound && m_settings.number(QStringLiteral("local_http_port")) == m_settings.number(QStringLiteral("local_socks_port"))) {
        setStatus(State::Disconnected, {}, std::nullopt, 0, samePortsText());
        return finished();
    }
    // The service said in hello that it lacks the rights a TUN needs (run as another account).
    if (mode.usesTun() && m_core.viaService() && !m_core.serviceElevated() && !isAdmin()) {
        AppLog::e(QStringLiteral("TUN needs a service with administrator rights"), AppLog::Tag::Service);
        setStatus(State::Disconnected, {}, std::nullopt, 0, serviceNoRightsText());
        return finished();
    }
    stopStats();
    m_runningConfig.clear();
    m_runningMode.reset();
    setStatus(State::Connecting, profile.name, mode);
    // The geo files first: the config drops rules for tags they don't have.
    prepareAssets(profile, [this, profile, mode, finished](const QString &geoError) {
        if (!geoError.isEmpty()) AppLog::e(QStringLiteral("geo files of the routing profile: ") + geoError, AppLog::Tag::Core);
        startResolved(buildConfig(profile, mode), profile, mode, finished);
    });
}

void ConnectionManager::startResolved(const QString &config, const Profile &profile, TunnelMode mode, std::function<void()> finished)
{
    if (m_settings.flag(QStringLiteral("dns_through_vpn")) || !m_settings.flag(QStringLiteral("resolve_server")))
        return startCore(config, profile.name, mode, finished);
    // Happ's "Включить резолвинг сервера": server domains are replaced by IPs looked up over DoH.
    ServerResolver::resolve(&m_network, ServerResolver::serverDomains(config), m_settings.text(QStringLiteral("resolve_dns_domain")).trimmed(),
                            m_settings.text(QStringLiteral("resolve_dns_ip")).trimmed(),
                            [this, config, name = profile.name, mode, finished](const QMap<QString, QString> &ips) {
                                AppLog::i(QStringLiteral("resolved server addresses: %1").arg(ips.size()), AppLog::Tag::Core);
                                startCore(ServerResolver::apply(config, ips), name, mode, finished);
                            });
}

void ConnectionManager::prepareAssets(const Profile &profile, std::function<void(const QString &)> then)
{
    const auto routing = m_options.routingFor(&profile);
    auto bundled = [this, then](const QString &error) { m_core.setup(AppPaths::coreDir(), [then, error](const QString &) { then(error); }); };
    // The bundled data (the service keeps its own and ignores this folder).
    if (!routing) return bundled({});
    const QString id = routing->entry.profile.id;
    ensureGeoFiles(id, [this, id, bundled, then](bool ok) {
        if (!ok) {
            // Without its files the profile can't be used: the connection goes without it.
            m_options.setWithoutRouting(true);
            return bundled(QStringLiteral("not downloaded"));
        }
        m_core.setup(m_options.geoDirOf(id), [then](const QString &e) { then(e); });
    });
}

int ConnectionManager::dnsVerdict(qint64 elapsedMs, qint64 answered, qint64 failed)
{
    if (answered > 0) return 1;
    if (elapsedMs >= DnsWindowMs && failed >= DnsMinQueries) return -1;
    return elapsedMs >= DnsGiveUpMs ? 1 : 0;
}

QList<quint16> ConnectionManager::fixedInboundPorts(const QString &configJson)
{
    QList<quint16> ports;
    for (const auto &in : objects(parse(configJson).value(QStringLiteral("inbounds")))) {
        const QString protocol = str(in, "protocol");
        const int port = in.value(QStringLiteral("port")).toInt();
        // The watchdog's and a TUN provider's inbounds take a port that was free a moment ago.
        if (str(in, "tag") == DesktopConfig::WatchTag) continue;
        if ((protocol == QLatin1String("socks") || protocol == QLatin1String("http") || protocol == QLatin1String("mixed")) && port > 0 && port < 65536
            && !ports.contains(quint16(port)))
            ports << quint16(port);
    }
    return ports;
}

QString ConnectionManager::samePortsText()
{
    return Lang::t(QStringLiteral("У SOCKS5 и HTTP прокси одинаковый порт. Задайте разные порты в «Настройки → Входящие подключения»."),
                   QStringLiteral("The SOCKS5 and HTTP proxies have the same port. Set different ports in «Settings → Inbounds»."));
}

QString ConnectionManager::killPortOwner(qint64 pid)
{
    const QString error = PortOwner::kill(pid);
    AppLog::i(QStringLiteral("ending process %1 that holds a port: %2").arg(pid).arg(error.isEmpty() ? QStringLiteral("done") : error), AppLog::Tag::Core);
    if (error.isEmpty()) connectSelected();
    return error;
}

QString ConnectionManager::serverUnreachableText()
{
    return Lang::t(QStringLiteral("Похоже, выбранный сервер не работает или DNS заблокирован. Попробуйте другой сервер или обратитесь в поддержку."),
                   QStringLiteral("The selected server seems to be down, or DNS is blocked. Try another server or contact support."));
}

QString ConnectionManager::geoErrorText(const QString &error)
{
    const QString lower = error.toLower();
    static const QRegularExpression notFound(QStringLiteral("([A-Za-z0-9_.!@-]+) not found in geo"), QRegularExpression::CaseInsensitiveOption);
    static const QRegularExpression checkCode(QStringLiteral("failed to check code[: ]+['\"]?([A-Za-z0-9_.!@-]+)"), QRegularExpression::CaseInsensitiveOption);
    static const QRegularExpression listNotFound(QStringLiteral("list not found in [^:]*:\\s*['\"]?([A-Za-z0-9_.!@-]+)"), QRegularExpression::CaseInsensitiveOption);
    const bool files = lower.contains(QLatin1String("geoip.dat")) || lower.contains(QLatin1String("geosite.dat"));
    const bool fileError = files
        && (lower.contains(QLatin1String("failed to load")) || lower.contains(QLatin1String("failed to open")) || lower.contains(QLatin1String("empty"))
            || lower.contains(QLatin1String("unmarshal")) || lower.contains(QLatin1String("failed to check code")) || lower.contains(QLatin1String("not found")));
    if (!fileError && !lower.contains(QLatin1String("not found in geo")) && !lower.contains(QLatin1String("cannot parse invalid wire-format data"))) return {};
    QString code;
    for (const QRegularExpression *re : {&notFound, &checkCode, &listNotFound})
        if (const auto m = re->match(error); m.hasMatch()) {
            code = m.captured(1);
            break;
        }
    if (!code.isEmpty() && !lower.contains(QLatin1String("geoip")))
        return Lang::t(QStringLiteral("В geosite нет раздела для правила %1"), QStringLiteral("geosite has no section for the rule %1")).arg(code);
    return error;
}

#if defined(Q_OS_LINUX) || defined(Q_OS_WIN)
void ConnectionManager::lockdown(int operation, std::function<void(bool)> done, const QString &config)
{
    if (!m_core.viaService()) return done(false);
    m_core.call(QStringLiteral("killswitch"), {{QStringLiteral("mode"), operation}, {QStringLiteral("config"), config}}, 12000,
        [this, operation, done](const QJsonObject &result, const QString &error) {
            const auto active = result.value(QStringLiteral("active"));
            if (!error.isEmpty() || !active.isBool()) {
                if (operation != 3) AppLog::e(QStringLiteral("VPN lockdown: ") + error, AppLog::Tag::Service);
                return done(false);
            }
            m_settings.set(QStringLiteral("kill_switch_active"), active.toBool());
            done(operation == 3 || active.toBool() == (operation != 0));
        });
}
#endif

void ConnectionManager::startCore(const QString &config, const QString &name, TunnelMode mode, std::function<void()> finished)
{
    QSaveFile last(AppPaths::logsDir() + QStringLiteral("/last-config.json"));
    if (last.open(QIODevice::WriteOnly)) {
        last.write(configForLog(config.toUtf8()));
        last.commit();
    }
    auto started = [this, config, name, mode, finished](const QString &error) {
        if (m_shuttingDown) return;
        const AppLog::Tag tag = mode.usesTun() ? AppLog::Tag::Tun : AppLog::Tag::Core;
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("connect (%1): %2").arg(mode.name(), error), tag);
            m_core.stop([](const QString &) {});
            // Windows' "The object already exists": another VPN's adapter holds the address.
            const bool addressTaken = error.contains(QLatin1String("unable to set ips"))
                || error.contains(QLatin1String("failed to add interface address")) || error.contains(QLatin1String("failed to add system route"));
            // Xray refused the profile's geo files: the window offers to update them or to go without the profile.
            if (!m_options.withoutRouting() && m_options.routingFor(m_repository.selectedProfile())) {
                const QString geo = geoErrorText(error);
                if (!geo.isEmpty()) {
                    emit connectFailed(error, mode.name());
                    setStatus(State::Disconnected);
                    emit geoFailed(geo);
                    return finished();
                }
            }
            // A6: a port of a local inbound is taken. A leftover core of ours is stopped without a
            // word and the connect tried again; anyone else is named in a window.
            for (const quint16 port : fixedInboundPorts(config)) {
                if (!PortOwner::busy(port)) continue;
                const auto owner = PortOwner::find(port);
                AppLog::e(QStringLiteral("port %1 is taken by %2").arg(port).arg(owner && !owner->name.isEmpty() ? owner->name + QStringLiteral(" (pid %1)").arg(owner->pid)
                                                                                                         : QStringLiteral("an unknown program")),
                          AppLog::Tag::Core);
                if (owner && owner->pid > 0 && PortOwner::isOurCore(*owner) && !m_portCleanupTried) {
                    m_portCleanupTried = true;
                    PortOwner::kill(owner->pid);
                    setStatus(State::Disconnected);
                    enqueue([this](std::function<void()> next) { connectStep(next); });
                    return finished();
                }
                emit connectFailed(error, mode.name());
                const QString who = owner && !owner->name.isEmpty()
                    ? QStringLiteral("%1 (PID %2%3)").arg(owner->name).arg(owner->pid).arg(owner->path.isEmpty() ? QString() : QStringLiteral(", ") + owner->path)
                    : QString();
                setStatus(State::Disconnected, {}, std::nullopt, 0,
                          who.isEmpty() ? Lang::t(QStringLiteral("Порт %1 занят, не удалось определить, какая программа."), QStringLiteral("Port %1 is taken; couldn't tell by which program.")).arg(port)
                                        : Lang::t(QStringLiteral("Порт %1 занят: %2."), QStringLiteral("Port %1 is taken: %2.")).arg(port).arg(who));
                emit portBusy(port, owner ? owner->name : QString(), owner ? owner->pid : 0, owner ? owner->path : QString());
                return finished();
            }
            if (m_options.withoutRouting()) emit connectedWithoutRouting(false);
            const QString message = mode.usesTun() && addressTaken
                ? Lang::t(QStringLiteral("Не удалось создать адаптер TUN: его адрес занят другим VPN (например, Happ в режиме TUN). "
                                         "Отключите его и подключитесь снова."),
                          QStringLiteral("Couldn't create the TUN adapter: its address is taken by another VPN (for example Happ in TUN mode). "
                                         "Turn it off and connect again."))
                : CoreErrors::humanize(serviceErrorText(error));
            emit connectFailed(error, mode.name());
            setStatus(State::Disconnected, {}, std::nullopt, 0, message);
            return finished();
        }
        auto connected = [this, config, name, mode, finished](bool proxyReady) {
            if (!proxyReady) {
                emit connectFailed(QStringLiteral("system proxy unavailable"), mode.name());
                const auto message = m_systemProxySet ? proxyRestoreError()
                    : Lang::t(QStringLiteral("Не удалось настроить системный прокси. Проверьте настройки системы или выберите другой режим."),
                              QStringLiteral("Couldn’t set the system proxy. Check desktop settings or select a different mode."));
                m_core.stop([this, message, finished](const QString &) {
                    showDisconnected(message);
                    finished();
                });
                return;
            }
            setStatus(State::Connected, name, mode, QDateTime::currentMSecsSinceEpoch());
            if (m_options.withoutRouting()) emit connectedWithoutRouting(true);
            AppLog::i(QStringLiteral("connected: %1 via %2").arg(mode.name(), m_core.viaService() ? QStringLiteral("service") : QStringLiteral("child process")),
                      AppLog::Tag::Core);
            if (mode.usesTun()) {
                const int routes = int(m_settings.text(QStringLiteral("excluded_routes")).split(QLatin1Char('\n'), Qt::SkipEmptyParts).size());
                const int mtu = m_settings.number(QStringLiteral("vpn_mtu"));
                AppLog::i(QStringLiteral("adapter %1, DNS %2, MTU %3, %4, excluded routes: %5")
                              .arg(DesktopConfig::TunName,
                                   m_settings.flag(QStringLiteral("desktop_tun_dns")) ? tunDnsServer(m_repository.selectedProfile()) : QStringLiteral("off"))
                              .arg(mtu > 0 ? mtu : XrayConfigBuilder::TunMtu)
                              .arg(m_settings.text(QStringLiteral("ip_mode")))
                              .arg(routes),
                          AppLog::Tag::Tun);
            }
            m_runningConfig = config;
            m_runningMode = mode;
            m_lastStats = {};
            m_sampleTime.start();
            monitor();
            if (mode.usesTun()) {
                const qint64 since = m_since;
                QTimer::singleShot(5000, this, [this, since] { checkInterception(since); });
            }
            finished();
        };
        if (mode.setsSystemProxy()) changeProxy(true, connected);
        else connected(true);
    };
#if defined(Q_OS_LINUX) || defined(Q_OS_WIN)
    const bool guard = m_settings.flag(QStringLiteral("kill_switch")) && mode.usesTun();
    const bool armed = m_settings.flag(QStringLiteral("kill_switch_active"));
    if (guard || armed) {
        const auto failed = [this, finished] {
            setStatus(State::Disconnected, {}, std::nullopt, 0,
                      Lang::t(QStringLiteral("Проверьте службу LimCore, системный фильтр и режим Xray TUN"),
                              QStringLiteral("Check the LimCore service, system firewall and Xray TUN mode")));
            finished();
        };
        if (guard && m_settings.text(QStringLiteral("desktop_tun_provider")) != QLatin1String("XRAY")) return failed();
        const int operation = !guard ? 0 : m_settings.flag(QStringLiteral("kill_switch_lan")) ? 2 : 1;
        lockdown(operation, [this, config, started, failed](bool ok) {
            if (!ok) return failed();
            m_core.start(config, started);
        }, config);
        return;
    }
#endif
    m_core.start(config, started);
}

void ConnectionManager::restartHungCore(int port)
{
    if (m_state != State::Connected) return;
    AppLog::e(QStringLiteral("core watchdog: the core stopped answering on 127.0.0.1:%1, restarting it").arg(port), AppLog::Tag::Core);
    emit coreRestarted();
    // Same server, same settings: the core (and a TUN provider in front of it, which the core
    // starts with it) stops and starts again. No error, the selection stays, was_connected stays
    // set; a server chosen meanwhile is connected by its own reconnect in the queue.
    enqueue([this](std::function<void()> finished) {
        if (m_state != State::Connected) return finished();
        restartStep(finished);
    });
}

void ConnectionManager::restartStep(std::function<void()> finished)
{
    setStatus(State::Connecting, m_profileName, m_runningMode);
    stopSession([this, finished](const QString &problem) {
        if (problem.isEmpty()) return connectStep(finished);
        showDisconnected(problem);
        finished();
    });
}

void ConnectionManager::stopSession(std::function<void(const QString &)> done)
{
    stopStats();
    changeProxy(false, [this, done](bool restored) {
        // Keep the HTTP inbound alive until the desktop no longer points to it.
        finalSample([this, restored, done] {
            if (m_shuttingDown) return;
            m_core.stop([this, restored, done](const QString &error) {
                if (!error.isEmpty()) AppLog::e(QStringLiteral("stop core: ") + error, AppLog::Tag::Core);
                m_trafficStats.flush();
                m_runningConfig.clear();
                m_runningMode.reset();
                done(!restored ? proxyRestoreError() : error.isEmpty() ? QString() : CoreErrors::humanize(error));
            });
        });
    });
}

void ConnectionManager::showDisconnected(const QString &message)
{
    setStatus(State::Disconnected, {}, std::nullopt, 0, message);
    if (message.isEmpty()) AppLog::i(QStringLiteral("disconnected"), AppLog::Tag::Core);
}

void ConnectionManager::shutdown()
{
    m_shuttingDown = true;
    m_queue.clear();
    m_reconnectTimer.stop();
    // A worker might have committed settings before its completion signal.
    // Always finish it before the last restore, never after it.
    if (m_proxyJob.isStarted()) m_proxyJob.waitForFinished();
#if defined(Q_OS_LINUX) || defined(Q_OS_WIN)
    if (m_core.viaService() && m_settings.flag(QStringLiteral("kill_switch_active"))) {
        QEventLoop wait;
        QPointer<QEventLoop> loop(&wait);
        lockdown(0, [loop](bool) { if (loop) loop->quit(); });
        QTimer::singleShot(6500, &wait, &QEventLoop::quit);
        wait.exec(QEventLoop::ExcludeUserInputEvents);
    }
#endif
    stopStats();
    if (m_runningMode) {
        QEventLoop wait;
        QPointer<QEventLoop> loop(&wait);
        finalSample([loop] { if (loop) loop->quit(); });
        QTimer::singleShot(750, &wait, &QEventLoop::quit);
        wait.exec(QEventLoop::ExcludeUserInputEvents);
    }
    m_trafficStats.flush();
    if (m_systemProxySet || SystemProxy::hasStaleBackup()) SystemProxy::restore();
    m_systemProxySet = false;
}

QString ConnectionManager::tunDnsServer(const Profile *profile) const
{
    if (m_settings.flag(QStringLiteral("dns_through_vpn"))) return QStringLiteral("1.1.1.1");
    // The routing profile's remote DNS (a JSON subscription's Tunnel DNS; asked through the tunnel
    // like everything else), else with "Use DNS from JSON" the config's own DNS server, else the
    // VPN DNS, else 1.1.1.1.
    if (const auto routing = m_options.routingFor(profile); routing && isIpv4(routing->entry.profile.remoteDnsIp))
        return routing->entry.profile.remoteDnsIp.trimmed();
    if (profile && m_settings.flag(QStringLiteral("dns_from_json")))
        if (const QString jsonDns = XrayConfigBuilder::jsonDnsServer(profile->xrayJson); !jsonDns.isEmpty()) return jsonDns;
    const QString vpnDns = m_settings.text(QStringLiteral("vpn_dns"));
    return isIpv4(vpnDns) ? vpnDns.trimmed() : QStringLiteral("1.1.1.1");
}

QString ConnectionManager::buildConfig(const Profile &profile, TunnelMode mode)
{
    // TUN by another program (sing-box, tun2proxy): Xray takes its traffic on a loopback SOCKS
    // inbound with a one-time account, as the Android app does behind hev.
    const QString provider = m_settings.text(QStringLiteral("desktop_tun_provider"));
    const bool external = mode.usesTun() && (provider == QLatin1String("SINGBOX") || provider == QLatin1String("TUN2PROXY"));
    LocalInbound inbound = mode.usesTun() ? LocalInbound::tun() : m_options.proxyModeInbound(&profile);
    if (external) {
        // Another server through the same provider: the same SOCKS port and account, so the service
        // keeps the tunnel up and restarts only the core (A5).
        const bool keep = isUp() && m_runningMode && m_runningMode->usesTun() && m_providerSocks.kind == provider && m_providerSocks.port > 0;
        if (!keep) {
            auto token = [] { return QUuid::createUuid().toString(QUuid::Id128).left(16); };
            m_providerSocks = {provider, freeLoopbackPort(), token(), token()};
        }
        inbound = LocalInbound::socks(m_providerSocks.port, m_providerSocks.user, m_providerSocks.password);
    }
    ConfigTweaks tweaks = m_options.configTweaks(&profile);
    // Behind sing-box or tun2proxy Xray sees one SOCKS client, so process rules can't match torrent clients.
    if (external) tweaks.torrentProcesses.clear();
    if (mode.setsSystemProxy()) {
        // WinINet can't authenticate to a proxy: while the system proxy is on, the HTTP inbound
        // it points at runs without authorization (as in Happ).
        LocalProxy proxy = tweaks.localProxy.value_or(LocalProxy{std::nullopt, std::nullopt, m_settings.flag(QStringLiteral("allow_lan"))});
        proxy.http = ProxyInbound{m_settings.number(QStringLiteral("local_http_port")), {}, {}};
        tweaks.localProxy = proxy;
    }
    QString config = XrayConfigBuilder::applyTweaks(XrayConfigBuilder::build(profile, inbound), tweaks);
    const QString ipMode = m_settings.text(QStringLiteral("ip_mode"));
    if (external) {
        const int mtu = m_settings.number(QStringLiteral("vpn_mtu"));
        DesktopConfig::TunProvider tun;
        tun.provider = provider == QLatin1String("SINGBOX") ? QStringLiteral("singbox") : QStringLiteral("tun2proxy");
        tun.stack = m_settings.text(QStringLiteral("desktop_tun_stack")).toLower();
        tun.mtu = mtu > 0 ? mtu : XrayConfigBuilder::TunMtu;
        tun.dns = tunDnsServer(&profile);
        tun.excludedRoutes = m_settings.text(QStringLiteral("excluded_routes"));
        // Behind a TUN of its own Xray sees one SOCKS client, not the apps: sing-box picks them by process.
        tun.perAppMode = m_settings.text(QStringLiteral("per_app_mode"));
        tun.perAppApps = m_settings.list(QStringLiteral("per_app_packages"));
        tun.perAppBlock = m_settings.list(QStringLiteral("per_app_block"));
        if (tun.provider == QLatin1String("singbox")) tun.custom = m_settings.text(QStringLiteral("desktop_tun_custom")).trimmed();
        if (tun.provider == QLatin1String("tun2proxy") && tun.perAppMode != QLatin1String("OFF") && !tun.perAppApps.isEmpty())
            AppLog::i(QStringLiteral("per-app proxy isn't available with tun2proxy; choose sing-box or Xray TUN"), AppLog::Tag::Tun);
        config = DesktopConfig::withTunProvider(config, tun, ipMode == QLatin1String("IPV4"));
    } else if (mode.usesTun()) {
        const int mtu = m_settings.number(QStringLiteral("vpn_mtu"));
        config = DesktopConfig::withXrayTun(config, mtu > 0 ? mtu : XrayConfigBuilder::TunMtu,
                                               (m_settings.flag(QStringLiteral("desktop_tun_dns")) || m_settings.flag(QStringLiteral("dns_through_vpn"))) ? tunDnsServer(&profile) : QString(),
                                               m_settings.text(QStringLiteral("excluded_routes")), ipMode == QLatin1String("IPV4"));
    }
    if (mode.usesTun() && !ipv6Enabled()) config = DesktopConfig::withoutTunIpv6(config);
#ifdef Q_OS_LINUX
    if (mode.usesTun() && ipMode == QLatin1String("IPV4_IPV6")) {
        // TUN accepts TCP before TLS sniffing, so an unreachable IPv6 target at
        // the proxy becomes a TLS EOF, too late for the app's Happy Eyeballs.
        // Restore recognized IPv6 names; the proxy can then resolve either family.
        QJsonObject runtime = parse(config);
        runtime.insert(QStringLiteral("limcoreRestoreIPv6Names"), true);
        config = compact(runtime);
    }
#endif
    if (ipMode == QLatin1String("IPV6")) config = XrayConfigBuilder::preferIpv6(config);
    if (ipMode == QLatin1String("IPV4")) {
        QJsonObject runtime = parse(config);
        runtime.insert(QStringLiteral("limcoreIPv4Only"), true);
        config = compact(runtime);
    }
    if (!external) config = DesktopConfig::withPerApp(config, m_settings.text(QStringLiteral("per_app_mode")), m_settings.list(QStringLiteral("per_app_packages")));
    if (!external && mode.usesTun() && m_settings.text(QStringLiteral("per_app_mode")) == QLatin1String("ON")) {
        const auto assignments = parse(m_settings.text(QStringLiteral("per_app_servers")));
        QMap<QString, QStringList> groups;
        for (const auto &app : m_settings.list(QStringLiteral("per_app_packages"))) {
            const auto id = assignments.value(app).toString();
            if (!id.isEmpty() && id != profile.id) groups[id].append(app);
        }
        int index = 0;
        for (auto it = groups.cbegin(); it != groups.cend(); ++it) {
            const Profile *server = m_repository.data().profile(it.key());
            const auto before = config;
            if (server && XrayConfigBuilder::plaintextReason(*server).isEmpty())
                config = DesktopConfig::withAppServer(config, XrayConfigBuilder::build(*server), it.value(), ++index);
            if (config == before)
                AppLog::e(QStringLiteral("Per-app server unavailable or incompatible, using selected server"), AppLog::Tag::Core);
        }
    }
    // B7: last, so its rule is the very first one (behind a TUN provider sing-box rejects them itself).
    if (!external) config = DesktopConfig::withBlockedApps(config, m_settings.list(QStringLiteral("per_app_block")));
#ifdef Q_OS_WIN
    // The driver takes programs out of the tunnel: in BYPASS the ones given by path, in ON every one
    // but the selected (games' UDP then leaves as without the VPN; through the tunnel Xray re-sent it
    // from ports of its own and GTA Online's sessions fell apart). The rules above stay as the fallback.
    const QString perAppMode = m_settings.text(QStringLiteral("per_app_mode"));
    if (mode.usesTun() && m_settings.flag(QStringLiteral("per_app_driver"))
        && (perAppMode == QLatin1String("BYPASS") || perAppMode == QLatin1String("ON"))) {
        QJsonObject withSplit = parse(config);
        // B7: blocked programs must reach Xray's blackhole rule, so the driver keeps them in the tunnel:
        // in "only" they count as selected, in "bypass" they are never sent around it.
        QStringList splitApps = m_settings.list(QStringLiteral("per_app_packages"));
        const QStringList blocked = m_settings.list(QStringLiteral("per_app_block"));
        if (perAppMode == QLatin1String("ON")) splitApps += blocked;
        else splitApps.removeIf([&blocked](const QString &a) { return blocked.contains(a, Qt::CaseInsensitive); });
        withSplit.insert(QStringLiteral("limcoreSplit"), QJsonObject{
            {QStringLiteral("mode"), perAppMode == QLatin1String("ON") ? QStringLiteral("only") : QStringLiteral("bypass")},
            {QStringLiteral("apps"), QJsonArray::fromStringList(splitApps)},
            {QStringLiteral("tunnel"), DesktopConfig::TunName},
        });
        config = compact(withSplit);
    }
#endif
    // Xray TUN has no loopback inbound of its own: the watchdog gets one (a no-op when there is one).
    if (DesktopConfig::watchPort(config) == 0) {
        auto token = [] { return QUuid::createUuid().toString(QUuid::Id128).left(16); };
        config = DesktopConfig::withWatchInbound(config, freeLoopbackPort(), token(), token());
    }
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
    m_proxyTags.removeDuplicates();
    m_directTags.removeDuplicates();
    m_allTags = m_proxyTags + m_directTags;
    // On wake the same core still owns its counters. Only starting a new
    // core resets the baseline; never count a pre-sleep sample again.
    m_ticks = 0;
    // Only a TUN sees the system's DNS queries; a proxy mode has nothing to judge by.
    m_dnsDecided = !(m_runningMode && m_runningMode->usesTun());
    m_statsTimer.start();
}

void ConnectionManager::stopStats()
{
    clearExitIp();
    m_watchdog.stop();
    m_statsTimer.stop();
    ++m_statsGeneration;
    m_statsPending = false;
}

TrafficSample TrafficSample::between(const CoreStats &current, const CoreStats &previous, const QStringList &proxyTags,
                                     const QStringList &directTags)
{
    auto delta = [](qint64 now, qint64 before) { return qMax<qint64>(0, now - before); };
    const TrafficAmount user{delta(current.uplink, previous.uplink), delta(current.downlink, previous.downlink)};
    auto byRoute = [&](const QStringList &tags) {
        TrafficAmount bytes;
        for (const auto &tag : tags) {
            const auto now = current.outbounds.value(tag);
            const auto before = previous.outbounds.value(tag);
            const auto written = current.outboundUplink.constFind(tag);
            if (written != current.outboundUplink.cend()) {
                const auto oldUp = previous.outboundUplink.value(tag);
                bytes.upload += delta(written.value(), oldUp);
                bytes.download += delta(now - written.value(), before - oldUp);
            } else {
                // Older cores only provide a total for each route. Estimate
                // its split from the same interval, never the whole session.
                const auto total = delta(now, before);
                const auto up = user.total() ? qint64(double(total) * user.upload / user.total()) : 0;
                bytes.upload += up;
                bytes.download += total - up;
            }
        }
        return bytes;
    };
    return {byRoute(proxyTags), byRoute(directTags), user};
}

void ConnectionManager::accountTraffic(const CoreStats &stats, bool showSpeed)
{
    const auto sample = TrafficSample::between(stats, m_lastStats, m_proxyTags, m_directTags);
    const auto bytes = stats.outboundUplink.isEmpty() && !sample.user.total() ? sample.proxy + sample.direct : sample.user;
    m_trafficStats.add(bytes.upload, bytes.download);
    m_lastStats = stats;
    if (!showSpeed) return;
    const auto totals = TrafficSample::between(stats, {}, m_proxyTags, m_directTags);
    const double seconds = qMax(0.2, m_sampleTime.restart() / 1000.0);
    m_traffic = {
        {QStringLiteral("proxyUp"), qint64(sample.proxy.upload / seconds)}, {QStringLiteral("proxyDown"), qint64(sample.proxy.download / seconds)},
        {QStringLiteral("directUp"), qint64(sample.direct.upload / seconds)}, {QStringLiteral("directDown"), qint64(sample.direct.download / seconds)},
        {QStringLiteral("proxyUpTotal"), totals.proxy.upload}, {QStringLiteral("proxyDownTotal"), totals.proxy.download},
        {QStringLiteral("directUpTotal"), totals.direct.upload}, {QStringLiteral("directDownTotal"), totals.direct.download},
        {QStringLiteral("appMemory"), WindowsSystem::processMemory()}, {QStringLiteral("coreMemory"), stats.memory},
    };
    emit trafficChanged();
}

void ConnectionManager::finalSample(std::function<void()> done)
{
    if (!m_runningMode) return done();
    // Even sessions shorter than the polling interval can carry data. Bound
    // the wait so an unresponsive service cannot hold up disconnection.
    auto *timer = new QTimer(this);
    timer->setSingleShot(true);
    connect(timer, &QTimer::timeout, this, [timer, done] {
        timer->deleteLater();
        done();
    });
    timer->start(500);
    m_core.stats(m_allTags, [this, guard = QPointer<QTimer>(timer), done](const CoreStats &stats, const QString &error) {
        if (!guard || !guard->isActive()) return;
        guard->stop();
        guard->deleteLater();
        if (error.isEmpty() && stats.running) accountTraffic(stats, false);
        done();
    });
}

void ConnectionManager::pollStats()
{
    if (m_statsPending) return;
    if (++m_ticks % 60 == 0) m_trafficStats.flush();
    m_statsPending = true;
    m_core.stats(m_allTags, [this, generation = m_statsGeneration](const CoreStats &stats, const QString &error) {
        if (generation != m_statsGeneration) return;
        m_statsPending = false;
        if (error.isEmpty() && !stats.cpuReport.isEmpty()) emit coreCpuReport(stats.cpuReport);
        if (!error.isEmpty() || !m_statsTimer.isActive()) return;
        const qint64 now = QDateTime::currentMSecsSinceEpoch();
        if (stats.running) accountTraffic(stats, true);
        if (stats.running && !m_dnsDecided && m_state == State::Connected) {
            const int verdict = dnsVerdict(now - m_since, stats.dnsAnswered, stats.dnsFailed);
            if (verdict != 0) m_dnsDecided = true;
            if (verdict < 0) {
                AppLog::e(QStringLiteral("all %1 DNS queries through the tunnel failed: the server is down or DNS is blocked").arg(stats.dnsFailed),
                          AppLog::Tag::Tun);
                const Profile *selected = m_repository.selectedProfile();
                emit serverUnreachable(selected ? selected->id : QString(), m_profileName);
                dropConnection(serverUnreachableText());
                return;
            }
        }
        if (!stats.running) {
            stopStats();
            // Right after a wake the recovery decides; a core gone with the sleep is no error.
            if (m_sleep.active()) return;
            AppLog::e(QStringLiteral("core stopped unexpectedly"), AppLog::Tag::Core);
            disconnectNow();
        }
    });
}

}  // namespace limcore
