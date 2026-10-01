#include "data/RoutingProfile.h"

#include "parser/ShareUrl.h"

#include <QDateTime>
#include <QJsonArray>
#include <QJsonDocument>
#include <QUuid>

namespace limcore {

const QStringList RoutingProfile::DomainStrategies{QStringLiteral("AsIs"), QStringLiteral("IPIfNonMatch"), QStringLiteral("IPOnDemand")};

bool RoutingProfile::hasDns() const
{
    return !remoteDnsDomain.trimmed().isEmpty() || !remoteDnsIp.trimmed().isEmpty() || !domesticDnsDomain.trimmed().isEmpty()
           || !domesticDnsIp.trimmed().isEmpty() || !dnsHosts.isEmpty();
}

bool RoutingProfile::isEmpty() const
{
    return directDomains.isEmpty() && directIps.isEmpty() && proxyDomains.isEmpty() && proxyIps.isEmpty() && blockDomains.isEmpty()
           && blockIps.isEmpty() && globalProxy && !hasDns();
}

namespace {

QJsonArray array(const QStringList &values) { return QJsonArray::fromStringList(values); }

QStringList strings(const QJsonValue &v)
{
    QStringList r;
    for (const auto &e : v.toArray()) r << e.toString();
    return r;
}

}  // namespace

QJsonObject RoutingProfile::toJson() const
{
    QJsonObject o{{QStringLiteral("id"), id}, {QStringLiteral("name"), name}};
    auto putList = [&](const char *k, const QStringList &v) {
        if (!v.isEmpty()) o.insert(QLatin1String(k), array(v));
    };
    putList("directDomains", directDomains);
    putList("directIps", directIps);
    putList("proxyDomains", proxyDomains);
    putList("proxyIps", proxyIps);
    putList("blockDomains", blockDomains);
    putList("blockIps", blockIps);
    if (domainStrategy != QLatin1String("IPIfNonMatch")) o.insert(QStringLiteral("domainStrategy"), domainStrategy);
    if (!globalProxy) o.insert(QStringLiteral("globalProxy"), false);
    if (remoteDnsType != DnsDoh) o.insert(QStringLiteral("remoteDnsType"), remoteDnsType);
    if (!remoteDnsDomain.isEmpty()) o.insert(QStringLiteral("remoteDnsDomain"), remoteDnsDomain);
    if (!remoteDnsIp.isEmpty()) o.insert(QStringLiteral("remoteDnsIp"), remoteDnsIp);
    if (domesticDnsType != DnsDou) o.insert(QStringLiteral("domesticDnsType"), domesticDnsType);
    if (!domesticDnsDomain.isEmpty()) o.insert(QStringLiteral("domesticDnsDomain"), domesticDnsDomain);
    if (!domesticDnsIp.isEmpty()) o.insert(QStringLiteral("domesticDnsIp"), domesticDnsIp);
    if (!dnsHosts.isEmpty()) {
        QJsonObject hosts;
        for (auto it = dnsHosts.cbegin(); it != dnsHosts.cend(); ++it) hosts.insert(it.key(), it.value());
        o.insert(QStringLiteral("dnsHosts"), hosts);
    }
    if (!geoipUrl.isEmpty()) o.insert(QStringLiteral("geoipUrl"), geoipUrl);
    if (!geositeUrl.isEmpty()) o.insert(QStringLiteral("geositeUrl"), geositeUrl);
    if (fakeDns) o.insert(QStringLiteral("fakeDns"), true);
    return o;
}

RoutingProfile RoutingProfile::fromJson(const QJsonObject &o)
{
    RoutingProfile p;
    p.id = o.value(QLatin1String("id")).toString();
    if (p.id.isEmpty()) p.id = QUuid::createUuid().toString(QUuid::WithoutBraces);
    p.name = o.value(QLatin1String("name")).toString();
    p.directDomains = strings(o.value(QLatin1String("directDomains")));
    p.directIps = strings(o.value(QLatin1String("directIps")));
    p.proxyDomains = strings(o.value(QLatin1String("proxyDomains")));
    p.proxyIps = strings(o.value(QLatin1String("proxyIps")));
    p.blockDomains = strings(o.value(QLatin1String("blockDomains")));
    p.blockIps = strings(o.value(QLatin1String("blockIps")));
    p.domainStrategy = o.value(QLatin1String("domainStrategy")).toString(QStringLiteral("IPIfNonMatch"));
    p.globalProxy = o.value(QLatin1String("globalProxy")).toBool(true);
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
    return p;
}

std::optional<RoutingProfile> RoutingProfile::import(const QString &text)
{
    QString trimmed = text.trimmed();
    for (const QString marker : {QStringLiteral("routing/onadd/"), QStringLiteral("routing/add/")}) {
        const QString rest = after(trimmed, marker);
        if (!rest.isEmpty()) {
            trimmed = rest;
            break;
        }
    }
    QString body = trimmed;
    if (!trimmed.startsWith(QLatin1Char('{'))) {
        const auto decoded = decodeBase64(trimmed);
        if (!decoded) return std::nullopt;
        body = *decoded;
    }
    const auto doc = QJsonDocument::fromJson(body.toUtf8());
    if (!doc.isObject()) return std::nullopt;
    const QJsonObject obj = doc.object();

    auto first = [&](std::initializer_list<const char *> keys) -> QJsonValue {
        for (const char *k : keys)
            if (obj.contains(QLatin1String(k)) && !obj.value(QLatin1String(k)).isNull()) return obj.value(QLatin1String(k));
        return {};
    };
    auto list = [&](std::initializer_list<const char *> keys) {
        QStringList r;
        for (const char *k : keys) {
            const auto v = obj.value(QLatin1String(k));
            if (!v.isArray()) continue;
            for (const auto &e : v.toArray()) {
                const QString s = e.isString() ? e.toString().trimmed() : QString();
                if (!s.isEmpty()) r << s;
            }
            return r;
        }
        return r;
    };
    auto string = [&](std::initializer_list<const char *> keys) -> std::optional<QString> {
        const auto v = first(keys);
        if (v.isString()) return v.toString();
        if (v.isBool()) return v.toBool() ? QStringLiteral("true") : QStringLiteral("false");
        if (v.isDouble()) return QString::number(v.toDouble(), 'g', 16);
        return std::nullopt;
    };
    auto boolean = [&](std::initializer_list<const char *> keys) -> std::optional<bool> {
        const auto s = string(keys);
        if (!s) return std::nullopt;
        const QString v = s->trimmed().toLower();
        return v == QLatin1String("true") || v == QLatin1String("1");
    };
    auto dnsType = [&](std::optional<QString> value, const QString &fallback) {
        if (value) {
            const QString v = value->trimmed();
            if (v.compare(DnsDoh, Qt::CaseInsensitive) == 0) return DnsDoh;
            if (v.compare(DnsDou, Qt::CaseInsensitive) == 0) return DnsDou;
        }
        return fallback;
    };

    RoutingProfile p;
    p.id = QUuid::createUuid().toString(QUuid::WithoutBraces);
    const auto name = string({"name", "Name"});
    p.name = (name && !name->trimmed().isEmpty()) ? *name : QStringLiteral("Imported");
    p.directDomains = list({"directDomains", "DirectSites"});
    p.directIps = list({"directIps", "DirectIp"});
    p.proxyDomains = list({"proxyDomains", "ProxySites"});
    p.proxyIps = list({"proxyIps", "ProxyIp"});
    p.blockDomains = list({"blockDomains", "BlockSites"});
    p.blockIps = list({"blockIps", "BlockIp"});
    const auto strategy = string({"domainStrategy", "DomainStrategy"});
    p.domainStrategy = (strategy && DomainStrategies.contains(*strategy)) ? *strategy : QStringLiteral("IPIfNonMatch");
    p.globalProxy = boolean({"globalProxy", "GlobalProxy"}).value_or(true);
    p.remoteDnsType = dnsType(string({"remoteDnsType", "RemoteDNSType"}), DnsDoh);
    p.remoteDnsDomain = string({"remoteDnsDomain", "RemoteDNSDomain"}).value_or(QString());
    p.remoteDnsIp = string({"remoteDnsIp", "RemoteDNSIP"}).value_or(QString());
    p.domesticDnsType = dnsType(string({"domesticDnsType", "DomesticDNSType"}), DnsDou);
    p.domesticDnsDomain = string({"domesticDnsDomain", "DomesticDNSDomain"}).value_or(QString());
    p.domesticDnsIp = string({"domesticDnsIp", "DomesticDNSIP"}).value_or(QString());
    QJsonValue hosts = obj.value(QLatin1String("dnsHosts"));
    if (!hosts.isObject()) hosts = obj.value(QLatin1String("DnsHosts"));
    const auto hostsObj = hosts.toObject();
    for (auto it = hostsObj.begin(); it != hostsObj.end(); ++it)
        if (it.value().isString() && !it.value().toString().trimmed().isEmpty()) p.dnsHosts.insert(it.key(), it.value().toString());
    p.geoipUrl = string({"geoipUrl", "Geoipurl"}).value_or(QString());
    p.geositeUrl = string({"geositeUrl", "Geositeurl"}).value_or(QString());
    p.fakeDns = boolean({"fakeDns", "FakeDNS"}).value_or(false);
    // A named profile counts even with no rules (Happ allows those); anything else must say something.
    if (p.isEmpty() && !obj.contains(QLatin1String("Name")) && !obj.contains(QLatin1String("name"))) return std::nullopt;
    return p;
}

QString RoutingProfile::exportJson(const RoutingProfile &p)
{
    QJsonObject hosts;
    for (auto it = p.dnsHosts.cbegin(); it != p.dnsHosts.cend(); ++it) hosts.insert(it.key(), it.value());
    const QJsonObject o{
        {QStringLiteral("Name"), p.name},
        {QStringLiteral("GlobalProxy"), p.globalProxy ? QStringLiteral("true") : QStringLiteral("false")},
        {QStringLiteral("RemoteDNSType"), p.remoteDnsType},
        {QStringLiteral("RemoteDNSDomain"), p.remoteDnsDomain},
        {QStringLiteral("RemoteDNSIP"), p.remoteDnsIp},
        {QStringLiteral("DomesticDNSType"), p.domesticDnsType},
        {QStringLiteral("DomesticDNSDomain"), p.domesticDnsDomain},
        {QStringLiteral("DomesticDNSIP"), p.domesticDnsIp},
        {QStringLiteral("Geoipurl"), p.geoipUrl},
        {QStringLiteral("Geositeurl"), p.geositeUrl},
        {QStringLiteral("LastUpdated"), QString::number(QDateTime::currentSecsSinceEpoch())},
        {QStringLiteral("DnsHosts"), hosts},
        {QStringLiteral("DirectSites"), array(p.directDomains)},
        {QStringLiteral("DirectIp"), array(p.directIps)},
        {QStringLiteral("ProxySites"), array(p.proxyDomains)},
        {QStringLiteral("ProxyIp"), array(p.proxyIps)},
        {QStringLiteral("BlockSites"), array(p.blockDomains)},
        {QStringLiteral("BlockIp"), array(p.blockIps)},
        {QStringLiteral("DomainStrategy"), p.domainStrategy},
        {QStringLiteral("FakeDNS"), p.fakeDns ? QStringLiteral("true") : QStringLiteral("false")},
    };
    return QString::fromUtf8(QJsonDocument(o).toJson(QJsonDocument::Compact));
}

QString RoutingProfile::exportLink(const RoutingProfile &profile)
{
    return QStringLiteral("happ://routing/add/") + QString::fromLatin1(exportJson(profile).toUtf8().toBase64());
}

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
