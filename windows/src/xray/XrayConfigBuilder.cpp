#include "xray/XrayConfigBuilder.h"

#include "core/Lang.h"
#include "parser/ShareUrl.h"

#include <QHash>
#include <QRandomGenerator>
#include <QHostAddress>
#include <QJsonArray>
#include <QJsonDocument>
#include <QRegularExpression>
#include <QSet>

namespace limcore::XrayConfigBuilder {

namespace {

const QStringList PrivateNetworks{
    QStringLiteral("10.0.0.0/8"), QStringLiteral("100.64.0.0/10"), QStringLiteral("127.0.0.0/8"), QStringLiteral("169.254.0.0/16"),
    QStringLiteral("172.16.0.0/12"), QStringLiteral("192.168.0.0/16"), QStringLiteral("fc00::/7"), QStringLiteral("fe80::/10"),
};

/** Outbound protocols that talk to a proxy server (as opposed to freedom, dns, …). */
const QSet<QString> ProxyProtocols{
    QStringLiteral("vless"), QStringLiteral("vmess"), QStringLiteral("trojan"), QStringLiteral("shadowsocks"),
    QStringLiteral("hysteria"), QStringLiteral("socks"), QStringLiteral("http"),
};

const QString DnsOutTag = QStringLiteral("limcore-dns-out");

QJsonObject parse(const QString &json) { return QJsonDocument::fromJson(json.toUtf8()).object(); }
QString text(const QJsonObject &o) { return QString::fromUtf8(QJsonDocument(o).toJson(QJsonDocument::Compact)); }
QString str(const QJsonObject &o, const QString &key) { return o.value(key).toString(); }
bool hasString(const QJsonObject &o, const QString &key) { return o.value(key).isString(); }

QJsonArray objects(const QJsonObject &config, const QString &key) { return config.value(key).toArray(); }

QJsonArray strings(const QStringList &values) { return QJsonArray::fromStringList(values); }

QJsonObject statsPolicy()
{
    return {
        {QStringLiteral("statsInboundUplink"), true},
        {QStringLiteral("statsInboundDownlink"), true},
        // Per-outbound counters split the statistics into proxy and direct traffic.
        {QStringLiteral("statsOutboundUplink"), true},
        {QStringLiteral("statsOutboundDownlink"), true},
    };
}

QJsonObject account(const QString &user, const QString &pass) { return {{QStringLiteral("user"), user}, {QStringLiteral("pass"), pass}}; }

QJsonObject localInbound(const LocalInbound &inbound, const std::optional<QJsonObject> &sniffing = std::nullopt, int userLevel = 0)
{
    QJsonObject o{{QStringLiteral("tag"), TunTag}};
    QJsonObject settings;
    switch (inbound.kind) {
    case LocalInbound::Kind::Tun:
        o.insert(QStringLiteral("port"), 0);
        o.insert(QStringLiteral("protocol"), QStringLiteral("tun"));
        settings.insert(QStringLiteral("name"), QStringLiteral("xray0"));
        settings.insert(QStringLiteral("mtu"), TunMtu);
        break;
    case LocalInbound::Kind::Socks:
        o.insert(QStringLiteral("listen"), QStringLiteral("127.0.0.1"));
        o.insert(QStringLiteral("port"), inbound.port);
        o.insert(QStringLiteral("protocol"), QStringLiteral("socks"));
        settings.insert(QStringLiteral("auth"), QStringLiteral("password"));
        settings.insert(QStringLiteral("accounts"), QJsonArray{account(inbound.username, inbound.password)});
        settings.insert(QStringLiteral("udp"), true);
        settings.insert(QStringLiteral("ip"), QStringLiteral("127.0.0.1"));
        break;
    case LocalInbound::Kind::Proxy:
        o.insert(QStringLiteral("listen"), inbound.allowLan ? QStringLiteral("0.0.0.0") : QStringLiteral("127.0.0.1"));
        o.insert(QStringLiteral("port"), inbound.port);
        o.insert(QStringLiteral("protocol"), QStringLiteral("socks"));
        settings.insert(QStringLiteral("auth"), inbound.username.isEmpty() ? QStringLiteral("noauth") : QStringLiteral("password"));
        if (!inbound.username.isEmpty()) settings.insert(QStringLiteral("accounts"), QJsonArray{account(inbound.username, inbound.password)});
        settings.insert(QStringLiteral("udp"), true);
        break;
    }
    if (userLevel != 0) settings.insert(QStringLiteral("userLevel"), userLevel);
    o.insert(QStringLiteral("settings"), settings);
    // Part D (Happ 4.8.3): a tunnel brings IP addresses, so a JSON config's domain rules match only
    // with sniffing. Its inbound was written for apps that send names (a SOCKS proxy) and may sniff
    // nothing or not TLS: behind a TUN (Tun, and Socks behind hev or a TUN provider) http/tls/quic
    // are always sniffed. A config that didn't sniff at all gets routeOnly, so its targets stay the
    // addresses. Settings → «Анализ пакетов» off still turns it off (withoutSniffing).
    const bool tunnel = inbound.kind != LocalInbound::Kind::Proxy;
    if (sniffing && tunnel && !sniffing->value(QStringLiteral("enabled")).toBool()) {
        o.insert(QStringLiteral("sniffing"), QJsonObject{
                                                 {QStringLiteral("enabled"), true},
                                                 {QStringLiteral("destOverride"), QJsonArray{QStringLiteral("http"), QStringLiteral("tls"), QStringLiteral("quic")}},
                                                 {QStringLiteral("routeOnly"), true},
                                             });
    } else if (sniffing && tunnel) {
        QJsonObject s = *sniffing;
        QJsonArray overrides = s.value(QStringLiteral("destOverride")).toArray();
        for (const char *p : {"http", "tls", "quic"})
            if (!overrides.contains(QLatin1String(p))) overrides.append(QLatin1String(p));
        s.insert(QStringLiteral("destOverride"), overrides);
        o.insert(QStringLiteral("sniffing"), s);
    } else if (sniffing) {
        o.insert(QStringLiteral("sniffing"), *sniffing);
    } else {
        o.insert(QStringLiteral("sniffing"), QJsonObject{
                                                 {QStringLiteral("enabled"), true},
                                                 {QStringLiteral("destOverride"), QJsonArray{QStringLiteral("http"), QStringLiteral("tls"), QStringLiteral("quic")}},
                                                 {QStringLiteral("routeOnly"), true},
                                             });
    }
    return o;
}

QString xrayName(Protocol p)
{
    switch (p) {
    case Protocol::Vless: return QStringLiteral("vless");
    case Protocol::Vmess: return QStringLiteral("vmess");
    case Protocol::Trojan: return QStringLiteral("trojan");
    case Protocol::Shadowsocks: return QStringLiteral("shadowsocks");
    }
    return {};
}

QString orElse(const QString &v, const QString &fallback) { return v.isEmpty() ? fallback : v; }

QJsonObject streamSettings(const Outbound &o)
{
    QJsonObject s{{QStringLiteral("network"), o.network}, {QStringLiteral("security"), o.security}};
    if (o.security == QLatin1String("tls")) {
        QJsonObject tls;
        if (!o.sni.isEmpty()) tls.insert(QStringLiteral("serverName"), o.sni);
        if (!o.fingerprint.isEmpty()) tls.insert(QStringLiteral("fingerprint"), o.fingerprint);
        if (!o.alpn.isEmpty()) tls.insert(QStringLiteral("alpn"), strings(o.alpn));
        if (!o.pinnedPeerCertSha256.isEmpty()) tls.insert(QStringLiteral("pinnedPeerCertSha256"), o.pinnedPeerCertSha256);
        if (!o.verifyPeerCertByName.isEmpty()) tls.insert(QStringLiteral("verifyPeerCertByName"), o.verifyPeerCertByName);
        // Xray refuses allowInsecure, which pinning replaces; links often carry both.
        if (o.allowInsecure && o.pinnedPeerCertSha256.isEmpty()) tls.insert(QStringLiteral("allowInsecure"), true);
        s.insert(QStringLiteral("tlsSettings"), tls);
    } else if (o.security == QLatin1String("reality")) {
        QJsonObject r{
            {QStringLiteral("serverName"), o.sni},
            {QStringLiteral("fingerprint"), orElse(o.fingerprint, QStringLiteral("chrome"))},
            {QStringLiteral("publicKey"), o.publicKey},
            {QStringLiteral("shortId"), o.shortId},
        };
        if (!o.spiderX.isEmpty()) r.insert(QStringLiteral("spiderX"), o.spiderX);
        s.insert(QStringLiteral("realitySettings"), r);
    }
    const QString &n = o.network;
    if (n == QLatin1String("tcp") || n == QLatin1String("raw")) {
        if (o.headerType == QLatin1String("http")) {
            QJsonObject request{{QStringLiteral("path"), QJsonArray{orElse(o.path, QStringLiteral("/"))}}};
            if (!o.host.isEmpty()) {
                QJsonArray hosts;
                for (const QString &h : o.host.split(QLatin1Char(','))) hosts.append(h.trimmed());
                request.insert(QStringLiteral("headers"), QJsonObject{{QStringLiteral("Host"), hosts}});
            }
            s.insert(QStringLiteral("tcpSettings"),
                     QJsonObject{{QStringLiteral("header"), QJsonObject{{QStringLiteral("type"), QStringLiteral("http")}, {QStringLiteral("request"), request}}}});
        }
    } else if (n == QLatin1String("ws") || n == QLatin1String("httpupgrade")) {
        QJsonObject ws{{QStringLiteral("path"), orElse(o.path, QStringLiteral("/"))}};
        if (!o.host.isEmpty()) ws.insert(QStringLiteral("host"), o.host);
        s.insert(n == QLatin1String("ws") ? QStringLiteral("wsSettings") : QStringLiteral("httpupgradeSettings"), ws);
    } else if (n == QLatin1String("xhttp")) {
        QJsonObject x{{QStringLiteral("path"), orElse(o.path, QStringLiteral("/"))}};
        if (!o.host.isEmpty()) x.insert(QStringLiteral("host"), o.host);
        if (!o.mode.isEmpty()) x.insert(QStringLiteral("mode"), o.mode);
        if (!o.xhttpExtra.isEmpty()) {
            QJsonParseError error;
            const auto extra = QJsonDocument::fromJson(o.xhttpExtra.toUtf8(), &error);
            if (error.error == QJsonParseError::NoError) {
                if (extra.isObject()) x.insert(QStringLiteral("extra"), extra.object());
                else if (extra.isArray()) x.insert(QStringLiteral("extra"), extra.array());
            }
        }
        s.insert(QStringLiteral("xhttpSettings"), x);
    } else if (n == QLatin1String("grpc")) {
        QJsonObject g{{QStringLiteral("serviceName"), o.serviceName}};
        if (!o.authority.isEmpty()) g.insert(QStringLiteral("authority"), o.authority);
        if (o.mode == QLatin1String("multi")) g.insert(QStringLiteral("multiMode"), true);
        s.insert(QStringLiteral("grpcSettings"), g);
    } else if (n == QLatin1String("kcp")) {
        QJsonObject k;
        if (!o.headerType.isEmpty()) k.insert(QStringLiteral("header"), QJsonObject{{QStringLiteral("type"), o.headerType}});
        if (!o.path.isEmpty()) k.insert(QStringLiteral("seed"), o.path);
        s.insert(QStringLiteral("kcpSettings"), k);
    }
    return s;
}

QJsonObject withDialerProxy(QJsonObject outbound, const QString &tag)
{
    QJsonObject stream = outbound.value(QStringLiteral("streamSettings")).toObject();
    QJsonObject sockopt = stream.value(QStringLiteral("sockopt")).toObject();
    if (hasString(sockopt, QStringLiteral("dialerProxy"))) return outbound;
    sockopt.insert(QStringLiteral("dialerProxy"), tag);
    stream.insert(QStringLiteral("sockopt"), sockopt);
    outbound.insert(QStringLiteral("streamSettings"), stream);
    return outbound;
}

/** Mux can't carry XTLS Vision, XHTTP multiplexes on its own and Hysteria is QUIC; existing mux stays. */
bool muxCompatible(const QJsonObject &outbound)
{
    if (outbound.contains(QStringLiteral("mux")) || str(outbound, QStringLiteral("protocol")) == QLatin1String("hysteria")) return false;
    const QJsonObject settings = outbound.value(QStringLiteral("settings")).toObject();
    QString flow;
    const auto vnext = settings.value(QStringLiteral("vnext")).toArray();
    const auto users = vnext.isEmpty() ? QJsonArray() : vnext.first().toObject().value(QStringLiteral("users")).toArray();
    if (!users.isEmpty() && users.first().toObject().value(QStringLiteral("flow")).isString())
        flow = users.first().toObject().value(QStringLiteral("flow")).toString();
    else
        flow = str(settings, QStringLiteral("flow"));
    const QString network = outbound.value(QStringLiteral("streamSettings")).toObject().value(QStringLiteral("network")).toString();
    return flow.isEmpty() && network != QLatin1String("xhttp");
}

QJsonObject fragmentOutbound(const FragmentSettings &f)
{
    QJsonObject settings;
    if (f.enabled) {
        settings.insert(QStringLiteral("fragment"), QJsonObject{
                                                        {QStringLiteral("packets"), f.packets},
                                                        {QStringLiteral("length"), f.length},
                                                        {QStringLiteral("interval"), f.interval},
                                                        {QStringLiteral("maxSplit"), f.maxSplit},
                                                    });
    }
    if (f.noises) {
        const QJsonArray noises = XrayConfigBuilder::noiseEntries(f);
        if (!noises.isEmpty()) settings.insert(QStringLiteral("noises"), noises);
    }
    return {{QStringLiteral("tag"), FragmentTag}, {QStringLiteral("protocol"), QStringLiteral("freedom")}, {QStringLiteral("settings"), settings}};
}

/**
 * Happ 4.5.6 (part D): with no rules Xray's dns outbound answers only A/AAAA and gives every other
 * query (MX, SRV, TXT, HTTPS/SVCB…) an empty "success". LimCore's own dns outbound answers A/AAAA
 * itself and passes the rest on to the DNS server they were for, through [proxyTag], so they
 * neither come back empty nor leave around the VPN. No proxy: Xray's default (nothing leaks).
 */
QJsonObject ownDnsOutbound(const QString &tag, const QString &proxyTag)
{
    QJsonObject outbound{{QStringLiteral("tag"), tag}, {QStringLiteral("protocol"), QStringLiteral("dns")}};
    if (proxyTag.isEmpty()) return outbound;
    outbound.insert(QStringLiteral("settings"), QJsonObject{{QStringLiteral("rules"), QJsonArray{
        QJsonObject{{QStringLiteral("action"), QStringLiteral("hijack")}, {QStringLiteral("qType"), QStringLiteral("1,28")}},
        QJsonObject{{QStringLiteral("action"), QStringLiteral("direct")}},
    }}});
    // As the core's own DNS policy (libcore dns_policy.go, "DNS through VPN") does it.
    outbound.insert(QStringLiteral("streamSettings"), QJsonObject{{QStringLiteral("sockopt"), QJsonObject{{QStringLiteral("dialerProxy"), proxyTag}}}});
    return outbound;
}

/** The config's first proxy outbound (not freedom, blackhole, dns or loopback); empty if none. */
QString firstProxyTag(const QJsonArray &outbounds)
{
    for (const auto &v : outbounds) {
        const QJsonObject o = v.toObject();
        const QString protocol = str(o, QStringLiteral("protocol"));
        if (protocol != QLatin1String("freedom") && protocol != QLatin1String("blackhole") && protocol != QLatin1String("dns")
            && protocol != QLatin1String("loopback") && !str(o, QStringLiteral("tag")).isEmpty())
            return str(o, QStringLiteral("tag"));
    }
    return {};
}

/** Local DNS: tunnel DNS queries go to Xray's DNS, which also answers on 127.0.0.1:[port]. */
QJsonObject withLocalDns(QJsonObject config, int port)
{
    QJsonArray outbounds = objects(config, QStringLiteral("outbounds"));
    // The config's first dns outbound takes the queries; one is added when it has none (or no tag).
    QString dnsOut;
    for (const auto &o : outbounds)
        if (str(o.toObject(), QStringLiteral("protocol")) == QLatin1String("dns")) {
            dnsOut = str(o.toObject(), QStringLiteral("tag"));
            break;
        }
    if (dnsOut.isEmpty()) {
        outbounds.append(ownDnsOutbound(DnsOutTag, firstProxyTag(outbounds)));
        dnsOut = DnsOutTag;
    }
    const QJsonObject inbound{
        {QStringLiteral("tag"), LocalDnsTag},
        {QStringLiteral("listen"), QStringLiteral("127.0.0.1")},
        {QStringLiteral("port"), port},
        {QStringLiteral("protocol"), QStringLiteral("dokodemo-door")},
        {QStringLiteral("settings"), QJsonObject{{QStringLiteral("address"), QStringLiteral("1.1.1.1")}, {QStringLiteral("port"), 53}, {QStringLiteral("network"), QStringLiteral("tcp,udp")}}},
    };
    QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
    QJsonArray rules{
        QJsonObject{{QStringLiteral("inboundTag"), QJsonArray{LocalDnsTag, TunTag}}, {QStringLiteral("port"), QStringLiteral("53")}, {QStringLiteral("outboundTag"), dnsOut}},
        QJsonObject{{QStringLiteral("inboundTag"), QJsonArray{LocalDnsTag}}, {QStringLiteral("outboundTag"), dnsOut}},
    };
    for (const auto &r : routing.value(QStringLiteral("rules")).toArray()) rules.append(r);
    routing.insert(QStringLiteral("rules"), rules);
    QJsonArray inbounds = objects(config, QStringLiteral("inbounds"));
    inbounds.append(inbound);
    config.insert(QStringLiteral("inbounds"), inbounds);
    config.insert(QStringLiteral("outbounds"), outbounds);
    config.insert(QStringLiteral("routing"), routing);
    return config;
}

/** Happ's "Packet analysis" off: the tunnel inbound doesn't sniff. */
QJsonObject withoutSniffing(QJsonObject config)
{
    QJsonArray inbounds;
    for (const auto &v : objects(config, QStringLiteral("inbounds"))) {
        QJsonObject obj = v.toObject();
        if (v.isObject() && str(obj, QStringLiteral("tag")) == TunTag) obj.insert(QStringLiteral("sniffing"), QJsonObject{{QStringLiteral("enabled"), false}});
        inbounds.append(v.isObject() ? QJsonValue(obj) : v);
    }
    config.insert(QStringLiteral("inbounds"), inbounds);
    return config;
}

QString hostOfUrl(const QString &url) { return before(before(after(url, QStringLiteral("://"), url), QStringLiteral("/")), QStringLiteral(":")); }

/** The rule tag of the DNS servers' own rules, which stay ahead of everything the builder adds. */
const QString DnsServerRuleTag = QStringLiteral("limcore-dns-server");

/**
 * geoip:/geosite: rules whose tag the profile's own file lacks are dropped; plain domains, IPs
 * and ext: files pass untouched.
 */
QStringList withKnownTags(const QStringList &rules, const std::optional<QSet<QString>> &geoip, const std::optional<QSet<QString>> &geosite)
{
    QStringList kept;
    for (const QString &rule : rules) {
        const QString lower = rule.trimmed().toLower();
        const bool ip = lower.startsWith(QLatin1String("geoip:")), site = lower.startsWith(QLatin1String("geosite:"));
        const auto &tags = ip ? geoip : geosite;
        if ((ip || site) && tags) {
            // geoip:!cn negates, geosite:category-ads-all@ads picks an attribute.
            QString tag = before(lower.mid(ip ? 6 : 8), QStringLiteral("@"));
            if (tag.startsWith(QLatin1Char('!'))) tag = tag.mid(1);
            if (!tags->contains(tag)) continue;
        }
        kept << rule;
    }
    return kept;
}

/** A DNS server as Xray takes it: a DoH URL, or a plain IP on port 53; undefined if the profile has neither. */
QJsonValue dnsServer(const QString &type, const QString &url, const QString &ip)
{
    if (type == RoutingProfile::DnsDoh && !url.trimmed().isEmpty()) return url.trimmed();
    if (!ip.trimmed().isEmpty()) return QJsonObject{{QStringLiteral("address"), ip.trimmed()}, {QStringLiteral("port"), 53}};
    return {};
}

QJsonObject withDomains(const QJsonValue &server, const QStringList &domains)
{
    QJsonObject o = server.isObject() ? server.toObject() : QJsonObject{{QStringLiteral("address"), server.toString()}};
    o.insert(QStringLiteral("domains"), strings(domains));
    return o;
}

/**
 * DNS of a routing profile (spec 3.3): the remote server for everything, again for the proxied
 * sites, the domestic one for the direct sites; the profile's hosts plus the DoH servers' own
 * names, so they're reached without resolving them first. Other DNS options of the config stay.
 */
QJsonObject profileDns(const QJsonObject &current, const RoutingProfile &profile, const QStringList &proxySites, const QStringList &directSites,
                       const QString &queryStrategy)
{
    const QJsonValue remote = dnsServer(profile.remoteDnsType, profile.remoteDnsDomain, profile.remoteDnsIp);
    const QJsonValue domestic = dnsServer(profile.domesticDnsType, profile.domesticDnsDomain, profile.domesticDnsIp);

    QJsonObject hosts = current.value(QStringLiteral("hosts")).toObject();
    for (auto it = profile.dnsHosts.cbegin(); it != profile.dnsHosts.cend(); ++it) hosts.insert(it.key(), it.value());
    if (remote.isString() && !profile.remoteDnsIp.trimmed().isEmpty()) hosts.insert(hostOfUrl(remote.toString()), profile.remoteDnsIp.trimmed());
    if (domestic.isString() && !profile.domesticDnsIp.trimmed().isEmpty()) hosts.insert(hostOfUrl(domestic.toString()), profile.domesticDnsIp.trimmed());

    QJsonArray servers;
    if (!remote.isUndefined()) {
        servers.append(remote);
        if (!proxySites.isEmpty()) servers.append(withDomains(remote, proxySites));
    }
    if (!domestic.isUndefined() && !directSites.isEmpty()) servers.append(withDomains(domestic, directSites));
    if (servers.isEmpty()) servers = current.value(QStringLiteral("servers")).toArray();

    QJsonObject dns = current;
    dns.insert(QStringLiteral("servers"), servers);
    dns.insert(QStringLiteral("hosts"), hosts);
    dns.insert(QStringLiteral("tag"), ProfileDnsTag);
    if (!queryStrategy.isEmpty()) dns.insert(QStringLiteral("queryStrategy"), queryStrategy);
    return dns;
}

/** Fake DNS (spec 3.5): the pool, and the tunnel inbound's sniffing overriding fake addresses. */
QJsonObject withFakeDns(QJsonObject config)
{
    config.insert(QStringLiteral("fakedns"), QJsonArray{QJsonObject{{QStringLiteral("ipPool"), QStringLiteral("198.18.0.0/15")}, {QStringLiteral("poolSize"), 10000}}});
    QJsonArray inbounds;
    for (const auto &v : objects(config, QStringLiteral("inbounds"))) {
        QJsonObject inbound = v.toObject();
        if (str(inbound, QStringLiteral("tag")) == TunTag && inbound.value(QStringLiteral("sniffing")).isObject()) {
            QJsonObject sniffing = inbound.value(QStringLiteral("sniffing")).toObject();
            QJsonArray overrides = sniffing.value(QStringLiteral("destOverride")).toArray();
            if (!overrides.contains(QStringLiteral("fakedns"))) overrides.append(QStringLiteral("fakedns"));
            sniffing.insert(QStringLiteral("destOverride"), overrides);
            inbound.insert(QStringLiteral("sniffing"), sniffing);
        }
        inbounds.append(v.isObject() ? QJsonValue(inbound) : v);
    }
    config.insert(QStringLiteral("inbounds"), inbounds);
    return config;
}

/**
 * A routing profile on top of a server config (spec 3.2): rules for the DNS servers' addresses,
 * the config's own DNS rules, then every site list in the profile's route order and every IP
 * list in that order, then the config's other rules. "Proxy" goes where the config sends
 * everything else: its catch-all balancer if it has one, otherwise the first proxy outbound.
 */
QJsonObject withRouting(QJsonObject config, const ConfigTweaks &tweaks)
{
    const RoutingProfile &profile = *tweaks.routing;
    QList<QJsonObject> outbounds;
    for (const auto &v : objects(config, QStringLiteral("outbounds")))
        if (v.isObject()) outbounds << v.toObject();
    QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
    QList<QJsonObject> rules;
    for (const auto &v : routing.value(QStringLiteral("rules")).toArray())
        if (v.isObject()) rules << v.toObject();

    static const QSet<QString> catchAllKeys{QStringLiteral("balancerTag"), QStringLiteral("network"), QStringLiteral("type"), QStringLiteral("ruleTag")};
    std::optional<QPair<QString, QString>> proxyTarget;
    for (auto it = rules.crbegin(); it != rules.crend(); ++it) {
        if (!it->contains(QStringLiteral("balancerTag"))) continue;
        bool all = true;
        for (const QString &k : it->keys()) all = all && catchAllKeys.contains(k);
        if (!all) continue;
        if (hasString(*it, QStringLiteral("balancerTag"))) proxyTarget = qMakePair(QStringLiteral("balancerTag"), str(*it, QStringLiteral("balancerTag")));
        break;
    }
    if (!proxyTarget) {
        for (const auto &o : outbounds)
            if (ProxyProtocols.contains(str(o, QStringLiteral("protocol")))) {
                if (hasString(o, QStringLiteral("tag"))) proxyTarget = qMakePair(QStringLiteral("outboundTag"), str(o, QStringLiteral("tag")));
                break;
            }
    }
    const auto direct = qMakePair(QStringLiteral("outboundTag"), RoutingDirectTag);
    const auto block = qMakePair(QStringLiteral("outboundTag"), RoutingBlockTag);
    auto targetOf = [&](const QString &outbound) -> std::optional<QPair<QString, QString>> {
        if (outbound == QLatin1String("proxy")) return proxyTarget;
        if (outbound == QLatin1String("direct")) return direct;
        if (outbound == QLatin1String("block")) return block;
        return std::nullopt;
    };
    auto known = [&](const QStringList &list) { return withKnownTags(list, tweaks.geoipTags, tweaks.geositeTags); };

    // All site lists in the route order, then all IP lists in it.
    const QString order = RoutingProfile::RouteOrders.contains(profile.routeOrder) ? profile.routeOrder : RoutingProfile::DefaultRouteOrder;
    const QStringList outboundOrder = order.split(QLatin1Char('-'));
    QList<QJsonObject> added;
    for (const bool ipLists : {false, true})
        for (const QString &outbound : outboundOrder) {
            const auto target = targetOf(outbound);
            const QStringList values = known(ipLists ? profile.ips(outbound) : profile.sites(outbound));
            if (!target || values.isEmpty()) continue;
            added << QJsonObject{{ipLists ? QStringLiteral("ip") : QStringLiteral("domain"), strings(values)}, {target->first, target->second}};
        }

    // The DNS servers' addresses: the remote one through the proxy, the domestic one direct.
    QList<QJsonObject> dnsRules;
    auto dnsRule = [&](const QString &which, const QString &ip, const QString &type, const QPair<QString, QString> &target) {
        // Xray refuses two rules with one ruleTag.
        dnsRules << QJsonObject{
            {QStringLiteral("ruleTag"), DnsServerRuleTag + QLatin1Char('-') + which},
            {QStringLiteral("ip"), QJsonArray{ip}},
            {QStringLiteral("port"), type == RoutingProfile::DnsDoh ? QStringLiteral("443") : QStringLiteral("53")},
            {target.first, target.second},
        };
    };
    if (!profile.remoteDnsIp.trimmed().isEmpty() && proxyTarget) dnsRule(QStringLiteral("remote"), profile.remoteDnsIp.trimmed(), profile.remoteDnsType, *proxyTarget);
    if (!profile.domesticDnsIp.trimmed().isEmpty()) dnsRule(QStringLiteral("domestic"), profile.domesticDnsIp.trimmed(), profile.domesticDnsType, direct);

    // The config's DNS handling rules (port 53 / dns outbounds) stay ahead of the profile's.
    QSet<QString> dnsTags;
    for (const auto &o : outbounds)
        if (str(o, QStringLiteral("protocol")) == QLatin1String("dns") && hasString(o, QStringLiteral("tag"))) dnsTags.insert(str(o, QStringLiteral("tag")));
    int leading = 0;
    while (leading < rules.size() && hasString(rules[leading], QStringLiteral("outboundTag")) && dnsTags.contains(str(rules[leading], QStringLiteral("outboundTag"))))
        ++leading;

    QJsonArray newRules;
    for (const auto &r : dnsRules) newRules.append(r);
    for (int i = 0; i < leading; ++i) newRules.append(rules[i]);
    for (const auto &r : added) newRules.append(r);
    for (int i = leading; i < rules.size(); ++i) newRules.append(rules[i]);
    // Happ's "Global proxy" off: whatever no rule matched goes direct.
    if (!profile.globalProxy) newRules.append(QJsonObject{{QStringLiteral("network"), QStringLiteral("tcp,udp")}, {QStringLiteral("outboundTag"), RoutingDirectTag}});

    QJsonArray allOutbounds;
    for (const auto &o : outbounds) allOutbounds.append(o);
    bool hasDirect = false, hasBlock = false;
    for (const auto &o : outbounds) {
        hasDirect = hasDirect || str(o, QStringLiteral("tag")) == RoutingDirectTag;
        hasBlock = hasBlock || str(o, QStringLiteral("tag")) == RoutingBlockTag;
    }
    if (!hasDirect)
        allOutbounds.append(QJsonObject{{QStringLiteral("tag"), RoutingDirectTag}, {QStringLiteral("protocol"), QStringLiteral("freedom")},
                                        {QStringLiteral("settings"), QJsonObject{{QStringLiteral("domainStrategy"), QStringLiteral("UseIP")}}}});
    if (!hasBlock)
        allOutbounds.append(QJsonObject{{QStringLiteral("tag"), RoutingBlockTag}, {QStringLiteral("protocol"), QStringLiteral("blackhole")},
                                        {QStringLiteral("settings"), QJsonObject{{QStringLiteral("response"), QJsonObject{{QStringLiteral("type"), QStringLiteral("http")}}}}}});
    routing.insert(QStringLiteral("rules"), newRules);
    routing.insert(QStringLiteral("domainStrategy"), profile.domainStrategy.isEmpty() ? QStringLiteral("AsIs") : profile.domainStrategy);
    config.insert(QStringLiteral("routing"), routing);
    config.insert(QStringLiteral("outbounds"), allOutbounds);
    config.insert(QStringLiteral("dns"), profileDns(config.value(QStringLiteral("dns")).toObject(), profile, known(profile.proxyDomains),
                                                    known(profile.directDomains), tweaks.dnsQueryStrategy));
    if (profile.fakeDns) config = withFakeDns(config);
    return config;
}

/**
 * Torrents go direct: sniffed BitTorrent (TCP and uTP), its usual ports and the given client
 * processes. The rules come right after the config's DNS rules, ahead of its own (a provider's
 * "bittorrent → proxy/block") and of a routing profile's.
 */
QJsonObject withTorrentBypass(QJsonObject config, const QStringList &processes)
{
    const QJsonArray outbounds = objects(config, QStringLiteral("outbounds"));
    QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
    const QJsonArray rules = routing.value(QStringLiteral("rules")).toArray();
    QSet<QString> dnsTags;
    bool hasDirect = false;
    for (const auto &v : outbounds) {
        const QJsonObject o = v.toObject();
        if (str(o, QStringLiteral("protocol")) == QLatin1String("dns") && hasString(o, QStringLiteral("tag"))) dnsTags.insert(str(o, QStringLiteral("tag")));
        hasDirect = hasDirect || str(o, QStringLiteral("tag")) == RoutingDirectTag;
    }
    int leading = 0;
    while (leading < rules.size()) {
        const QJsonObject r = rules.at(leading).toObject();
        const bool dns = (hasString(r, QStringLiteral("outboundTag")) && dnsTags.contains(str(r, QStringLiteral("outboundTag"))))
            || r.value(QStringLiteral("inboundTag")).toArray().contains(ProfileDnsTag) || str(r, QStringLiteral("ruleTag")).startsWith(DnsServerRuleTag);
        if (!dns) break;
        ++leading;
    }
    QJsonArray newRules;
    for (int i = 0; i < leading; ++i) newRules.append(rules.at(i));
    if (!processes.isEmpty()) newRules.append(QJsonObject{{QStringLiteral("process"), strings(processes)}, {QStringLiteral("outboundTag"), RoutingDirectTag}});
    newRules.append(QJsonObject{{QStringLiteral("protocol"), QJsonArray{QStringLiteral("bittorrent")}}, {QStringLiteral("outboundTag"), RoutingDirectTag}});
    newRules.append(QJsonObject{{QStringLiteral("port"), TorrentPorts}, {QStringLiteral("outboundTag"), RoutingDirectTag}});
    for (int i = leading; i < rules.size(); ++i) newRules.append(rules.at(i));
    routing.insert(QStringLiteral("rules"), newRules);
    config.insert(QStringLiteral("routing"), routing);
    if (!hasDirect) {
        QJsonArray all = outbounds;
        all.append(QJsonObject{{QStringLiteral("tag"), RoutingDirectTag}, {QStringLiteral("protocol"), QStringLiteral("freedom")}});
        config.insert(QStringLiteral("outbounds"), all);
    }
    return config;
}

/** Adds the local proxy inbounds; rules written for the tun apply to them as well. */
QJsonObject withLocalProxy(QJsonObject config, const LocalProxy &proxy)
{
    QJsonArray inbounds = objects(config, QStringLiteral("inbounds"));
    QJsonValue sniffing;
    for (const auto &v : inbounds)
        if (v.toObject().contains(QStringLiteral("sniffing"))) {
            sniffing = v.toObject().value(QStringLiteral("sniffing"));
            break;
        }
    const QString listen = proxy.allowLan ? QStringLiteral("0.0.0.0") : QStringLiteral("127.0.0.1");
    auto inbound = [&](const QString &tag, const QString &protocol, const ProxyInbound &settings) {
        const bool auth = !settings.username.isEmpty();
        QJsonObject s;
        if (protocol == QLatin1String("socks")) {
            s.insert(QStringLiteral("auth"), auth ? QStringLiteral("password") : QStringLiteral("noauth"));
            s.insert(QStringLiteral("udp"), true);
        }
        if (auth) s.insert(QStringLiteral("accounts"), QJsonArray{account(settings.username, settings.password)});
        QJsonObject o{
            {QStringLiteral("tag"), tag},
            {QStringLiteral("listen"), listen},
            {QStringLiteral("port"), settings.port},
            {QStringLiteral("protocol"), protocol},
            {QStringLiteral("settings"), s},
        };
        if (!sniffing.isUndefined()) o.insert(QStringLiteral("sniffing"), sniffing);
        return o;
    };
    QList<QJsonObject> added;
    if (proxy.socks) added << inbound(LocalSocksTag, QStringLiteral("socks"), *proxy.socks);
    if (proxy.http) added << inbound(LocalHttpTag, QStringLiteral("http"), *proxy.http);
    if (added.isEmpty()) return config;
    if (config.value(QStringLiteral("routing")).isObject()) {
        QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
        QJsonArray rules;
        for (const auto &v : routing.value(QStringLiteral("rules")).toArray()) {
            QJsonObject obj = v.toObject();
            const auto tags = obj.value(QStringLiteral("inboundTag"));
            bool hasTun = false;
            for (const auto &t : tags.toArray()) hasTun = hasTun || t.toString() == TunTag;
            if (!v.isObject() || !tags.isArray() || !hasTun) {
                rules.append(v);
                continue;
            }
            QJsonArray updated;
            for (const auto &t : tags.toArray())
                if (t.isString()) updated.append(t);
            for (const auto &a : added) updated.append(str(a, QStringLiteral("tag")));
            obj.insert(QStringLiteral("inboundTag"), updated);
            rules.append(obj);
        }
        routing.insert(QStringLiteral("rules"), rules);
        config.insert(QStringLiteral("routing"), routing);
    }
    for (const auto &a : added) inbounds.append(a);
    config.insert(QStringLiteral("inbounds"), inbounds);
    return config;
}

QStringList inboundTagsOf(const QJsonObject &rule)
{
    const auto value = rule.value(QStringLiteral("inboundTag"));
    if (value.isString()) return value.toString().split(QLatin1Char(','), Qt::SkipEmptyParts);
    QStringList tags;
    for (const auto &t : value.toArray())
        if (t.isString()) tags << t.toString();
    return tags;
}

/**
 * What a delay test keeps of the config's routing when it has loopback outbounds: where their
 * traffic goes. Without those rules it would match the test's own catch-all and come back to the
 * loopback (or to the proxy dialing through it) endlessly. Rules with other conditions (sites, IPs)
 * are left out, they may need geo files; a balancer is replaced by its first member, as a test core
 * has no observatory; what no rule takes goes to the first outbound, as in Xray.
 */
QJsonArray loopbackRules(const QJsonObject &config, const QStringList &loopTags)
{
    static const QSet<QString> Keys{QStringLiteral("inboundTag"), QStringLiteral("network"), QStringLiteral("port"), QStringLiteral("type"),
                                    QStringLiteral("ruleTag"), QStringLiteral("outboundTag"), QStringLiteral("balancerTag")};
    const QJsonObject routing = config.value(QStringLiteral("routing")).toObject();
    const QJsonArray outbounds = objects(config, QStringLiteral("outbounds"));
    QSet<QString> loopbacks;
    for (const auto &v : outbounds)
        if (str(v.toObject(), QStringLiteral("protocol")) == QLatin1String("loopback")) loopbacks.insert(str(v.toObject(), QStringLiteral("tag")));
    auto memberOf = [&](const QString &balancerTag) {
        for (const auto &b : routing.value(QStringLiteral("balancers")).toArray()) {
            if (str(b.toObject(), QStringLiteral("tag")) != balancerTag) continue;
            for (const auto &v : outbounds) {
                const QString tag = str(v.toObject(), QStringLiteral("tag"));
                if (tag.isEmpty() || loopbacks.contains(tag)) continue;
                for (const auto &s : b.toObject().value(QStringLiteral("selector")).toArray())
                    if (s.isString() && tag.startsWith(s.toString())) return tag;
            }
        }
        return QString();
    };
    QJsonArray kept;
    for (const auto &v : routing.value(QStringLiteral("rules")).toArray()) {
        QJsonObject rule = v.toObject();
        bool plain = !rule.isEmpty();
        for (const QString &key : rule.keys()) plain = plain && Keys.contains(key);
        if (!plain) continue;
        const bool any = !rule.contains(QStringLiteral("inboundTag"));
        QStringList tags;
        const QStringList named = any ? loopTags : inboundTagsOf(rule);
        for (const QString &t : named)
            if (loopTags.contains(t)) tags << t;
        if (tags.isEmpty()) continue;
        if (rule.contains(QStringLiteral("balancerTag"))) {
            rule.insert(QStringLiteral("outboundTag"), memberOf(str(rule, QStringLiteral("balancerTag"))));
            rule.remove(QStringLiteral("balancerTag"));
        }
        const QString target = str(rule, QStringLiteral("outboundTag"));
        if (target.isEmpty() || (any && loopbacks.contains(target))) continue;
        rule.insert(QStringLiteral("inboundTag"), strings(tags));
        kept.append(rule);
    }
    const QString first = outbounds.isEmpty() ? QString() : str(outbounds.first().toObject(), QStringLiteral("tag"));
    if (!first.isEmpty())
        kept.append(QJsonObject{{QStringLiteral("inboundTag"), strings(loopTags)}, {QStringLiteral("network"), QStringLiteral("tcp,udp")}, {QStringLiteral("outboundTag"), first}});
    return kept;
}

/** [loopTags]: tags loopback outbounds use too, their traffic must keep matching the rules. */
QJsonObject retargetRules(QJsonObject routing, const QSet<QString> &replacedTags, const QStringList &loopTags)
{
    if (!routing.value(QStringLiteral("rules")).isArray()) return routing;
    QJsonArray retargeted;
    for (const auto &v : routing.value(QStringLiteral("rules")).toArray()) {
        QJsonObject obj = v.toObject();
        if (!v.isObject() || !obj.value(QStringLiteral("inboundTag")).isArray()) {
            retargeted.append(v);
            continue;
        }
        QStringList names;
        for (const auto &t : obj.value(QStringLiteral("inboundTag")).toArray())
            if (t.isString()) names << t.toString();
        bool touches = false;
        for (const QString &n : names) touches = touches || replacedTags.contains(n);
        if (!touches) {
            retargeted.append(v);
            continue;
        }
        QStringList updated;
        for (const QString &n : names)
            if ((!replacedTags.contains(n) || loopTags.contains(n)) && !updated.contains(n)) updated << n;
        if (!updated.contains(TunTag)) updated << TunTag;
        obj.insert(QStringLiteral("inboundTag"), strings(updated));
        retargeted.append(obj);
    }
    routing.insert(QStringLiteral("rules"), retargeted);
    return routing;
}

QString standaloneConfig(const QString &name, const Outbound &outbound)
{
    const QJsonObject base = parse(fromOutbound(outbound));
    const QStringList localTags{QStringLiteral("socks"), QStringLiteral("http")};
    QJsonObject socks{
        {QStringLiteral("tag"), QStringLiteral("socks")},
        {QStringLiteral("listen"), QStringLiteral("127.0.0.1")},
        {QStringLiteral("port"), EditorSocksPort},
        {QStringLiteral("protocol"), QStringLiteral("socks")},
        {QStringLiteral("settings"), QJsonObject{{QStringLiteral("udp"), true}}},
    };
    const auto baseInbounds = base.value(QStringLiteral("inbounds")).toArray();
    if (!baseInbounds.isEmpty() && baseInbounds.first().toObject().contains(QStringLiteral("sniffing")))
        socks.insert(QStringLiteral("sniffing"), baseInbounds.first().toObject().value(QStringLiteral("sniffing")));
    QJsonObject result{{QStringLiteral("remarks"), name}};
    if (base.contains(QStringLiteral("log"))) result.insert(QStringLiteral("log"), base.value(QStringLiteral("log")));
    if (base.contains(QStringLiteral("dns"))) result.insert(QStringLiteral("dns"), base.value(QStringLiteral("dns")));
    result.insert(QStringLiteral("inbounds"), QJsonArray{
                                                  socks,
                                                  QJsonObject{
                                                      {QStringLiteral("tag"), QStringLiteral("http")},
                                                      {QStringLiteral("listen"), QStringLiteral("127.0.0.1")},
                                                      {QStringLiteral("port"), EditorHttpPort},
                                                      {QStringLiteral("protocol"), QStringLiteral("http")},
                                                  },
                                              });
    if (base.contains(QStringLiteral("outbounds"))) result.insert(QStringLiteral("outbounds"), base.value(QStringLiteral("outbounds")));
    if (base.value(QStringLiteral("routing")).isObject()) {
        QJsonObject routing = base.value(QStringLiteral("routing")).toObject();
        QJsonArray rules;
        for (const auto &v : routing.value(QStringLiteral("rules")).toArray()) {
            QJsonObject obj = v.toObject();
            if (obj.contains(QStringLiteral("inboundTag"))) obj.insert(QStringLiteral("inboundTag"), strings(localTags));
            rules.append(obj);
        }
        routing.insert(QStringLiteral("rules"), rules);
        result.insert(QStringLiteral("routing"), routing);
    }
    return text(result);
}

}  // namespace

QStringList loopbackTags(const QJsonObject &config)
{
    QStringList tags;
    for (const auto &v : objects(config, QStringLiteral("outbounds"))) {
        const QJsonObject o = v.toObject();
        if (str(o, QStringLiteral("protocol")) != QLatin1String("loopback")) continue;
        const QString tag = str(o.value(QStringLiteral("settings")).toObject(), QStringLiteral("inboundTag"));
        if (!tag.isEmpty() && !tags.contains(tag)) tags << tag;
    }
    return tags;
}

QString build(const Profile &profile, const LocalInbound &inbound)
{
    if (profile.isJson()) return adaptJson(profile.xrayJson, inbound);
    if (profile.outbound) return fromOutbound(*profile.outbound, inbound);
    return {};
}

QString applyTweaks(const QString &configJson, const ConfigTweaks &tweaks)
{
    if (!tweaks.fragment.active() && !tweaks.mux.enabled && !tweaks.localProxy && !tweaks.routing && tweaks.sniffing && !tweaks.localDnsPort
        && !tweaks.dnsThroughVpn && !tweaks.torrentBypass)
        return configJson;
    QJsonObject config = parse(configJson);
    const QJsonArray outbounds = objects(config, QStringLiteral("outbounds"));
    for (const auto &v : outbounds)
        if (!v.isObject()) return configJson;
    QJsonArray tweaked;
    bool hasFragment = false;
    for (const auto &v : outbounds) {
        QJsonObject result = v.toObject();
        hasFragment = hasFragment || str(result, QStringLiteral("tag")) == FragmentTag;
        if (ProxyProtocols.contains(str(result, QStringLiteral("protocol")))) {
            if (tweaks.fragment.active()) result = withDialerProxy(result, FragmentTag);
            if (tweaks.mux.enabled && muxCompatible(result)) {
                result.insert(QStringLiteral("mux"), QJsonObject{
                                                         {QStringLiteral("enabled"), true},
                                                         {QStringLiteral("concurrency"), tweaks.mux.concurrency},
                                                         {QStringLiteral("xudpConcurrency"), tweaks.mux.xudpConcurrency},
                                                         {QStringLiteral("xudpProxyUDP443"), tweaks.mux.xudpProxyUDP443},
                                                     });
            }
        }
        tweaked.append(result);
    }
    if (tweaks.fragment.active() && !hasFragment) {
        tweaked.append(fragmentOutbound(tweaks.fragment));
    }
    config.insert(QStringLiteral("outbounds"), tweaked);
    if (tweaks.routing) config = withRouting(config, tweaks);
    if (tweaks.torrentBypass) config = withTorrentBypass(config, tweaks.torrentProcesses);
    if (tweaks.localDnsPort) config = withLocalDns(config, *tweaks.localDnsPort);
    if (tweaks.localProxy) config = withLocalProxy(config, *tweaks.localProxy);
    if (!tweaks.sniffing) config = withoutSniffing(config);
    if (tweaks.dnsThroughVpn) config.insert(QStringLiteral("limcoreDnsThroughVpn"), true);
    return text(config);
}

QString jsonDnsServer(const QString &configJson)
{
    static const QRegularExpression ipv4(QStringLiteral(R"(^(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}$)"));
    const QJsonObject config = parse(configJson);
    for (const auto &server : config.value(QStringLiteral("dns")).toObject().value(QStringLiteral("servers")).toArray()) {
        const QString address = server.isString() ? server.toString() : server.toObject().value(QStringLiteral("address")).toString();
        if (address.isEmpty()) continue;
        const QString host = before(before(after(address, QStringLiteral("://"), address), QStringLiteral("/")), QStringLiteral(":"));
        if (ipv4.match(host).hasMatch()) return host;
    }
    return {};
}

QString preferIpv6(const QString &configJson)
{
    QJsonObject config = parse(configJson);
    QJsonArray outbounds;
    for (const auto &v : objects(config, QStringLiteral("outbounds"))) {
        QJsonObject o = v.toObject();
        if (v.isObject() && str(o, QStringLiteral("protocol")) == QLatin1String("freedom")) {
            QJsonObject settings = o.value(QStringLiteral("settings")).toObject();
            if (!settings.contains(QStringLiteral("domainStrategy"))) {
                settings.insert(QStringLiteral("domainStrategy"), QStringLiteral("UseIPv6v4"));
                o.insert(QStringLiteral("settings"), settings);
            }
            outbounds.append(o);
        } else {
            outbounds.append(v);
        }
    }
    config.insert(QStringLiteral("outbounds"), outbounds);
    return text(config);
}

QString withLogs(const QString &configJson, const QString &errorLog, const QString &accessLog, const QString &level)
{
    QJsonObject config = parse(configJson);
    config.insert(QStringLiteral("log"), QJsonObject{{QStringLiteral("loglevel"), level}, {QStringLiteral("error"), errorLog}, {QStringLiteral("access"), accessLog}});
    return text(config);
}

QString buildForDelayTest(const Profile &profile, const QString &target)
{
    const QJsonObject config = parse(build(profile));
    QJsonArray outbounds;
    QString targetTag = target;
    bool pickFirstProxy = target.isEmpty();
    for (const auto &v : objects(config, QStringLiteral("outbounds"))) {
        if (!v.isObject()) continue;
        outbounds.append(v);
        if (pickFirstProxy && ProxyProtocols.contains(str(v.toObject(), QStringLiteral("protocol")))) {
            targetTag = str(v.toObject(), QStringLiteral("tag"));
            pickFirstProxy = false;
        }
    }
    const QStringList loopTags = loopbackTags(config);
    QJsonArray rules;
    if (!loopTags.isEmpty()) rules = loopbackRules(config, loopTags);
    if (!targetTag.isEmpty()) rules.append(QJsonObject{{QStringLiteral("network"), QStringLiteral("tcp,udp")}, {QStringLiteral("outboundTag"), targetTag}});
    QJsonObject result{
        {QStringLiteral("log"), QJsonObject{{QStringLiteral("loglevel"), QStringLiteral("none")}}},
        {QStringLiteral("inbounds"), QJsonArray()},
        {QStringLiteral("outbounds"), outbounds},
        {QStringLiteral("routing"), QJsonObject{{QStringLiteral("domainStrategy"), QStringLiteral("AsIs")}, {QStringLiteral("rules"), rules}}},
    };
    if (config.contains(QStringLiteral("policy"))) result.insert(QStringLiteral("policy"), config.value(QStringLiteral("policy")));
    return text(result);
}

std::optional<QPair<QString, int>> wireGuardEndpoint(const QJsonObject &settings)
{
    const auto peers = settings.value(QStringLiteral("peers")).toArray();
    if (peers.isEmpty()) return std::nullopt;
    const auto endpoint = peers.first().toObject().value(QStringLiteral("endpoint"));
    if (!endpoint.isString()) return std::nullopt;
    const QString e = endpoint.toString();
    const int colon = e.lastIndexOf(QLatin1Char(':'));
    if (colon < 0) return std::nullopt;
    bool ok = false;
    const int port = e.mid(colon + 1).toInt(&ok);
    if (!ok) return std::nullopt;
    QString host = e.left(colon);
    if (host.startsWith(QLatin1Char('['))) host.remove(0, 1);
    if (host.endsWith(QLatin1Char(']'))) host.chop(1);
    if (host.isEmpty()) return std::nullopt;
    return qMakePair(host, port);
}

bool isUdpServer(const Profile &profile, const QString &tag)
{
    if (profile.outbound || !profile.isJson()) return false;
    const QJsonObject config = parse(profile.xrayJson);
    for (const auto &v : objects(config, QStringLiteral("outbounds"))) {
        const QJsonObject o = v.toObject();
        const QString protocol = str(o, QStringLiteral("protocol"));
        const bool udp = protocol == QLatin1String("hysteria") || protocol == QLatin1String("wireguard");
        if (!tag.isEmpty() && str(o, QStringLiteral("tag")) == tag) return udp;
        if (tag.isEmpty() && (ProxyProtocols.contains(protocol) || udp)) return udp;
    }
    return false;
}

std::optional<QPair<QString, int>> serverOf(const Profile &profile, const QString &tag)
{
    if (profile.outbound) return qMakePair(profile.outbound->address, profile.outbound->port);
    if (!profile.isJson()) return std::nullopt;
    const QJsonObject config = parse(profile.xrayJson);
    QJsonObject outbound;
    bool found = false;
    for (const auto &v : objects(config, QStringLiteral("outbounds"))) {
        const QJsonObject o = v.toObject();
        if ((tag.isEmpty() && ProxyProtocols.contains(str(o, QStringLiteral("protocol")))) || (!tag.isEmpty() && str(o, QStringLiteral("tag")) == tag)) {
            outbound = o;
            found = true;
            break;
        }
    }
    // A WireGuard-only config (wireguard:// links).
    if (!found && tag.isEmpty())
        for (const auto &v : objects(config, QStringLiteral("outbounds")))
            if (str(v.toObject(), QStringLiteral("protocol")) == QLatin1String("wireguard")) {
                outbound = v.toObject();
                found = true;
                break;
            }
    if (!found || !outbound.value(QStringLiteral("settings")).isObject()) return std::nullopt;
    const QJsonObject settings = outbound.value(QStringLiteral("settings")).toObject();
    if (const auto wg = wireGuardEndpoint(settings)) return wg;
    QJsonObject server = settings;
    for (const QString key : {QStringLiteral("vnext"), QStringLiteral("servers")}) {
        const auto list = settings.value(key).toArray();
        if (!list.isEmpty() && list.first().isObject()) {
            server = list.first().toObject();
            break;
        }
    }
    if (!server.value(QStringLiteral("address")).isString() || !server.value(QStringLiteral("port")).isDouble()) return std::nullopt;
    return qMakePair(server.value(QStringLiteral("address")).toString(), server.value(QStringLiteral("port")).toInt());
}

namespace {
/** Whether [host] is a private or local address, where Xray still allows plaintext. */
bool privateHost(const QString &host)
{
    QHostAddress address(host);
    if (address.isNull()) return host.compare(QLatin1String("localhost"), Qt::CaseInsensitive) == 0;
    return address.isLoopback() || address.isPrivateUse() || address.isLinkLocal() || address.isSiteLocal() || address.isUniqueLocalUnicast();
}

QString targetHost(const QJsonObject &settings)
{
    if (settings.contains(QStringLiteral("address"))) return settings.value(QStringLiteral("address")).toString();
    for (const char *list : {"vnext", "servers"}) {
        const QJsonArray a = settings.value(QLatin1String(list)).toArray();
        if (!a.isEmpty()) return a.first().toObject().value(QStringLiteral("address")).toString();
    }
    return {};
}
}  // namespace

QString plaintextReason(const QJsonObject &outbound)
{
    const QString protocol = outbound.value(QStringLiteral("protocol")).toString().toLower();
    const QJsonObject settings = outbound.value(QStringLiteral("settings")).toObject();
    if (privateHost(targetHost(settings))) return {};
    if (protocol == QLatin1String("shadowsocks")) {
        QStringList methods{settings.value(QStringLiteral("method")).toString()};
        for (const auto &v : settings.value(QStringLiteral("servers")).toArray()) methods << v.toObject().value(QStringLiteral("method")).toString();
        for (const QString &m : methods)
            if (m.compare(QLatin1String("none"), Qt::CaseInsensitive) == 0 || m.compare(QLatin1String("plain"), Qt::CaseInsensitive) == 0)
                return Lang::t(QStringLiteral("Сервер использует Shadowsocks без шифрования, ядро его больше не поддерживает. Попросите у провайдера сервер с поддерживаемым шифром."),
                               QStringLiteral("The server uses Shadowsocks without encryption, which the core no longer supports. Ask the provider for a server with a supported cipher."));
        return {};
    }
    if (protocol != QLatin1String("vless") && protocol != QLatin1String("vmess") && protocol != QLatin1String("trojan")) return {};
    const QString security = outbound.value(QStringLiteral("streamSettings")).toObject().value(QStringLiteral("security")).toString().toLower();
    if (!security.isEmpty() && security != QLatin1String("none")) return {};
    if (protocol == QLatin1String("vmess")) {
        // VMess encrypts by itself unless told not to.
        bool open = false;
        for (const auto &v : settings.value(QStringLiteral("vnext")).toArray())
            for (const auto &u : v.toObject().value(QStringLiteral("users")).toArray()) {
                const QString e = u.toObject().value(QStringLiteral("security")).toString().toLower();
                open = open || e == QLatin1String("none") || e == QLatin1String("zero");
            }
        const QString direct = settings.value(QStringLiteral("security")).toString().toLower();
        open = open || direct == QLatin1String("none") || direct == QLatin1String("zero");
        if (!open) return {};
    }
    return Lang::t(QStringLiteral("Сервер передаёт трафик без шифрования, ядро такое больше не допускает. Попросите у провайдера сервер с TLS или REALITY."),
                   QStringLiteral("The server sends traffic unencrypted, which the core no longer allows. Ask the provider for a server with TLS or REALITY."));
}

QString plaintextReason(const Profile &profile)
{
    const QJsonObject config = QJsonDocument::fromJson(build(profile).toUtf8()).object();
    QHash<QString, QJsonObject> byTag;
    QJsonObject first;
    for (const auto &v : config.value(QStringLiteral("outbounds")).toArray()) {
        const QJsonObject o = v.toObject();
        byTag.insert(o.value(QStringLiteral("tag")).toString(), o);
        const QString protocol = o.value(QStringLiteral("protocol")).toString();
        if (first.isEmpty() && protocol != QLatin1String("freedom") && protocol != QLatin1String("blackhole") && protocol != QLatin1String("dns")
            && protocol != QLatin1String("loopback"))
            first = o;
    }
    const QStringList members = balancerMembers(profile);
    if (!members.isEmpty()) {
        QString reason;
        for (const QString &tag : members) {
            const QString r = plaintextReason(byTag.value(tag));
            if (r.isEmpty()) return {};
            reason = r;
        }
        return reason;
    }
    return plaintextReason(first);
}

QStringList balancerMembers(const Profile &profile)
{
    if (!profile.isJson()) return {};
    const QJsonObject config = parse(profile.xrayJson);
    QStringList prefixes;
    for (const auto &b : config.value(QStringLiteral("routing")).toObject().value(QStringLiteral("balancers")).toArray())
        for (const auto &s : b.toObject().value(QStringLiteral("selector")).toArray())
            if (s.isString()) prefixes << s.toString();
    if (prefixes.isEmpty()) return {};
    QStringList members;
    for (const auto &v : objects(config, QStringLiteral("outbounds"))) {
        const auto tag = v.toObject().value(QStringLiteral("tag"));
        if (!tag.isString()) continue;
        for (const QString &p : prefixes)
            if (tag.toString().startsWith(p)) {
                members << tag.toString();
                break;
            }
    }
    return members;
}

QJsonObject outboundJson(const Outbound &o)
{
    QJsonObject settings;
    const QJsonObject server{{QStringLiteral("address"), o.address}, {QStringLiteral("port"), o.port}};
    switch (o.protocol) {
    case Protocol::Vless: {
        QJsonObject user{{QStringLiteral("id"), o.credential}, {QStringLiteral("encryption"), orElse(o.encryption, QStringLiteral("none"))}};
        if (!o.flow.isEmpty()) user.insert(QStringLiteral("flow"), o.flow);
        QJsonObject vnext = server;
        vnext.insert(QStringLiteral("users"), QJsonArray{user});
        settings.insert(QStringLiteral("vnext"), QJsonArray{vnext});
        break;
    }
    case Protocol::Vmess: {
        QJsonObject vnext = server;
        vnext.insert(QStringLiteral("users"), QJsonArray{QJsonObject{{QStringLiteral("id"), o.credential}, {QStringLiteral("security"), orElse(o.encryption, QStringLiteral("auto"))}}});
        settings.insert(QStringLiteral("vnext"), QJsonArray{vnext});
        break;
    }
    case Protocol::Trojan: {
        QJsonObject s = server;
        s.insert(QStringLiteral("password"), o.credential);
        settings.insert(QStringLiteral("servers"), QJsonArray{s});
        break;
    }
    case Protocol::Shadowsocks: {
        QJsonObject s = server;
        s.insert(QStringLiteral("method"), o.encryption);
        s.insert(QStringLiteral("password"), o.credential);
        settings.insert(QStringLiteral("servers"), QJsonArray{s});
        break;
    }
    }
    return {
        {QStringLiteral("tag"), ProxyTag},
        {QStringLiteral("protocol"), xrayName(o.protocol)},
        {QStringLiteral("settings"), settings},
        {QStringLiteral("streamSettings"), streamSettings(o)},
    };
}

QString fromOutbound(const Outbound &outbound, const LocalInbound &inbound)
{
    const QJsonObject config{
        {QStringLiteral("log"), QJsonObject{{QStringLiteral("loglevel"), QStringLiteral("warning")}}},
        {QStringLiteral("stats"), QJsonObject()},
        {QStringLiteral("policy"), QJsonObject{{QStringLiteral("system"), statsPolicy()}}},
        {QStringLiteral("dns"), QJsonObject{{QStringLiteral("servers"), QJsonArray{QStringLiteral("1.1.1.1"), QStringLiteral("8.8.8.8")}}}},
        {QStringLiteral("inbounds"), QJsonArray{localInbound(inbound)}},
        {QStringLiteral("outbounds"), QJsonArray{
                                          outboundJson(outbound),
                                          QJsonObject{{QStringLiteral("tag"), QStringLiteral("direct")}, {QStringLiteral("protocol"), QStringLiteral("freedom")}},
                                          QJsonObject{{QStringLiteral("tag"), QStringLiteral("block")}, {QStringLiteral("protocol"), QStringLiteral("blackhole")}},
                                          ownDnsOutbound(QStringLiteral("dns-out"), ProxyTag),
                                      }},
        {QStringLiteral("routing"), QJsonObject{
                                        {QStringLiteral("domainStrategy"), QStringLiteral("AsIs")},
                                        {QStringLiteral("rules"), QJsonArray{
                                                                      // DNS queries caught by the tun go to Xray's DNS, which resolves through the proxy.
                                                                      QJsonObject{{QStringLiteral("inboundTag"), QJsonArray{TunTag}}, {QStringLiteral("port"), QStringLiteral("53")}, {QStringLiteral("outboundTag"), QStringLiteral("dns-out")}},
                                                                      QJsonObject{{QStringLiteral("ip"), strings(PrivateNetworks)}, {QStringLiteral("outboundTag"), QStringLiteral("direct")}},
                                                                  }},
                                    }},
    };
    return text(config);
}

static QJsonDocument exportConfig(const Profile &profile)
{
    const QString raw = profile.isJson() ? profile.xrayJson : (profile.outbound ? standaloneConfig(profile.name, *profile.outbound) : QString());
    auto document = QJsonDocument::fromJson(raw.toUtf8());
    // Keep the provider's raw JSON intact, but export the name edited in the UI.
    if (document.isObject() && !profile.name.trimmed().isEmpty()) {
        auto object = document.object();
        object.insert(QStringLiteral("remarks"), profile.name);
        document.setObject(object);
    }
    return document;
}

QString shareJson(const Profile &profile)
{
    return QString::fromUtf8(exportConfig(profile).toJson(QJsonDocument::Compact));
}

QString editableJson(const Profile &profile)
{
    // Qt indents with four spaces; the editor uses two, like the Android app.
    QString pretty = QString::fromUtf8(exportConfig(profile).toJson(QJsonDocument::Indented));
    QString out;
    out.reserve(pretty.size());
    for (const QString &line : pretty.split(QLatin1Char('\n'))) {
        int spaces = 0;
        while (spaces < line.size() && line[spaces] == QLatin1Char(' ')) ++spaces;
        out += QString(spaces / 2, QLatin1Char(' ')) + line.mid(spaces) + QLatin1Char('\n');
    }
    return out.trimmed();
}

QString adaptJson(const QString &configJson, const LocalInbound &inbound)
{
    const QJsonObject config = parse(configJson);
    const QJsonArray inbounds = objects(config, QStringLiteral("inbounds"));
    QSet<QString> replacedTags;
    std::optional<QJsonObject> sniffing;
    int userLevel = 0;
    bool levelFound = false;
    for (const auto &v : inbounds) {
        const QJsonObject o = v.toObject();
        if (hasString(o, QStringLiteral("tag"))) replacedTags.insert(str(o, QStringLiteral("tag")));
        if (!sniffing && o.value(QStringLiteral("sniffing")).isObject()) sniffing = o.value(QStringLiteral("sniffing")).toObject();
        // Policy levels (timeouts etc.) are chosen by the inbound's user level.
        const auto level = o.value(QStringLiteral("settings")).toObject().value(QStringLiteral("userLevel"));
        if (!levelFound && !level.isUndefined()) {
            levelFound = true;
            userLevel = level.isDouble() ? level.toInt() : 0;
        }
    }
    QJsonObject adapted = config;
    adapted.remove(QStringLiteral("remarks"));
    adapted.insert(QStringLiteral("inbounds"), QJsonArray{localInbound(inbound, sniffing, userLevel)});
    adapted.insert(QStringLiteral("stats"), QJsonObject());
    QJsonObject policy = config.value(QStringLiteral("policy")).toObject();
    QJsonObject system = policy.value(QStringLiteral("system")).toObject();
    const QJsonObject stats = statsPolicy();
    for (auto it = stats.begin(); it != stats.end(); ++it) system.insert(it.key(), it.value());
    policy.insert(QStringLiteral("system"), system);
    adapted.insert(QStringLiteral("policy"), policy);
    if (config.value(QStringLiteral("routing")).isObject())
        adapted.insert(QStringLiteral("routing"), retargetRules(config.value(QStringLiteral("routing")).toObject(), replacedTags, loopbackTags(config)));
    return text(adapted);
}

std::optional<QPair<QString, QString>> jsonInboundAccount(const QString &configJson, const QString &protocol)
{
    const QJsonObject config = parse(configJson);
    for (const auto &v : objects(config, QStringLiteral("inbounds"))) {
        const QJsonObject inbound = v.toObject();
        if (str(inbound, QStringLiteral("protocol")) != protocol) continue;
        const auto accounts = inbound.value(QStringLiteral("settings")).toObject().value(QStringLiteral("accounts")).toArray();
        if (accounts.isEmpty()) continue;
        const QJsonObject a = accounts.first().toObject();
        const QString user = str(a, QStringLiteral("user"));
        if (user.isEmpty()) continue;
        return qMakePair(user, str(a, QStringLiteral("pass")));
    }
    return std::nullopt;
}

QStringList directOutboundTags(const QString &configJson)
{
    QStringList tags;
    for (const auto &v : objects(parse(configJson), QStringLiteral("outbounds"))) {
        const QJsonObject o = v.toObject();
        if (str(o, QStringLiteral("protocol")) == QLatin1String("freedom") && hasString(o, QStringLiteral("tag")) && str(o, QStringLiteral("tag")) != FragmentTag)
            tags << str(o, QStringLiteral("tag"));
    }
    return tags;
}

}  // namespace limcore::XrayConfigBuilder

namespace limcore::XrayConfigBuilder {

QJsonArray noiseEntries(const FragmentSettings &f)
{
    // C5: one noise per line of the packet field.
    QJsonArray noises;
    static const QRegularExpression range(QStringLiteral("^(\\d+)\\s*-\\s*(\\d+)$"));
    auto bounds = [](const QString &text, int floor, int ceiling) -> std::optional<std::pair<int, int>> {
        const auto m = range.match(text.trimmed());
        if (!m.hasMatch()) {
            bool ok = false;
            const int single = text.trimmed().toInt(&ok);
            if (!ok || single < floor || single > ceiling) return std::nullopt;
            return std::pair{single, single};
        }
        const int a = m.captured(1).toInt(), b = m.captured(2).toInt();
        if (a < floor || b > ceiling || a > b) return std::nullopt;
        return std::pair{a, b};
    };
    for (const QString &raw : f.noisePacket.split(QLatin1Char('\n'))) {
        const QString line = raw.trimmed();
        if (line.isEmpty()) continue;
        QJsonObject noise{{QStringLiteral("delay"), f.noiseDelay}};
        if (f.noiseType == QLatin1String("randrange")) {
            // Xray has no byte range: the bytes are drawn here, each time the config is built
            // (every connect), and go to Xray as a hex packet.
            const auto length = bounds(line, 1, 8192);
            const auto bytes = bounds(f.noiseRange.isEmpty() ? QStringLiteral("0-255") : f.noiseRange, 0, 255);
            if (!length || !bytes) continue;
            auto *random = QRandomGenerator::global();
            const int size = int(random->bounded(length->first, length->second + 1));
            QByteArray packet(size, Qt::Uninitialized);
            for (char &c : packet) c = char(random->bounded(bytes->first, bytes->second + 1));
            noise.insert(QStringLiteral("type"), QStringLiteral("hex"));
            noise.insert(QStringLiteral("packet"), QString::fromLatin1(packet.toHex()));
        } else {
            noise.insert(QStringLiteral("type"), f.noiseType);
            noise.insert(QStringLiteral("packet"), line);
        }
        noises << noise;
    }
    return noises;
}

}  // namespace limcore::XrayConfigBuilder
