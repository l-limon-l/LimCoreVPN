#include "data/RoutingProfile.h"

#include "core/Lang.h"
#include "data/Models.h"
#include "parser/ShareUrl.h"

#include <QDateTime>
#include <QJsonArray>
#include <QJsonDocument>
#include <QRegularExpression>
#include <QSet>
#include <QUrl>
#include <QUuid>

namespace limcore {

const QStringList RoutingProfile::DomainStrategies{QStringLiteral("AsIs"), QStringLiteral("IPIfNonMatch"), QStringLiteral("IPOnDemand")};
const QStringList RoutingProfile::RouteOrders{
    QStringLiteral("block-proxy-direct"), QStringLiteral("block-direct-proxy"), QStringLiteral("proxy-direct-block"),
    QStringLiteral("proxy-block-direct"), QStringLiteral("direct-proxy-block"), QStringLiteral("direct-block-proxy"),
};
const QStringList RoutingProfile::LanNetworks{
    QStringLiteral("10.0.0.0/8"), QStringLiteral("172.16.0.0/12"), QStringLiteral("192.168.0.0/16"),
    QStringLiteral("169.254.0.0/16"), QStringLiteral("224.0.0.0/4"), QStringLiteral("255.255.255.255"),
};
const QString RoutingProfile::DefaultGeoipUrl = QStringLiteral("https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat");
const QString RoutingProfile::DefaultGeositeUrl = QStringLiteral("https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat");

namespace {

QString newId() { return QUuid::createUuid().toString(QUuid::WithoutBraces); }

QJsonArray array(const QStringList &values) { return QJsonArray::fromStringList(values); }

QStringList strings(const QJsonValue &v)
{
    QStringList r;
    for (const auto &e : v.toArray()) r << e.toString();
    return r;
}

QString flagText(bool value) { return value ? QStringLiteral("true") : QStringLiteral("false"); }

QString invalidData() { return Lang::t(QStringLiteral("Неверные данные для импорта профиля маршрутизации"), QStringLiteral("Invalid routing profile data")); }
QString invalidName() { return Lang::t(QStringLiteral("Недопустимое имя профиля"), QStringLiteral("Invalid profile name")); }

/** "https%3A%2F%2F…" in a link is decoded; base64 stays as it is. */
QString decodeIfEncoded(const QString &value) { return value.contains(QLatin1Char('%')) ? QUrl::fromPercentEncoding(value.toUtf8()) : value; }

/** A JSON object written as is or in base64; empty if it's neither. */
std::optional<QJsonObject> payloadObject(const QString &text)
{
    QString body = text.trimmed();
    if (!body.startsWith(QLatin1Char('{'))) {
        const auto decoded = decodeBase64(decodeIfEncoded(body));
        if (!decoded) return std::nullopt;
        body = decoded->trimmed();
    }
    const auto doc = QJsonDocument::fromJson(body.toUtf8());
    if (!doc.isObject() || doc.object().isEmpty()) return std::nullopt;
    return doc.object();
}

/** The object's keys lower-cased (Happ matches DomesticDNSDomain = DomesticDnsDomain). */
QHash<QString, QJsonValue> lowerKeys(const QJsonObject &o)
{
    QHash<QString, QJsonValue> r;
    for (auto it = o.begin(); it != o.end(); ++it) r.insert(it.key().toLower(), it.value());
    return r;
}

std::optional<QString> scalar(const QJsonValue &v)
{
    if (v.isString()) return v.toString();
    if (v.isBool()) return flagText(v.toBool());
    if (v.isDouble()) return QString::number(v.toDouble(), 'f', 0);
    return std::nullopt;
}

void appendUnique(QStringList &list, const QString &value)
{
    if (!value.isEmpty() && !list.contains(value)) list << value;
}

}  // namespace

RoutingProfile RoutingProfile::create(const QString &name)
{
    RoutingProfile p;
    p.id = newId();
    p.name = name;
    p.directIps = LanNetworks;
    p.domesticDnsType = DnsDoh;
    p.remoteDnsDomain = QStringLiteral("https://cloudflare-dns.com/dns-query");
    p.remoteDnsIp = QStringLiteral("1.1.1.1");
    p.domesticDnsDomain = QStringLiteral("https://dns.google/dns-query");
    p.domesticDnsIp = QStringLiteral("8.8.8.8");
    p.dnsHosts = {{QStringLiteral("cloudflare-dns.com"), QStringLiteral("1.1.1.1")}, {QStringLiteral("dns.google"), QStringLiteral("8.8.8.8")}};
    p.geoipUrl = DefaultGeoipUrl;
    p.geositeUrl = DefaultGeositeUrl;
    p.lastUpdated = QDateTime::currentSecsSinceEpoch();
    return p;
}

bool RoutingProfile::hasDns() const
{
    return !remoteDnsDomain.trimmed().isEmpty() || !remoteDnsIp.trimmed().isEmpty() || !domesticDnsDomain.trimmed().isEmpty()
           || !domesticDnsIp.trimmed().isEmpty() || !dnsHosts.isEmpty();
}

bool RoutingProfile::isEmpty() const
{
    return directDomains.isEmpty() && directIps.isEmpty() && proxyDomains.isEmpty() && proxyIps.isEmpty() && blockDomains.isEmpty()
           && blockIps.isEmpty() && globalProxy && !hasDns() && !fakeDns;
}

QStringList RoutingProfile::sites(const QString &outbound) const
{
    if (outbound == QLatin1String("proxy")) return proxyDomains;
    if (outbound == QLatin1String("direct")) return directDomains;
    if (outbound == QLatin1String("block")) return blockDomains;
    return {};
}

QStringList RoutingProfile::ips(const QString &outbound) const
{
    if (outbound == QLatin1String("proxy")) return proxyIps;
    if (outbound == QLatin1String("direct")) return directIps;
    if (outbound == QLatin1String("block")) return blockIps;
    return {};
}

void RoutingProfile::setRules(const QString &outbound, const QStringList &sitesList, const QStringList &ipsList)
{
    if (outbound == QLatin1String("proxy")) {
        proxyDomains = sitesList;
        proxyIps = ipsList;
    } else if (outbound == QLatin1String("direct")) {
        directDomains = sitesList;
        directIps = ipsList;
    } else if (outbound == QLatin1String("block")) {
        blockDomains = sitesList;
        blockIps = ipsList;
    }
}

bool RoutingProfile::sameContent(const RoutingProfile &other) const
{
    QJsonObject a = toJson(), b = other.toJson();
    for (const char *key : {"id", "name", "lastUpdated"}) {
        a.remove(QLatin1String(key));
        b.remove(QLatin1String(key));
    }
    return a == b;
}

QJsonObject RoutingProfile::toJson() const
{
    QJsonObject hosts;
    for (auto it = dnsHosts.cbegin(); it != dnsHosts.cend(); ++it) hosts.insert(it.key(), it.value());
    // Every field written out: the defaults of fromJson are those of the older format.
    return {
        {QStringLiteral("id"), id},
        {QStringLiteral("name"), name},
        {QStringLiteral("directDomains"), array(directDomains)},
        {QStringLiteral("directIps"), array(directIps)},
        {QStringLiteral("proxyDomains"), array(proxyDomains)},
        {QStringLiteral("proxyIps"), array(proxyIps)},
        {QStringLiteral("blockDomains"), array(blockDomains)},
        {QStringLiteral("blockIps"), array(blockIps)},
        {QStringLiteral("domainStrategy"), domainStrategy},
        {QStringLiteral("globalProxy"), globalProxy},
        {QStringLiteral("routeOrder"), routeOrder},
        {QStringLiteral("remoteDnsType"), remoteDnsType},
        {QStringLiteral("remoteDnsDomain"), remoteDnsDomain},
        {QStringLiteral("remoteDnsIp"), remoteDnsIp},
        {QStringLiteral("domesticDnsType"), domesticDnsType},
        {QStringLiteral("domesticDnsDomain"), domesticDnsDomain},
        {QStringLiteral("domesticDnsIp"), domesticDnsIp},
        {QStringLiteral("dnsHosts"), hosts},
        {QStringLiteral("geoipUrl"), geoipUrl},
        {QStringLiteral("geositeUrl"), geositeUrl},
        {QStringLiteral("fakeDns"), fakeDns},
        {QStringLiteral("lastUpdated"), double(lastUpdated)},
    };
}

RoutingProfile RoutingProfile::fromJson(const QJsonObject &o)
{
    RoutingProfile p;
    p.id = o.value(QLatin1String("id")).toString();
    if (p.id.isEmpty()) p.id = newId();
    p.name = o.value(QLatin1String("name")).toString();
    p.directDomains = strings(o.value(QLatin1String("directDomains")));
    p.directIps = strings(o.value(QLatin1String("directIps")));
    p.proxyDomains = strings(o.value(QLatin1String("proxyDomains")));
    p.proxyIps = strings(o.value(QLatin1String("proxyIps")));
    p.blockDomains = strings(o.value(QLatin1String("blockDomains")));
    p.blockIps = strings(o.value(QLatin1String("blockIps")));
    p.domainStrategy = o.value(QLatin1String("domainStrategy")).toString(QStringLiteral("IPIfNonMatch"));
    p.globalProxy = o.value(QLatin1String("globalProxy")).toBool(true);
    p.routeOrder = o.value(QLatin1String("routeOrder")).toString(DefaultRouteOrder);
    if (!RouteOrders.contains(p.routeOrder)) p.routeOrder = DefaultRouteOrder;
    p.remoteDnsType = o.value(QLatin1String("remoteDnsType")).toString(DnsDoh);
    p.remoteDnsDomain = o.value(QLatin1String("remoteDnsDomain")).toString();
    p.remoteDnsIp = o.value(QLatin1String("remoteDnsIp")).toString();
    p.domesticDnsType = o.value(QLatin1String("domesticDnsType")).toString(DnsDou);
    p.domesticDnsDomain = o.value(QLatin1String("domesticDnsDomain")).toString();
    p.domesticDnsIp = o.value(QLatin1String("domesticDnsIp")).toString();
    const auto hosts = o.value(QLatin1String("dnsHosts")).toObject();
    for (auto it = hosts.begin(); it != hosts.end(); ++it) p.dnsHosts.insert(it.key(), it.value().toString());
    p.geoipUrl = o.value(QLatin1String("geoipUrl")).toString();
    p.geositeUrl = o.value(QLatin1String("geositeUrl")).toString();
    p.fakeDns = o.value(QLatin1String("fakeDns")).toBool(false);
    p.lastUpdated = qint64(o.value(QLatin1String("lastUpdated")).toDouble(0));
    return p;
}

QJsonObject RoutingProfile::happJson() const
{
    QJsonObject hosts;
    for (auto it = dnsHosts.cbegin(); it != dnsHosts.cend(); ++it) hosts.insert(it.key(), it.value());
    // QJsonObject keeps its keys sorted, which is the order Happ writes them in.
    return {
        {QStringLiteral("BlockIp"), array(blockIps)},
        {QStringLiteral("BlockSites"), array(blockDomains)},
        {QStringLiteral("DirectIp"), array(directIps)},
        {QStringLiteral("DirectSites"), array(directDomains)},
        {QStringLiteral("DnsHosts"), hosts},
        {QStringLiteral("DomainStrategy"), domainStrategy},
        {QStringLiteral("DomesticDNSDomain"), domesticDnsDomain},
        {QStringLiteral("DomesticDNSIP"), domesticDnsIp},
        {QStringLiteral("DomesticDNSType"), domesticDnsType},
        {QStringLiteral("FakeDNS"), flagText(fakeDns)},
        {QStringLiteral("Geoipurl"), geoipUrl},
        {QStringLiteral("Geositeurl"), geositeUrl},
        {QStringLiteral("GlobalProxy"), flagText(globalProxy)},
        {QStringLiteral("LastUpdated"), double(lastUpdated > 0 ? lastUpdated : QDateTime::currentSecsSinceEpoch())},
        {QStringLiteral("Name"), name},
        {QStringLiteral("ProxyIp"), array(proxyIps)},
        {QStringLiteral("ProxySites"), array(proxyDomains)},
        {QStringLiteral("RemoteDNSDomain"), remoteDnsDomain},
        {QStringLiteral("RemoteDNSIP"), remoteDnsIp},
        {QStringLiteral("RemoteDNSType"), remoteDnsType},
        {QStringLiteral("RouteOrder"), routeOrder},
    };
}

QString RoutingProfile::exportJson(const RoutingProfile &profile)
{
    return QString::fromUtf8(QJsonDocument(profile.happJson()).toJson(QJsonDocument::Indented)).trimmed();
}

QString RoutingProfile::exportLink(const RoutingProfile &profile)
{
    return QStringLiteral("happ://routing/add/") + QString::fromLatin1(exportJson(profile).toUtf8().toBase64());
}

bool RoutingProfile::isIpRule(const QString &rule)
{
    static const QRegularExpression ipv4(QStringLiteral("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(/(\\d{1,2}))?$"));
    static const QRegularExpression ipv6(QStringLiteral("^[0-9a-fA-F:]*:[0-9a-fA-F:]*(/\\d{1,3})?$"));
    if (rule.startsWith(QLatin1String("geoip:"), Qt::CaseInsensitive)) return true;
    if (const auto m = ipv4.match(rule); m.hasMatch()) {
        for (int i = 1; i <= 4; ++i)
            if (m.captured(i).toInt() > 255) return false;
        return m.captured(6).isEmpty() || m.captured(6).toInt() <= 32;
    }
    return ipv6.match(rule).hasMatch();
}

QString RoutingProfile::addLocalNetworks(const QString &text)
{
    QSet<QString> present;
    for (const QString &line : text.split(QLatin1Char('\n')))
        for (const QString &piece : line.split(QLatin1Char(','))) present.insert(piece.trimmed());
    QStringList missing;
    for (const auto &network : LanNetworks)
        if (!present.contains(network)) missing << network;
    if (missing.isEmpty()) return text;
    const auto separator = text.isEmpty() || text.endsWith(QLatin1Char('\n')) ? QString() : QStringLiteral("\n");
    return text + separator + missing.join(QLatin1Char('\n'));
}

QPair<QStringList, QStringList> RoutingProfile::classify(const QString &text)
{
    QStringList sitesList, ipsList;
    // Split by lines and commas, never by spaces: regexps may contain them.
    for (const QString &line : text.split(QLatin1Char('\n')))
        for (const QString &piece : line.split(QLatin1Char(','))) {
            const QString rule = piece.trimmed();
            if (rule.isEmpty()) continue;
            static const QStringList sitePrefixes{QStringLiteral("geosite:"), QStringLiteral("domain:"), QStringLiteral("regexp:"), QStringLiteral("full:")};
            bool site = false;
            for (const QString &prefix : sitePrefixes) site = site || rule.startsWith(prefix, Qt::CaseInsensitive);
            if (!site && isIpRule(rule)) ipsList << rule;
            else sitesList << rule;
        }
    return {sitesList, ipsList};
}

// ---- Import ----

bool RoutingImport::isLink(const QString &text)
{
    const QString t = text.trimmed().toLower();
    for (const char *scheme : {"happ://routing/", "limcore://routing/", "incy://routing/"})
        if (t.startsWith(QLatin1String(scheme))) return true;
    return t.startsWith(QLatin1String("v2raytun://import_route/"));
}

RoutingImport RoutingImport::parse(const QString &text)
{
    const QString trimmed = text.trimmed();
    const QString lower = trimmed.toLower();
    QString payload = trimmed;
    Action action = Action::Add;
    bool v2rayTun = false;
    static const QRegularExpression link(QStringLiteral("^[a-z][a-z0-9+.-]*://"));
    if (link.match(lower).hasMatch()) {
        const QString scheme = before(lower, QStringLiteral("://"));
        const QString rest = after(trimmed, QStringLiteral("://"));
        if (scheme == QLatin1String("v2raytun")) {
            if (!rest.startsWith(QLatin1String("import_route/"), Qt::CaseInsensitive)) return {Action::Add, std::nullopt, invalidData()};
            payload = rest.mid(int(QStringLiteral("import_route/").size()));
            v2rayTun = true;
        } else if (scheme == QLatin1String("happ") || scheme == QLatin1String("limcore") || scheme == QLatin1String("incy")) {
            if (!rest.startsWith(QLatin1String("routing/"), Qt::CaseInsensitive)) return {Action::Add, std::nullopt, invalidData()};
            const QString path = rest.mid(8);
            const QString what = before(path, QStringLiteral("/")).toLower();
            if (what == QLatin1String("off")) return {Action::Off};
            if (what == QLatin1String("onadd")) action = Action::OnAdd;
            else if (what != QLatin1String("add")) return {Action::Add, std::nullopt, invalidData()};
            payload = after(path, QStringLiteral("/"));
        } else {
            return {Action::Add, std::nullopt, invalidData()};
        }
    }
    const auto object = payloadObject(payload);
    if (!object) return {action, std::nullopt, invalidData()};
    // v2RayTun sends an Xray routing object (with rules); Happ and INCY their own keys.
    const auto keys = lowerKeys(*object);
    RoutingImport result = v2rayTun || keys.value(QStringLiteral("rules")).isArray() ? fromV2RayTun(*object) : fromHapp(*object);
    result.action = action;
    return result;
}

RoutingImport RoutingImport::fromHapp(const QJsonObject &payload)
{
    RoutingImport result;
    if (payload.isEmpty()) {
        result.error = invalidData();
        return result;
    }
    const auto keys = lowerKeys(payload);
    auto value = [&](std::initializer_list<const char *> names) -> QJsonValue {
        for (const char *n : names) {
            const QJsonValue v = keys.value(QString::fromLatin1(n));
            if (!v.isUndefined() && !v.isNull()) return v;
        }
        return {};
    };
    auto text = [&](std::initializer_list<const char *> names) { return scalar(value(names)).value_or(QString()).trimmed(); };
    auto boolean = [&](std::initializer_list<const char *> names, bool absent) {
        const QJsonValue v = value(names);
        if (v.isBool()) return v.toBool();
        if (v.isDouble()) return v.toDouble() != 0;
        if (v.isString()) {
            const QString s = v.toString().trimmed().toLower();
            return s == QLatin1String("true") || s == QLatin1String("1");
        }
        return absent;
    };
    auto list = [&](std::initializer_list<const char *> names) {
        QStringList r;
        for (const auto &e : value(names).toArray()) {
            const QString s = scalar(e).value_or(QString()).trimmed();
            if (!s.isEmpty()) r << s;
        }
        return r;
    };
    auto dnsType = [&](const QString &v, const QString &fallback) {
        if (v.compare(RoutingProfile::DnsDoh, Qt::CaseInsensitive) == 0) return RoutingProfile::DnsDoh;
        if (v.compare(RoutingProfile::DnsDou, Qt::CaseInsensitive) == 0) return RoutingProfile::DnsDou;
        return fallback;
    };

    QString name = text({"name"});
    if (name.isEmpty()) name = QStringLiteral("Default");
    if (name.size() > RoutingProfile::MaxNameLength) {
        result.error = invalidName();
        return result;
    }
    RoutingProfile p = RoutingProfile::create(name);
    p.globalProxy = boolean({"globalproxy"}, true);
    const QString order = text({"routeorder"}).toLower();
    p.routeOrder = RoutingProfile::RouteOrders.contains(order) ? order : RoutingProfile::DefaultRouteOrder;
    // Our own stored keys are read too (profiles exported by older LimCore versions).
    p.blockIps = list({"blockip", "blockips"});
    p.blockDomains = list({"blocksites", "blockdomains"});
    p.directDomains = list({"directsites", "directdomains"});
    p.proxyIps = list({"proxyip", "proxyips"});
    p.proxyDomains = list({"proxysites", "proxydomains"});
    if (const QStringList direct = list({"directip", "directips"}); !direct.isEmpty()) p.directIps = direct;
    QMap<QString, QString> hosts;
    const QJsonObject hostsObject = value({"dnshosts"}).toObject();
    for (auto it = hostsObject.begin(); it != hostsObject.end(); ++it) {
        const QString ip = scalar(it.value()).value_or(QString()).trimmed();
        if (!it.key().trimmed().isEmpty() && !ip.isEmpty()) hosts.insert(it.key().trimmed(), ip);
    }
    if (!hosts.isEmpty()) p.dnsHosts = hosts;
    const QString strategy = text({"domainstrategy"});
    for (const QString &s : RoutingProfile::DomainStrategies)
        if (s.compare(strategy, Qt::CaseInsensitive) == 0) p.domainStrategy = s;
    p.remoteDnsType = dnsType(text({"remotednstype"}), p.remoteDnsType);
    if (const QString v = text({"remotednsdomain"}); !v.isEmpty()) p.remoteDnsDomain = v;
    if (const QString v = text({"remotednsip"}); !v.isEmpty()) p.remoteDnsIp = v;
    p.domesticDnsType = dnsType(text({"domesticdnstype"}), p.domesticDnsType);
    if (const QString v = text({"domesticdnsdomain"}); !v.isEmpty()) p.domesticDnsDomain = v;
    if (const QString v = text({"domesticdnsip"}); !v.isEmpty()) p.domesticDnsIp = v;
    p.fakeDns = boolean({"fakedns"}, false);
    if (const QString v = text({"geoipurl"}); !v.isEmpty()) p.geoipUrl = v;
    if (const QString v = text({"geositeurl"}); !v.isEmpty()) p.geositeUrl = v;
    bool ok = false;
    const qint64 updated = text({"lastupdated"}).toLongLong(&ok);
    if (ok && updated > 0) {
        p.lastUpdated = updated;
        result.hasLastUpdated = true;
    }
    result.profile = p;
    return result;
}

RoutingImport RoutingImport::fromV2RayTun(const QJsonObject &routing)
{
    RoutingImport result;
    result.v2rayTun = true;
    const auto keys = lowerKeys(routing);
    QString name = scalar(keys.value(QStringLiteral("name"))).value_or(QString()).trimmed();
    if (name.isEmpty()) name = QStringLiteral("v2RayTun");
    if (name.size() > RoutingProfile::MaxNameLength) {
        result.error = invalidName();
        return result;
    }
    RoutingProfile p = RoutingProfile::create(name);
    const QString strategy = scalar(keys.value(QStringLiteral("domainstrategy"))).value_or(QString()).trimmed();
    for (const QString &s : RoutingProfile::DomainStrategies)
        if (s.compare(strategy, Qt::CaseInsensitive) == 0) p.domainStrategy = s;

    auto outboundOf = [](const QString &tag) -> QString {
        const QString t = tag.trimmed().toLower();
        if (t == QLatin1String("proxy") || t.startsWith(QLatin1String("proxy-"))) return QStringLiteral("proxy");
        if (t == QLatin1String("direct") || t == QLatin1String("freedom") || t == QLatin1String("bypass")) return QStringLiteral("direct");
        if (t == QLatin1String("block") || t == QLatin1String("blackhole") || t == QLatin1String("reject")) return QStringLiteral("block");
        return {};
    };
    QMap<QString, QStringList> sites, ips;
    QStringList order;
    for (const auto &v : keys.value(QStringLiteral("rules")).toArray()) {
        const auto rule = lowerKeys(v.toObject());
        const QString outbound = outboundOf(rule.value(QStringLiteral("outboundtag")).toString());
        const QJsonArray domains = rule.value(QStringLiteral("domain")).toArray();
        const QJsonArray addresses = rule.value(QStringLiteral("ip")).toArray();
        // Port-, network- or protocol-only rules (BitTorrent → direct) and unknown outbounds can't be expressed.
        if (outbound.isEmpty() || (domains.isEmpty() && addresses.isEmpty())) {
            ++result.skippedRules;
            continue;
        }
        if (!order.contains(outbound)) order << outbound;
        for (const auto &d : domains) appendUnique(sites[outbound], d.toString().trimmed());
        for (const auto &a : addresses) appendUnique(ips[outbound], a.toString().trimmed());
    }
    for (const QString &outbound : RoutingProfile::DefaultRouteOrder.split(QLatin1Char('-')))
        if (!order.contains(outbound)) order << outbound;
    p.routeOrder = order.join(QLatin1Char('-'));
    for (const QString &outbound : {QStringLiteral("proxy"), QStringLiteral("direct"), QStringLiteral("block")}) {
        QStringList outboundIps = ips.value(outbound);
        // As with Happ's DirectIp, the LAN networks stay unless the rules name direct IPs.
        if (outbound == QLatin1String("direct") && outboundIps.isEmpty()) outboundIps = p.directIps;
        p.setRules(outbound, sites.value(outbound), outboundIps);
    }
    result.profile = p;
    return result;
}

// ---- Stored state ----

QJsonObject RoutingEntry::toJson() const
{
    QJsonObject o{{QStringLiteral("profile"), profile.toJson()}};
    auto file = [](const GeoFileState &s) { return QJsonObject{{QStringLiteral("time"), double(s.time)}, {QStringLiteral("size"), double(s.size)}}; };
    o.insert(QStringLiteral("geoip"), file(geoip));
    o.insert(QStringLiteral("geosite"), file(geosite));
    if (geoError) o.insert(QStringLiteral("geoError"), true);
    if (notAvailable) o.insert(QStringLiteral("notAvailable"), true);
    if (snapshot) o.insert(QStringLiteral("snapshot"), snapshot->toJson());
    if (pending) o.insert(QStringLiteral("pending"), pending->toJson());
    if (geoAlternate) o.insert(QStringLiteral("geoAlternate"), true);
    if (providerGeoAt) o.insert(QStringLiteral("providerGeoAt"), double(providerGeoAt));
    return o;
}

RoutingEntry RoutingEntry::fromJson(const QJsonObject &o)
{
    RoutingEntry e;
    e.profile = RoutingProfile::fromJson(o.value(QLatin1String("profile")).toObject());
    auto file = [](const QJsonValue &v) {
        const QJsonObject f = v.toObject();
        return GeoFileState{qint64(f.value(QLatin1String("time")).toDouble()), qint64(f.value(QLatin1String("size")).toDouble())};
    };
    e.geoip = file(o.value(QLatin1String("geoip")));
    e.geosite = file(o.value(QLatin1String("geosite")));
    e.geoError = o.value(QLatin1String("geoError")).toBool();
    e.notAvailable = o.value(QLatin1String("notAvailable")).toBool();
    if (o.value(QLatin1String("snapshot")).isObject()) e.snapshot = RoutingProfile::fromJson(o.value(QLatin1String("snapshot")).toObject());
    if (o.value(QLatin1String("pending")).isObject()) e.pending = RoutingProfile::fromJson(o.value(QLatin1String("pending")).toObject());
    e.geoAlternate = o.value(QLatin1String("geoAlternate")).toBool();
    e.providerGeoAt = qint64(o.value(QLatin1String("providerGeoAt")).toDouble());
    return e;
}

RoutingEntry *RoutingOwner::find(const QString &name)
{
    for (auto &e : profiles)
        if (e.profile.name == name) return &e;
    return nullptr;
}

const RoutingEntry *RoutingOwner::find(const QString &name) const
{
    for (const auto &e : profiles)
        if (e.profile.name == name) return &e;
    return nullptr;
}

QJsonObject RoutingOwner::toJson() const
{
    QJsonArray list;
    for (const auto &e : profiles) list.append(e.toJson());
    return {
        {QStringLiteral("id"), id},
        {QStringLiteral("enabled"), enabled},
        {QStringLiteral("selected"), selected},
        {QStringLiteral("ignoreProfile"), ignoreProfile},
        {QStringLiteral("providerRoutingDisabled"), providerDisabled},
        {QStringLiteral("profiles"), list},
    };
}

RoutingOwner RoutingOwner::fromJson(const QJsonObject &o)
{
    RoutingOwner owner;
    owner.id = o.value(QLatin1String("id")).toString();
    owner.enabled = o.value(QLatin1String("enabled")).toBool();
    owner.selected = o.value(QLatin1String("selected")).toString();
    owner.ignoreProfile = o.value(QLatin1String("ignoreProfile")).toBool();
    owner.providerDisabled = o.value(QLatin1String("providerRoutingDisabled")).toBool();
    for (const auto &v : o.value(QLatin1String("profiles")).toArray()) owner.profiles << RoutingEntry::fromJson(v.toObject());
    return owner;
}

RoutingOwner *RoutingStore::owner(const QString &id)
{
    for (auto &o : owners)
        if (o.id == id) return &o;
    return nullptr;
}

const RoutingOwner *RoutingStore::owner(const QString &id) const
{
    for (const auto &o : owners)
        if (o.id == id) return &o;
    return nullptr;
}

RoutingOwner &RoutingStore::ensure(const QString &id)
{
    if (RoutingOwner *o = owner(id)) return *o;
    owners << RoutingOwner{id};
    return owners.last();
}

const RoutingEntry *RoutingStore::byId(const QString &profileId) const
{
    for (const auto &o : owners)
        for (const auto &e : o.profiles)
            if (e.profile.id == profileId) return &e;
    return nullptr;
}

QJsonObject RoutingStore::toJson() const
{
    QJsonArray list;
    for (const auto &o : owners) list.append(o.toJson());
    return {{QStringLiteral("version"), 1}, {QStringLiteral("owners"), list}};
}

RoutingStore RoutingStore::fromJson(const QJsonObject &o)
{
    RoutingStore s;
    for (const auto &v : o.value(QLatin1String("owners")).toArray()) s.owners << RoutingOwner::fromJson(v.toObject());
    return s;
}

RoutingStore RoutingStore::migrate(const RoutingState &old, const StoredData &data, const std::function<QString()> &makeId,
                                   QMap<QString, QString> *copies)
{
    RoutingStore store;
    // Profiles a subscription used as its own.
    QSet<QString> tied;
    for (const auto &s : data.subscriptions)
        if (!s.routingProfileId.isEmpty() && old.find(s.routingProfileId)) tied.insert(s.routingProfileId);
    auto entryOf = [](const RoutingProfile &p) {
        RoutingEntry e;
        e.profile = p;
        if (e.profile.name.trimmed().isEmpty()) e.profile.name = QStringLiteral("Default");
        e.profile.name = e.profile.name.left(RoutingProfile::MaxNameLength);
        return e;
    };
    auto add = [](RoutingOwner &owner, RoutingEntry entry) {
        // Names are unique per owner; the old list didn't always keep them so.
        const QString base = entry.profile.name;
        for (int n = 2; owner.find(entry.profile.name); ++n) entry.profile.name = QStringLiteral("%1 (%2)").arg(base.left(RoutingProfile::MaxNameLength - 6)).arg(n);
        owner.profiles << entry;
        return entry.profile.name;
    };
    // A profile in a second place gets an id (and a geo folder) of its own.
    QSet<QString> placed;
    auto place = [&](RoutingOwner &owner, const RoutingProfile &p) {
        RoutingEntry e = entryOf(p);
        if (placed.contains(p.id)) {
            e.profile.id = makeId();
            if (copies) copies->insert(e.profile.id, p.id);
        }
        placed.insert(p.id);
        return add(owner, e);
    };

    const RoutingProfile *active = old.active();
    if (!old.profiles.isEmpty()) {
        RoutingOwner &list = store.ensure(ServerList);
        for (const auto &p : old.profiles) {
            if (tied.contains(p.id) && (!active || active->id != p.id)) continue;
            const QString name = place(list, p);
            if (active && active->id == p.id) list.selected = name;
        }
        list.enabled = active != nullptr;
        if (list.selected.isEmpty() && !list.profiles.isEmpty()) list.selected = list.profiles.first().profile.name;
        if (list.profiles.isEmpty()) store.owners.removeIf([](const RoutingOwner &o) { return o.id == ServerList; });
    }
    for (const auto &s : data.subscriptions) {
        bool json = false, any = false;
        for (const auto &p : data.profiles)
            if (p.subscriptionId == s.id) {
                any = true;
                json = p.isJson();
                if (!json) break;
            }
        json = json && any;
        const RoutingProfile *own = s.routingProfileId.isEmpty() ? nullptr : old.find(s.routingProfileId);
        const RoutingProfile *use = own ? own : (json ? nullptr : active);
        if (!use) continue;
        RoutingOwner &owner = store.ensure(s.id);
        owner.selected = place(owner, *use);
        if (own) owner.profiles.last().snapshot = owner.profiles.last().profile;
        // JSON subscriptions' routing isn't the user's switch: only the provider turns it off.
        if (json) {
            owner.enabled = true;
            owner.providerDisabled = !s.routingEnabled;
        } else {
            owner.enabled = s.routingEnabled;
        }
    }
    return store;
}

// ---- The older global state ----

const RoutingProfile *RoutingState::find(const QString &id) const
{
    for (const auto &p : profiles)
        if (p.id == id) return &p;
    return nullptr;
}

const RoutingProfile *RoutingState::active() const { return activeId.isEmpty() ? nullptr : find(activeId); }

QJsonObject RoutingState::toJson() const
{
    QJsonArray list;
    for (const auto &p : profiles) list.append(p.toJson());
    QJsonObject o;
    if (!list.isEmpty()) o.insert(QStringLiteral("profiles"), list);
    if (!activeId.isEmpty()) o.insert(QStringLiteral("activeId"), activeId);
    return o;
}

RoutingState RoutingState::fromJson(const QJsonObject &o)
{
    RoutingState s;
    for (const auto &v : o.value(QLatin1String("profiles")).toArray()) s.profiles << RoutingProfile::fromJson(v.toObject());
    s.activeId = o.value(QLatin1String("activeId")).toString();
    return s;
}

}  // namespace limcore
