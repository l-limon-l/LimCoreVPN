#include "data/Models.h"

#include <QJsonArray>
#include <QJsonDocument>

namespace limcore {

namespace {

QString str(const QJsonObject &o, const char *key) { return o.value(QLatin1String(key)).toString(); }

bool boolean(const QJsonObject &o, const char *key, bool fallback)
{
    const auto v = o.value(QLatin1String(key));
    return v.isBool() ? v.toBool() : fallback;
}

qint64 int64(const QJsonObject &o, const char *key)
{
    return static_cast<qint64>(o.value(QLatin1String(key)).toDouble(0));
}

int int32(const QJsonObject &o, const char *key, int fallback = 0)
{
    const auto v = o.value(QLatin1String(key));
    return v.isDouble() ? v.toInt() : fallback;
}

// Defaults are left out when written, as kotlinx.serialization does, so files stay small
// and match the Kotlin apps.
void put(QJsonObject &o, const char *key, const QString &value)
{
    if (!value.isEmpty()) o.insert(QLatin1String(key), value);
}
void put(QJsonObject &o, const char *key, bool value, bool fallback)
{
    if (value != fallback) o.insert(QLatin1String(key), value);
}
void put(QJsonObject &o, const char *key, qint64 value)
{
    if (value != 0) o.insert(QLatin1String(key), static_cast<double>(value));
}

QString autoConnectName(AutoConnectType t)
{
    switch (t) {
    case AutoConnectType::LastUsed: return QStringLiteral("LAST_USED");
    case AutoConnectType::LowestDelay: return QStringLiteral("LOWEST_DELAY");
    case AutoConnectType::Random: return QStringLiteral("RANDOM");
    }
    return {};
}

AutoConnectType autoConnectFromName(const QString &n)
{
    if (n == QLatin1String("LOWEST_DELAY")) return AutoConnectType::LowestDelay;
    if (n == QLatin1String("RANDOM")) return AutoConnectType::Random;
    return AutoConnectType::LastUsed;
}

}  // namespace

QString protocolName(Protocol p)
{
    switch (p) {
    case Protocol::Vless: return QStringLiteral("VLESS");
    case Protocol::Vmess: return QStringLiteral("VMESS");
    case Protocol::Trojan: return QStringLiteral("TROJAN");
    case Protocol::Shadowsocks: return QStringLiteral("SHADOWSOCKS");
    }
    return {};
}

QString protocolLabel(Protocol p)
{
    switch (p) {
    case Protocol::Vless: return QStringLiteral("VLESS");
    case Protocol::Vmess: return QStringLiteral("VMess");
    case Protocol::Trojan: return QStringLiteral("Trojan");
    case Protocol::Shadowsocks: return QStringLiteral("Shadowsocks");
    }
    return {};
}

std::optional<Protocol> protocolFromName(const QString &name)
{
    if (name == QLatin1String("VLESS")) return Protocol::Vless;
    if (name == QLatin1String("VMESS")) return Protocol::Vmess;
    if (name == QLatin1String("TROJAN")) return Protocol::Trojan;
    if (name == QLatin1String("SHADOWSOCKS")) return Protocol::Shadowsocks;
    return std::nullopt;
}

QString autoConnectTypeName(AutoConnectType t) { return autoConnectName(t); }
AutoConnectType autoConnectTypeFromName(const QString &name) { return autoConnectFromName(name); }

QString serverSortName(ServerSort s)
{
    switch (s) {
    case ServerSort::None: return QStringLiteral("NONE");
    case ServerSort::Ping: return QStringLiteral("PING");
    case ServerSort::Name: return QStringLiteral("NAME");
    }
    return {};
}

std::optional<ServerSort> serverSortFromName(const QString &name)
{
    if (name == QLatin1String("NONE")) return ServerSort::None;
    if (name == QLatin1String("PING")) return ServerSort::Ping;
    if (name == QLatin1String("NAME")) return ServerSort::Name;
    return std::nullopt;
}

QJsonObject Outbound::toJson() const
{
    QJsonObject o;
    o.insert(QStringLiteral("protocol"), protocolName(protocol));
    o.insert(QStringLiteral("address"), address);
    o.insert(QStringLiteral("port"), port);
    o.insert(QStringLiteral("credential"), credential);
    put(o, "encryption", encryption);
    put(o, "flow", flow);
    if (network != QLatin1String("tcp")) o.insert(QStringLiteral("network"), network);
    if (security != QLatin1String("none")) o.insert(QStringLiteral("security"), security);
    put(o, "sni", sni);
    put(o, "fingerprint", fingerprint);
    if (!alpn.isEmpty()) o.insert(QStringLiteral("alpn"), QJsonArray::fromStringList(alpn));
    put(o, "allowInsecure", allowInsecure, false);
    put(o, "pinnedPeerCertSha256", pinnedPeerCertSha256);
    put(o, "verifyPeerCertByName", verifyPeerCertByName);
    put(o, "publicKey", publicKey);
    put(o, "shortId", shortId);
    put(o, "spiderX", spiderX);
    put(o, "headerType", headerType);
    put(o, "host", host);
    put(o, "path", path);
    put(o, "serviceName", serviceName);
    put(o, "mode", mode);
    put(o, "authority", authority);
    put(o, "xhttpExtra", xhttpExtra);
    return o;
}

Outbound Outbound::fromJson(const QJsonObject &o)
{
    Outbound r;
    r.protocol = protocolFromName(str(o, "protocol")).value_or(Protocol::Vless);
    r.address = str(o, "address");
    r.port = int32(o, "port");
    r.credential = str(o, "credential");
    r.encryption = str(o, "encryption");
    r.flow = str(o, "flow");
    r.network = o.contains(QLatin1String("network")) ? str(o, "network") : QStringLiteral("tcp");
    r.security = o.contains(QLatin1String("security")) ? str(o, "security") : QStringLiteral("none");
    r.sni = str(o, "sni");
    r.fingerprint = str(o, "fingerprint");
    for (const auto &v : o.value(QLatin1String("alpn")).toArray()) r.alpn << v.toString();
    r.allowInsecure = boolean(o, "allowInsecure", false);
    r.pinnedPeerCertSha256 = str(o, "pinnedPeerCertSha256");
    r.verifyPeerCertByName = str(o, "verifyPeerCertByName");
    r.publicKey = str(o, "publicKey");
    r.shortId = str(o, "shortId");
    r.spiderX = str(o, "spiderX");
    r.headerType = str(o, "headerType");
    r.host = str(o, "host");
    r.path = str(o, "path");
    r.serviceName = str(o, "serviceName");
    r.mode = str(o, "mode");
    r.authority = str(o, "authority");
    r.xhttpExtra = str(o, "xhttpExtra");
    return r;
}

bool Profile::isBalancer() const
{
    // Skip parsing most profiles during failover. JSON keys can also contain Unicode escapes.
    if (!xrayJson.contains(QLatin1String("\"balancers\"")) && !xrayJson.contains(QLatin1String("\\u"))) return false;
    const auto config = QJsonDocument::fromJson(xrayJson.toUtf8()).object();
    const auto balancers = config.value(QStringLiteral("routing")).toObject().value(QStringLiteral("balancers")).toArray();
    for (const auto &entry : balancers)
        if (entry.isObject()) return true;
    return false;
}

QString Profile::summary() const
{
    QString t;
    if (outbound) {
        QStringList parts{protocolLabel(outbound->protocol).toUpper()};
        if (outbound->protocol != Protocol::Shadowsocks) parts << outbound->network.toUpper();
        if (!outbound->security.isEmpty() && outbound->security != QLatin1String("none")) parts << outbound->security.toUpper();
        t = parts.join(QStringLiteral(" / "));
    } else {
        t = QString(transport).replace(QStringLiteral(" · "), QStringLiteral(" / "));
    }
    if (!isJson()) return t;
    return t.isEmpty() ? QStringLiteral("JSON") : t + QStringLiteral(" | JSON");
}

QJsonObject Profile::toJson() const
{
    QJsonObject o;
    o.insert(QStringLiteral("id"), id);
    o.insert(QStringLiteral("name"), name);
    put(o, "subscriptionId", subscriptionId);
    if (outbound) o.insert(QStringLiteral("outbound"), outbound->toJson());
    put(o, "xrayJson", xrayJson);
    // Kotlin's defaults for these two come from the outbound; written when they differ.
    if (address != (outbound ? outbound->address : QString())) o.insert(QStringLiteral("address"), address);
    if (port != (outbound ? outbound->port : 0)) o.insert(QStringLiteral("port"), port);
    put(o, "description", description);
    put(o, "transport", transport);
    return o;
}

Profile Profile::fromJson(const QJsonObject &o)
{
    Profile p;
    p.id = str(o, "id");
    p.name = str(o, "name");
    p.subscriptionId = str(o, "subscriptionId");
    if (o.value(QLatin1String("outbound")).isObject()) p.outbound = Outbound::fromJson(o.value(QLatin1String("outbound")).toObject());
    p.xrayJson = str(o, "xrayJson");
    p.address = o.contains(QLatin1String("address")) ? str(o, "address") : (p.outbound ? p.outbound->address : QString());
    p.port = o.contains(QLatin1String("port")) ? int32(o, "port") : (p.outbound ? p.outbound->port : 0);
    p.description = str(o, "description");
    p.transport = str(o, "transport");
    return p;
}

QJsonObject Subscription::toJson() const
{
    QJsonObject o;
    o.insert(QStringLiteral("id"), id);
    o.insert(QStringLiteral("url"), url);
    o.insert(QStringLiteral("name"), name);
    put(o, "updatedAt", updatedAt);
    put(o, "upload", upload);
    put(o, "download", download);
    put(o, "total", total);
    put(o, "expire", expire);
    put(o, "updateIntervalHours", qint64(updateIntervalHours));
    put(o, "supportUrl", supportUrl);
    put(o, "webPageUrl", webPageUrl);
    put(o, "announce", announce);
    put(o, "pingOnOpen", pingOnOpen, false);
    put(o, "pingResult", pingResult);
    put(o, "pingColor", pingColor);
    put(o, "customName", customName);
    put(o, "pinned", pinned, false);
    put(o, "hideSettings", hideSettings, false);
    put(o, "encrypted", encrypted, false);
    if (hideSettingsByUser) o.insert(QStringLiteral("hideSettingsByUser"), *hideSettingsByUser);
    if (encryptedByUser) o.insert(QStringLiteral("encryptedByUser"), *encryptedByUser);
    put(o, "allowInsecure", allowInsecure, false);
    put(o, "hwidInCookie", hwidInCookie, false);
    if (sendHwid) o.insert(QStringLiteral("sendHwid"), *sendHwid);
    put(o, "autoUpdate", autoUpdate, true);
    put(o, "autoUpdateHours", qint64(autoUpdateHours));
    put(o, "updateOnOpen", updateOnOpen, false);
    if (sort) o.insert(QStringLiteral("sort"), serverSortName(*sort));
    if (requestTimeoutSeconds) o.insert(QStringLiteral("requestTimeoutSeconds"), *requestTimeoutSeconds);
    put(o, "routingEnabled", routingEnabled, true);
    put(o, "routingProfileId", routingProfileId);
    put(o, "hwidRequired", hwidRequired, false);
    put(o, "autoConnect", autoConnect, false);
    if (autoConnectType != AutoConnectType::LastUsed) o.insert(QStringLiteral("autoConnectType"), autoConnectName(autoConnectType));
    put(o, "expireNotify", expireNotify, false);
    put(o, "expireBanner", expireBanner, false);
    put(o, "renewUrl", renewUrl);
    if (info) {
        QJsonObject i{{QStringLiteral("text"), info->text}};
        if (info->color != QLatin1String("blue")) i.insert(QStringLiteral("color"), info->color);
        put(i, "buttonText", info->buttonText);
        put(i, "buttonUrl", info->buttonUrl);
        o.insert(QStringLiteral("info"), i);
    }
    put(o, "fallbackUrl", fallbackUrl);
    put(o, "userAgent", userAgent);
    put(o, "userAgentByProvider", userAgentByProvider, false);
    if (autoSwitch) o.insert(QStringLiteral("autoSwitch"), *autoSwitch);
    if (notifyUpdates) o.insert(QStringLiteral("notifyUpdates"), *notifyUpdates);
    put(o, "deviceHwid", deviceHwid);
    put(o, "deviceOs", deviceOs);
    put(o, "deviceOsVersion", deviceOsVersion);
    put(o, "deviceModel", deviceModel);
    return o;
}

Subscription Subscription::fromJson(const QJsonObject &o)
{
    Subscription s;
    s.id = str(o, "id");
    s.url = str(o, "url");
    s.name = str(o, "name");
    s.updatedAt = int64(o, "updatedAt");
    s.upload = int64(o, "upload");
    s.download = int64(o, "download");
    s.total = int64(o, "total");
    s.expire = int64(o, "expire");
    s.updateIntervalHours = int32(o, "updateIntervalHours");
    s.supportUrl = str(o, "supportUrl");
    s.webPageUrl = str(o, "webPageUrl");
    s.announce = str(o, "announce");
    s.pingOnOpen = boolean(o, "pingOnOpen", false);
    s.pingResult = str(o, "pingResult");
    s.pingColor = str(o, "pingColor");
    s.customName = str(o, "customName");
    s.pinned = boolean(o, "pinned", false);
    s.hideSettings = boolean(o, "hideSettings", false);
    s.encrypted = boolean(o, "encrypted", false);
    if (o.value(QLatin1String("hideSettingsByUser")).isBool()) s.hideSettingsByUser = o.value(QLatin1String("hideSettingsByUser")).toBool();
    if (o.value(QLatin1String("encryptedByUser")).isBool()) s.encryptedByUser = o.value(QLatin1String("encryptedByUser")).toBool();
    s.allowInsecure = boolean(o, "allowInsecure", false);
    s.hwidInCookie = boolean(o, "hwidInCookie", false);
    if (o.value(QLatin1String("sendHwid")).isBool()) s.sendHwid = o.value(QLatin1String("sendHwid")).toBool();
    s.autoUpdate = boolean(o, "autoUpdate", true);
    s.autoUpdateHours = int32(o, "autoUpdateHours");
    s.updateOnOpen = boolean(o, "updateOnOpen", false);
    s.sort = serverSortFromName(str(o, "sort"));
    if (o.value(QLatin1String("requestTimeoutSeconds")).isDouble()) s.requestTimeoutSeconds = int32(o, "requestTimeoutSeconds");
    s.routingEnabled = boolean(o, "routingEnabled", true);
    s.routingProfileId = str(o, "routingProfileId");
    s.hwidRequired = boolean(o, "hwidRequired", false);
    s.autoConnect = boolean(o, "autoConnect", false);
    s.autoConnectType = autoConnectFromName(str(o, "autoConnectType"));
    s.expireNotify = boolean(o, "expireNotify", false);
    s.expireBanner = boolean(o, "expireBanner", false);
    s.renewUrl = str(o, "renewUrl");
    if (o.value(QLatin1String("info")).isObject()) {
        const auto i = o.value(QLatin1String("info")).toObject();
        SubscriptionInfo info;
        info.text = str(i, "text");
        if (i.contains(QLatin1String("color"))) info.color = str(i, "color");
        info.buttonText = str(i, "buttonText");
        info.buttonUrl = str(i, "buttonUrl");
        s.info = info;
    }
    s.fallbackUrl = str(o, "fallbackUrl");
    s.userAgent = str(o, "userAgent");
    s.userAgentByProvider = boolean(o, "userAgentByProvider", false);
    if (o.value(QStringLiteral("autoSwitch")).isBool()) s.autoSwitch = o.value(QStringLiteral("autoSwitch")).toBool();
    if (o.contains(QLatin1String("notifyUpdates"))) s.notifyUpdates = o.value(QLatin1String("notifyUpdates")).toBool();
    s.deviceHwid = str(o, "deviceHwid");
    s.deviceOs = str(o, "deviceOs");
    s.deviceOsVersion = str(o, "deviceOsVersion");
    s.deviceModel = str(o, "deviceModel");
    return s;
}

QJsonObject StoredData::toJson() const
{
    QJsonObject o;
    QJsonArray subs, profs;
    for (const auto &s : subscriptions) subs.append(s.toJson());
    for (const auto &p : profiles) profs.append(p.toJson());
    if (!subs.isEmpty()) o.insert(QStringLiteral("subscriptions"), subs);
    if (!profs.isEmpty()) o.insert(QStringLiteral("profiles"), profs);
    put(o, "selectedProfileId", selectedProfileId);
    return o;
}

StoredData StoredData::fromJson(const QJsonObject &o)
{
    StoredData d;
    for (const auto &v : o.value(QLatin1String("subscriptions")).toArray()) d.subscriptions << Subscription::fromJson(v.toObject());
    for (const auto &v : o.value(QLatin1String("profiles")).toArray()) d.profiles << Profile::fromJson(v.toObject());
    d.selectedProfileId = str(o, "selectedProfileId");
    return d;
}

const Profile *StoredData::profile(const QString &id) const
{
    for (const auto &p : profiles)
        if (p.id == id) return &p;
    return nullptr;
}

}  // namespace limcore
