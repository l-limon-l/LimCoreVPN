#include "parser/ManualLinks.h"

#include "parser/AmneziaVpn.h"
#include "parser/ShareUrl.h"
#include "parser/WireGuard.h"

#include <QJsonArray>
#include <QStringList>

namespace limcore::ManualLinks {

namespace {

QString schemeOf(const QString &line) { return line.contains(QLatin1String("://")) ? before(line, QStringLiteral("://")).toLower() : QString(); }

bool isHysteria(const QString &scheme) { return scheme == QLatin1String("hysteria2") || scheme == QLatin1String("hy2"); }
bool isSocks(const QString &scheme) { return scheme == QLatin1String("socks") || scheme == QLatin1String("socks5"); }
bool isWireGuard(const QString &scheme) { return scheme == QLatin1String("wireguard") || scheme == QLatin1String("wg"); }
bool isAmnezia(const QString &scheme) { return scheme == QLatin1String("amneziawg") || scheme == QLatin1String("awg"); }

/** The parts of scheme://[userinfo@]host:port[/][?query][#name]; ports are left as text. */
struct Parts {
    bool hasUserInfo = false;
    QString userInfo, host, ports, name;
    QMap<QString, QString> query;
};

Parts split(const QString &link)
{
    Parts p;
    QString rest = after(link, QStringLiteral("://"));
    p.name = ShareUrl::decode(after(rest, QStringLiteral("#")));
    rest = before(rest, QStringLiteral("#"));
    for (const QString &pair : after(rest, QStringLiteral("?")).split(QLatin1Char('&'), Qt::SkipEmptyParts))
        p.query.insert(ShareUrl::decode(before(pair, QStringLiteral("="))).toLower(), ShareUrl::decode(after(pair, QStringLiteral("="))));
    rest = before(rest, QStringLiteral("?"));
    while (rest.endsWith(QLatin1Char('/'))) rest.chop(1);
    const int at = rest.lastIndexOf(QLatin1Char('@'));
    p.hasUserInfo = at >= 0;
    if (at >= 0) p.userInfo = rest.left(at);
    const QString hostPort = rest.mid(at + 1);
    if (hostPort.startsWith(QLatin1Char('['))) {
        p.host = before(hostPort.mid(1), QStringLiteral("]"));
        p.ports = after(hostPort, QStringLiteral("]"));
        if (p.ports.startsWith(QLatin1Char(':'))) p.ports.remove(0, 1);
    } else if (hostPort.count(QLatin1Char(':')) == 1) {
        p.host = before(hostPort, QStringLiteral(":"));
        p.ports = after(hostPort, QStringLiteral(":"));
    } else {
        p.host = hostPort;
    }
    return p;
}

int portNumber(const QString &text)
{
    bool ok = false;
    const int port = text.trimmed().toInt(&ok);
    return ok && port >= 1 && port <= 65535 ? port : 0;
}

QString orElse(const QString &value, const QString &fallback) { return value.isEmpty() ? fallback : value; }

QString param(const Parts &p, std::initializer_list<const char *> names)
{
    for (const char *name : names) {
        const QString v = p.query.value(QLatin1String(name)).trimmed();
        if (!v.isEmpty()) return v;
    }
    return {};
}

QJsonArray list(const QString &text)
{
    QJsonArray result;
    for (const QString &part : QString(text).replace(QLatin1Char('\n'), QLatin1Char(',')).split(QLatin1Char(',')))
        if (!part.trimmed().isEmpty()) result << part.trimmed();
    return result;
}

/** One proxy outbound plus direct and block, as ManualServer.toConfig writes it. */
QJsonObject config(const QString &name, const QJsonObject &outbound)
{
    QJsonObject proxy = outbound;
    proxy.insert(QStringLiteral("tag"), QStringLiteral("proxy"));
    return QJsonObject{
        {QStringLiteral("remarks"), name},
        {QStringLiteral("outbounds"), QJsonArray{
            proxy,
            QJsonObject{{QStringLiteral("tag"), QStringLiteral("direct")}, {QStringLiteral("protocol"), QStringLiteral("freedom")}},
            QJsonObject{{QStringLiteral("tag"), QStringLiteral("block")}, {QStringLiteral("protocol"), QStringLiteral("blackhole")}},
        }},
    };
}

/** hysteria2://auth@host:port[,ports]/?sni=…&insecure=1&obfs=salamander&obfs-password=…&pinSHA256=…&mport=…#name */
std::optional<QJsonObject> hysteria(const QString &link)
{
    const Parts p = split(link);
    if (p.host.trimmed().isEmpty()) return std::nullopt;
    // "443,20000-30000": several ports (or ranges) are Hysteria's port hopping; the first one is dialled.
    QString first = p.ports.split(QLatin1Char(',')).first().split(QLatin1Char('-')).first().trimmed();
    const int port = portNumber(orElse(first, QStringLiteral("443")));
    if (!port) return std::nullopt;
    const QString obfs = p.query.value(QStringLiteral("obfs"));
    if (!obfs.isEmpty() && obfs != QLatin1String("salamander")) return std::nullopt;
    const QString auth = ShareUrl::decode(p.userInfo).trimmed();
    if (auth.isEmpty()) return std::nullopt;
    QString hop = p.query.value(QStringLiteral("mport")).trimmed();
    if (hop.isEmpty() && (p.ports.contains(QLatin1Char(',')) || p.ports.contains(QLatin1Char('-')))) hop = p.ports;
    QString interval = p.query.value(QStringLiteral("hop-interval")).trimmed();
    if (interval.endsWith(QLatin1Char('s'))) interval.chop(1);

    QJsonObject tls;
    const QString sni = orElse(p.query.value(QStringLiteral("sni")), p.query.value(QStringLiteral("peer")));
    if (!sni.isEmpty()) tls.insert(QStringLiteral("serverName"), sni);
    if (!p.query.value(QStringLiteral("fp")).isEmpty()) tls.insert(QStringLiteral("fingerprint"), p.query.value(QStringLiteral("fp")));
    const QJsonArray alpn = list(p.query.value(QStringLiteral("alpn")));
    tls.insert(QStringLiteral("alpn"), alpn.isEmpty() ? QJsonArray{QStringLiteral("h3")} : alpn);
    if (p.query.value(QStringLiteral("insecure")) == QLatin1String("1") || p.query.value(QStringLiteral("allowinsecure")) == QLatin1String("1"))
        tls.insert(QStringLiteral("allowInsecure"), true);
    const QString pin = p.query.value(QStringLiteral("pinsha256")).remove(QLatin1Char(':')).toLower();
    if (!pin.isEmpty()) tls.insert(QStringLiteral("pinnedPeerCertSha256"), pin);

    QJsonObject stream{
        {QStringLiteral("network"), QStringLiteral("hysteria")},
        {QStringLiteral("security"), QStringLiteral("tls")},
        {QStringLiteral("tlsSettings"), tls},
        {QStringLiteral("hysteriaSettings"), QJsonObject{{QStringLiteral("version"), 2}, {QStringLiteral("auth"), auth}}},
    };
    // Obfuscation and port hopping are Xray UDP masks.
    QJsonArray masks;
    const QString obfsPassword = p.query.value(QStringLiteral("obfs-password")).trimmed();
    if (obfs == QLatin1String("salamander") && !obfsPassword.isEmpty())
        masks << QJsonObject{{QStringLiteral("type"), QStringLiteral("salamander")},
                             {QStringLiteral("settings"), QJsonObject{{QStringLiteral("password"), obfsPassword}}}};
    if (!hop.isEmpty())
        masks << QJsonObject{{QStringLiteral("type"), QStringLiteral("udphop")},
                             {QStringLiteral("settings"), QJsonObject{
                                 {QStringLiteral("mode"), QStringLiteral("intervalRemote")},
                                 {QStringLiteral("remotePorts"), QString(hop).remove(QLatin1Char(' '))},
                                 {QStringLiteral("interval"), orElse(interval, QStringLiteral("30"))},
                             }}};
    if (!masks.isEmpty()) stream.insert(QStringLiteral("finalmask"), QJsonObject{{QStringLiteral("udp"), masks}});

    const QJsonObject outbound{
        {QStringLiteral("protocol"), QStringLiteral("hysteria")},
        {QStringLiteral("settings"), QJsonObject{{QStringLiteral("version"), 2}, {QStringLiteral("address"), p.host}, {QStringLiteral("port"), port}}},
        {QStringLiteral("streamSettings"), stream},
    };
    return config(orElse(p.name.trimmed(), p.host + QLatin1Char(':') + QString::number(port)), outbound);
}

/**
 * socks://user:pass@host:port#name, the user info plain, percent-encoded or base64 (v2rayN), and
 * v2rayN's older socks://base64(user:pass@host:port)#name.
 */
std::optional<QJsonObject> socks(const QString &link)
{
    QString normalized = link;
    const QString body = after(link, QStringLiteral("://"));
    const QString main = before(body, QStringLiteral("#"));
    if (!main.contains(QLatin1Char('@')) && !before(main, QStringLiteral("?")).contains(QLatin1Char(':'))) {
        const auto decoded = decodeBase64(main);
        if (!decoded) return std::nullopt;
        const QString name = after(body, QStringLiteral("#"));
        normalized = QStringLiteral("socks://") + *decoded + (name.isEmpty() ? QString() : QLatin1Char('#') + name);
    }
    const Parts p = split(normalized);
    const int port = portNumber(p.ports);
    if (p.host.trimmed().isEmpty() || !port) return std::nullopt;
    QString credentials;
    if (p.hasUserInfo) {
        credentials = ShareUrl::decode(p.userInfo);
        if (!credentials.contains(QLatin1Char(':')))
            if (const auto decoded = decodeBase64(p.userInfo); decoded && decoded->contains(QLatin1Char(':'))) credentials = *decoded;
    }
    QJsonObject server{{QStringLiteral("address"), p.host}, {QStringLiteral("port"), port}};
    const QString user = before(credentials, QStringLiteral(":")).trimmed();
    if (!user.isEmpty())
        server.insert(QStringLiteral("users"), QJsonArray{QJsonObject{
            {QStringLiteral("user"), user}, {QStringLiteral("pass"), after(credentials, QStringLiteral(":")).trimmed()}}});
    const QJsonObject outbound{
        {QStringLiteral("protocol"), QStringLiteral("socks")},
        {QStringLiteral("settings"), QJsonObject{{QStringLiteral("servers"), QJsonArray{server}}}},
        {QStringLiteral("streamSettings"), QJsonObject{{QStringLiteral("network"), QStringLiteral("tcp")}, {QStringLiteral("security"), QStringLiteral("none")}}},
    };
    return config(orElse(p.name.trimmed(), p.host + QLatin1Char(':') + QString::number(port)), outbound);
}

/** The same settings as manual entry, preserving each [Peer] from a .conf file. */
std::optional<QJsonObject> wireGuardConfig(const WireGuard &profile, const QString &name)
{
    QJsonObject settings;
    if (profile.settings(settings) != ManualServer::Problem::None) return std::nullopt;
    const QJsonObject outbound{{QStringLiteral("protocol"), QStringLiteral("wireguard")}, {QStringLiteral("settings"), settings}};
    return config(orElse(name.trimmed(), profile.peers.first().endpoint), outbound);
}

/** AWG uses WireGuard's share link layout, plus the [Interface] parameters in the query. */
std::optional<QJsonObject> wireGuard(const QString &link, bool amnezia)
{
    const Parts p = split(link);
    const int port = portNumber(p.ports);
    if (p.host.trimmed().isEmpty() || !port) return std::nullopt;
    WireGuard profile;
    profile.requireAmnezia = amnezia;
    profile.strictKeys = false; // Preserve legacy WG links; AWG keys are always checked.
    profile.secretKey = orElse(ShareUrl::decode(p.userInfo).trimmed(), param(p, {"privatekey", "private_key", "secretkey"}));
    profile.address = orElse(param(p, {"address", "ip", "local_address", "localaddress"}), QStringLiteral("10.0.0.2/32"));
    profile.mtu = orElse(param(p, {"mtu"}), QStringLiteral("1420"));
    profile.dns = param(p, {"dns"});
    profile.reserved = param(p, {"reserved"});
    profile.readQuery(p.query);
    profile.peers.append(WireGuard::Peer{
        WireGuard::endpoint(p.host, port),
        param(p, {"publickey", "public_key", "peer_public_key", "peerpublickey", "pbk"}),
        param(p, {"presharedkey", "pre_shared_key", "psk"}),
        orElse(param(p, {"allowedips", "allowed_ips"}), QStringLiteral("0.0.0.0/0, ::/0")),
        param(p, {"persistentkeepalive", "persistent_keepalive", "persistent_keep_alive", "keepalive", "keep_alive"}),
    });
    return wireGuardConfig(profile, p.name);
}

}  // namespace

std::optional<QJsonObject> parseWireGuardConfig(const QString &text, const QMap<QString, QString> &ifaceDefaults,
                                               const QMap<QString, QString> &peerDefaults)
{
    const auto profile = WireGuard::fromConf(text, ifaceDefaults, peerDefaults);
    if (!profile) return std::nullopt;
    return wireGuardConfig(*profile, {});
}

bool isLink(const QString &line)
{
    const QString scheme = schemeOf(line.trimmed());
    return isHysteria(scheme) || isSocks(scheme) || isWireGuard(scheme) || isAmnezia(scheme) || scheme == QLatin1String("vpn");
}

std::optional<QJsonObject> parse(const QString &link)
{
    const QString text = link.trimmed();
    const QString scheme = schemeOf(text);
    if (isHysteria(scheme)) return hysteria(text);
    if (isSocks(scheme)) return socks(text);
    if (isWireGuard(scheme) || isAmnezia(scheme)) return wireGuard(text, isAmnezia(scheme));
    if (scheme == QLatin1String("vpn")) return AmneziaVpn::parse(text);
    return std::nullopt;
}

}  // namespace limcore::ManualLinks
