#include "xray/ManualServer.h"

#include "core/Lang.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <optional>

namespace limcore {

const QStringList ManualServer::Protocols{QStringLiteral("vless"),  QStringLiteral("vmess"),     QStringLiteral("trojan"),   QStringLiteral("shadowsocks"),
                                          QStringLiteral("socks"),  QStringLiteral("wireguard"), QStringLiteral("hysteria"), QStringLiteral("custom")};
const QStringList ManualServer::Flows{QString(), QStringLiteral("xtls-rprx-vision"), QStringLiteral("xtls-rprx-vision-udp443")};
const QStringList ManualServer::VmessSecurity{QStringLiteral("auto"), QStringLiteral("aes-128-gcm"), QStringLiteral("chacha20-poly1305"), QStringLiteral("none"),
                                              QStringLiteral("zero")};
const QStringList ManualServer::SsMethods{QStringLiteral("2022-blake3-aes-128-gcm"), QStringLiteral("2022-blake3-aes-256-gcm"),
                                          QStringLiteral("2022-blake3-chacha20-poly1305"), QStringLiteral("aes-128-gcm"),
                                          QStringLiteral("aes-256-gcm"), QStringLiteral("chacha20-ietf-poly1305"),
                                          QStringLiteral("xchacha20-ietf-poly1305"), QStringLiteral("none")};
const QStringList ManualServer::Networks{QStringLiteral("tcp"), QStringLiteral("kcp"), QStringLiteral("ws"), QStringLiteral("httpupgrade"), QStringLiteral("xhttp"),
                                         QStringLiteral("grpc")};
const QStringList ManualServer::HeaderTypes{QStringLiteral("none"), QStringLiteral("http")};
const QStringList ManualServer::KcpHeaderTypes{QStringLiteral("none"), QStringLiteral("dns"),    QStringLiteral("dtls"),     QStringLiteral("srtp"),
                                               QStringLiteral("utp"),  QStringLiteral("wechat"), QStringLiteral("wireguard")};
const QStringList ManualServer::XhttpModes{QStringLiteral("auto"), QStringLiteral("packet-up"), QStringLiteral("stream-up"), QStringLiteral("stream-one")};
const QStringList ManualServer::Securities{QStringLiteral("none"), QStringLiteral("tls"), QStringLiteral("reality")};
const QStringList ManualServer::Fingerprints{QString(), QStringLiteral("chrome"), QStringLiteral("firefox"), QStringLiteral("safari"), QStringLiteral("ios"),
                                             QStringLiteral("android"), QStringLiteral("edge"), QStringLiteral("360"), QStringLiteral("qq"),
                                             QStringLiteral("random"), QStringLiteral("randomized")};
const QStringList ManualServer::Alpns{QString(), QStringLiteral("h3"), QStringLiteral("h2"), QStringLiteral("http/1.1"), QStringLiteral("h3,h2,http/1.1"),
                                      QStringLiteral("h3,h2"), QStringLiteral("h2,http/1.1")};

namespace {

struct Invalid {
    ManualServer::Problem problem;
};

[[noreturn]] void fail(ManualServer::Problem p) { throw Invalid{p}; }

QStringList list(const QString &text)
{
    QStringList r;
    QString t = text;
    t.replace(QLatin1Char('\n'), QLatin1Char(','));
    for (const QString &part : t.split(QLatin1Char(',')))
        if (!part.trimmed().isEmpty()) r << part.trimmed();
    return r;
}

QString required(const QString &value)
{
    if (value.trimmed().isEmpty()) fail(ManualServer::Problem::Secret);
    return value.trimmed();
}

std::optional<int> number(const QString &value)
{
    if (value.trimmed().isEmpty()) return std::nullopt;
    bool ok = false;
    const int n = value.trimmed().toInt(&ok);
    if (!ok) fail(ManualServer::Problem::Number);
    return n;
}

QJsonObject jsonObject(const QString &text)
{
    QJsonParseError error;
    const QJsonDocument doc = QJsonDocument::fromJson(text.toUtf8(), &error);
    if (error.error != QJsonParseError::NoError || !doc.isObject()) fail(ManualServer::Problem::Json);
    return doc.object();
}

QString orDefault(const QString &value, const QString &fallback) { return value.trimmed().isEmpty() ? fallback : value.trimmed(); }

}  // namespace

bool ManualServer::hasTransport() const
{
    return protocol == QLatin1String("vless") || protocol == QLatin1String("vmess") || protocol == QLatin1String("trojan")
        || protocol == QLatin1String("shadowsocks") || protocol == QLatin1String("socks");
}

bool ManualServer::hasSecurity() const { return hasTransport() || protocol == QLatin1String("hysteria"); }

QString ManualServer::label(const QString &protocol)
{
    static const QHash<QString, QString> labels{{QStringLiteral("vless"), QStringLiteral("VLESS")},          {QStringLiteral("vmess"), QStringLiteral("VMess")},
                                                {QStringLiteral("trojan"), QStringLiteral("Trojan")},        {QStringLiteral("shadowsocks"), QStringLiteral("Shadowsocks")},
                                                {QStringLiteral("socks"), QStringLiteral("Socks")},          {QStringLiteral("wireguard"), QStringLiteral("WireGuard")},
                                                {QStringLiteral("hysteria"), QStringLiteral("Hysteria2")}};
    return labels.value(protocol, QStringLiteral("Custom"));
}

QString ManualServer::problemText(Problem problem)
{
    switch (problem) {
    case Problem::Address: return Lang::t(QStringLiteral("Укажите адрес сервера"), QStringLiteral("Enter the server's address"));
    case Problem::Port: return Lang::t(QStringLiteral("Порт — число от 1 до 65535"), QStringLiteral("The port is a number from 1 to 65535"));
    case Problem::Secret: return Lang::t(QStringLiteral("Заполните обязательное поле (UUID, пароль или ключ)"), QStringLiteral("Fill in the required field (UUID, password or key)"));
    case Problem::Keys: return Lang::t(QStringLiteral("Укажите секретный ключ и публичный ключ пира WireGuard"), QStringLiteral("Enter the WireGuard secret key and the peer's public key"));
    case Problem::Number: return Lang::t(QStringLiteral("В числовом поле не число"), QStringLiteral("A number field holds something else"));
    case Problem::Json: return Lang::t(QStringLiteral("Неверный JSON"), QStringLiteral("Invalid JSON"));
    case Problem::None: break;
    }
    return {};
}

ManualServer ManualServer::fromMap(const QVariantMap &m)
{
    ManualServer s;
    auto text = [&m](const char *key, QString &field) {
        if (m.contains(QLatin1String(key))) field = m.value(QLatin1String(key)).toString();
    };
    auto flag = [&m](const char *key, bool &field) {
        if (m.contains(QLatin1String(key))) field = m.value(QLatin1String(key)).toBool();
    };
    text("protocol", s.protocol); text("name", s.name); text("address", s.address); text("port", s.port); text("secret", s.secret);
    text("flow", s.flow); text("encryption", s.encryption); text("user", s.user); flag("uot", s.uot);
    text("secretKey", s.secretKey); text("localAddress", s.localAddress); text("peerPublicKey", s.peerPublicKey); text("preSharedKey", s.preSharedKey);
    text("reserved", s.reserved); text("wgMtu", s.wgMtu); text("allowedIps", s.allowedIps);
    text("obfsPassword", s.obfsPassword); text("hopPorts", s.hopPorts); text("hopInterval", s.hopInterval); text("udpIdleTimeout", s.udpIdleTimeout);
    text("network", s.network); text("headerType", s.headerType); text("host", s.host); text("path", s.path); text("xhttpMode", s.xhttpMode);
    text("xhttpExtra", s.xhttpExtra); text("serviceName", s.serviceName); text("authority", s.authority); flag("multiMode", s.multiMode);
    text("kcpMtu", s.kcpMtu); text("kcpTti", s.kcpTti); text("kcpCwndMultiplier", s.kcpCwndMultiplier); text("kcpMaxSendingWindow", s.kcpMaxSendingWindow);
    text("finalMask", s.finalMask); text("security", s.security); text("sni", s.sni); text("fingerprint", s.fingerprint); text("alpn", s.alpn);
    flag("allowInsecure", s.allowInsecure); text("pinnedPeerCertSha256", s.pinnedPeerCertSha256); text("verifyPeerCertByName", s.verifyPeerCertByName);
    text("echConfigList", s.echConfigList); text("publicKey", s.publicKey); text("shortId", s.shortId); text("spiderX", s.spiderX);
    text("mldsa65Verify", s.mldsa65Verify); text("customJson", s.customJson);
    return s;
}

namespace {

QJsonObject withUdpMasks(const std::optional<QJsonObject> &typed, const QJsonArray &first)
{
    QJsonObject result = typed.value_or(QJsonObject());
    QJsonArray udp = first;
    for (const auto &v : result.value(QStringLiteral("udp")).toArray()) udp << v;
    result.insert(QStringLiteral("udp"), udp);
    return result;
}

}  // namespace

QString ManualServer::toConfig(Problem *problem) const
{
    if (problem) *problem = Problem::None;
    try {
        if (protocol == QLatin1String("custom")) {
            const QJsonObject root = jsonObject(customJson);
            if (root.contains(QStringLiteral("outbounds"))) return QString::fromUtf8(QJsonDocument(root).toJson(QJsonDocument::Compact));
            QJsonObject outbound = root;
            if (!outbound.contains(QStringLiteral("tag"))) outbound.insert(QStringLiteral("tag"), QStringLiteral("proxy"));
            const QJsonObject config{
                {QStringLiteral("remarks"), orDefault(name, QStringLiteral("Custom"))},
                {QStringLiteral("outbounds"), QJsonArray{outbound, QJsonObject{{QStringLiteral("tag"), QStringLiteral("direct")}, {QStringLiteral("protocol"), QStringLiteral("freedom")}}}},
            };
            return QString::fromUtf8(QJsonDocument(config).toJson(QJsonDocument::Compact));
        }
        const QString addr = address.trimmed();
        if (addr.isEmpty()) fail(Problem::Address);
        bool ok = false;
        const int portNumber = port.trimmed().toInt(&ok);
        if (!ok || portNumber < 1 || portNumber > 65535) fail(Problem::Port);

        QJsonObject settings;
        if (protocol == QLatin1String("vless")) {
            QJsonObject user{{QStringLiteral("id"), required(secret)}, {QStringLiteral("encryption"), orDefault(encryption, QStringLiteral("none"))}};
            if (!flow.trimmed().isEmpty()) user.insert(QStringLiteral("flow"), flow.trimmed());
            settings.insert(QStringLiteral("vnext"), QJsonArray{QJsonObject{{QStringLiteral("address"), addr}, {QStringLiteral("port"), portNumber}, {QStringLiteral("users"), QJsonArray{user}}}});
        } else if (protocol == QLatin1String("vmess")) {
            const QJsonObject user{{QStringLiteral("id"), required(secret)}, {QStringLiteral("security"), orDefault(encryption, QStringLiteral("auto"))}};
            settings.insert(QStringLiteral("vnext"), QJsonArray{QJsonObject{{QStringLiteral("address"), addr}, {QStringLiteral("port"), portNumber}, {QStringLiteral("users"), QJsonArray{user}}}});
        } else if (protocol == QLatin1String("trojan")) {
            settings.insert(QStringLiteral("servers"), QJsonArray{QJsonObject{{QStringLiteral("address"), addr}, {QStringLiteral("port"), portNumber}, {QStringLiteral("password"), required(secret)}}});
        } else if (protocol == QLatin1String("shadowsocks")) {
            QJsonObject server{{QStringLiteral("address"), addr}, {QStringLiteral("port"), portNumber}, {QStringLiteral("method"), orDefault(encryption, SsMethods.first())},
                               {QStringLiteral("password"), required(secret)}};
            if (uot) server.insert(QStringLiteral("uot"), true);
            settings.insert(QStringLiteral("servers"), QJsonArray{server});
        } else if (protocol == QLatin1String("socks")) {
            QJsonObject server{{QStringLiteral("address"), addr}, {QStringLiteral("port"), portNumber}};
            if (!user.trimmed().isEmpty())
                server.insert(QStringLiteral("users"), QJsonArray{QJsonObject{{QStringLiteral("user"), user.trimmed()}, {QStringLiteral("pass"), secret.trimmed()}}});
            settings.insert(QStringLiteral("servers"), QJsonArray{server});
        } else if (protocol == QLatin1String("wireguard")) {
            if (secretKey.trimmed().isEmpty() || peerPublicKey.trimmed().isEmpty()) fail(Problem::Keys);
            settings.insert(QStringLiteral("secretKey"), secretKey.trimmed());
            settings.insert(QStringLiteral("address"), QJsonArray::fromStringList(list(localAddress)));
            QJsonObject peer{{QStringLiteral("publicKey"), peerPublicKey.trimmed()}};
            if (!preSharedKey.trimmed().isEmpty()) peer.insert(QStringLiteral("preSharedKey"), preSharedKey.trimmed());
            // An IPv6 endpoint needs brackets around the address.
            peer.insert(QStringLiteral("endpoint"), addr.contains(QLatin1Char(':')) && !addr.startsWith(QLatin1Char('['))
                                                        ? QStringLiteral("[%1]:%2").arg(addr).arg(portNumber)
                                                        : QStringLiteral("%1:%2").arg(addr).arg(portNumber));
            peer.insert(QStringLiteral("allowedIPs"), QJsonArray::fromStringList(list(allowedIps)));
            settings.insert(QStringLiteral("peers"), QJsonArray{peer});
            if (const auto mtu = number(wgMtu)) settings.insert(QStringLiteral("mtu"), *mtu);
            if (!reserved.trimmed().isEmpty()) {
                QJsonArray bytes;
                for (const QString &b : list(reserved)) {
                    bool okByte = false;
                    const int n = b.toInt(&okByte);
                    if (!okByte || n < 0 || n > 255) fail(Problem::Number);
                    bytes << n;
                }
                settings.insert(QStringLiteral("reserved"), bytes);
            }
        } else if (protocol == QLatin1String("hysteria")) {
            settings.insert(QStringLiteral("version"), 2);
            settings.insert(QStringLiteral("address"), addr);
            settings.insert(QStringLiteral("port"), portNumber);
        }
        QJsonObject outbound{{QStringLiteral("tag"), QStringLiteral("proxy")}, {QStringLiteral("protocol"), protocol}, {QStringLiteral("settings"), settings}};

        if (protocol != QLatin1String("wireguard")) {
            const bool hysteria = protocol == QLatin1String("hysteria");
            const QString net = hysteria ? QStringLiteral("hysteria") : network;
            const QString sec = hysteria ? QStringLiteral("tls") : security;
            QJsonObject stream{{QStringLiteral("network"), net}, {QStringLiteral("security"), sec}};
            if (sec == QLatin1String("tls")) {
                QJsonObject tls;
                if (!sni.trimmed().isEmpty()) tls.insert(QStringLiteral("serverName"), sni.trimmed());
                if (!fingerprint.trimmed().isEmpty()) tls.insert(QStringLiteral("fingerprint"), fingerprint.trimmed());
                QStringList alpnList = list(alpn);
                if (alpnList.isEmpty() && hysteria) alpnList << QStringLiteral("h3");
                if (!alpnList.isEmpty()) tls.insert(QStringLiteral("alpn"), QJsonArray::fromStringList(alpnList));
                if (allowInsecure) tls.insert(QStringLiteral("allowInsecure"), true);
                if (!pinnedPeerCertSha256.trimmed().isEmpty()) tls.insert(QStringLiteral("pinnedPeerCertSha256"), pinnedPeerCertSha256.trimmed());
                if (!verifyPeerCertByName.trimmed().isEmpty()) tls.insert(QStringLiteral("verifyPeerCertByName"), verifyPeerCertByName.trimmed());
                if (!echConfigList.trimmed().isEmpty()) tls.insert(QStringLiteral("echConfigList"), echConfigList.trimmed());
                stream.insert(QStringLiteral("tlsSettings"), tls);
            } else if (sec == QLatin1String("reality")) {
                QJsonObject reality{{QStringLiteral("serverName"), sni.trimmed()}, {QStringLiteral("fingerprint"), orDefault(fingerprint, QStringLiteral("chrome"))},
                                    {QStringLiteral("publicKey"), required(publicKey)}, {QStringLiteral("shortId"), shortId.trimmed()}};
                if (!spiderX.trimmed().isEmpty()) reality.insert(QStringLiteral("spiderX"), spiderX.trimmed());
                if (!mldsa65Verify.trimmed().isEmpty()) reality.insert(QStringLiteral("mldsa65Verify"), mldsa65Verify.trimmed());
                stream.insert(QStringLiteral("realitySettings"), reality);
            }
            if (net == QLatin1String("tcp")) {
                if (headerType == QLatin1String("http")) {
                    QJsonObject request{{QStringLiteral("path"), QJsonArray{orDefault(path, QStringLiteral("/"))}}};
                    const QStringList hosts = list(host);
                    if (!hosts.isEmpty()) request.insert(QStringLiteral("headers"), QJsonObject{{QStringLiteral("Host"), QJsonArray::fromStringList(hosts)}});
                    stream.insert(QStringLiteral("tcpSettings"),
                                  QJsonObject{{QStringLiteral("header"), QJsonObject{{QStringLiteral("type"), QStringLiteral("http")}, {QStringLiteral("request"), request}}}});
                }
            } else if (net == QLatin1String("kcp")) {
                QJsonObject kcp;
                if (const auto v = number(kcpMtu)) kcp.insert(QStringLiteral("mtu"), *v);
                if (const auto v = number(kcpTti)) kcp.insert(QStringLiteral("tti"), *v);
                if (const auto v = number(kcpCwndMultiplier)) kcp.insert(QStringLiteral("cwndMultiplier"), *v);
                if (const auto v = number(kcpMaxSendingWindow)) kcp.insert(QStringLiteral("maxSendingWindow"), *v);
                stream.insert(QStringLiteral("kcpSettings"), kcp);
            } else if (net == QLatin1String("ws") || net == QLatin1String("httpupgrade")) {
                QJsonObject ws{{QStringLiteral("path"), orDefault(path, QStringLiteral("/"))}};
                if (!host.trimmed().isEmpty()) ws.insert(QStringLiteral("host"), host.trimmed());
                stream.insert(net == QLatin1String("ws") ? QStringLiteral("wsSettings") : QStringLiteral("httpupgradeSettings"), ws);
            } else if (net == QLatin1String("xhttp")) {
                QJsonObject x{{QStringLiteral("path"), orDefault(path, QStringLiteral("/"))}};
                if (!host.trimmed().isEmpty()) x.insert(QStringLiteral("host"), host.trimmed());
                x.insert(QStringLiteral("mode"), xhttpMode.isEmpty() ? QStringLiteral("auto") : xhttpMode);
                if (!xhttpExtra.trimmed().isEmpty()) x.insert(QStringLiteral("extra"), jsonObject(xhttpExtra));
                stream.insert(QStringLiteral("xhttpSettings"), x);
            } else if (net == QLatin1String("grpc")) {
                QJsonObject g{{QStringLiteral("serviceName"), serviceName.trimmed()}};
                if (!authority.trimmed().isEmpty()) g.insert(QStringLiteral("authority"), authority.trimmed());
                if (multiMode) g.insert(QStringLiteral("multiMode"), true);
                stream.insert(QStringLiteral("grpcSettings"), g);
            } else if (hysteria) {
                QJsonObject h{{QStringLiteral("version"), 2}, {QStringLiteral("auth"), required(secret)}};
                if (const auto v = number(udpIdleTimeout)) {
                    if (*v < 2 || *v > 600) fail(Problem::Number);
                    h.insert(QStringLiteral("udpIdleTimeout"), *v);
                }
                stream.insert(QStringLiteral("hysteriaSettings"), h);
            }
            // FinalMask: the typed one, plus mKCP's header type ("mkcp-legacy") or Hysteria2's masks first.
            std::optional<QJsonObject> typed;
            if (!finalMask.trimmed().isEmpty()) typed = jsonObject(finalMask);
            std::optional<QJsonObject> mask = typed;
            if (hysteria) {
                QJsonArray masks;
                if (!obfsPassword.trimmed().isEmpty())
                    masks << QJsonObject{{QStringLiteral("type"), QStringLiteral("salamander")}, {QStringLiteral("settings"), QJsonObject{{QStringLiteral("password"), obfsPassword.trimmed()}}}};
                if (!hopPorts.trimmed().isEmpty())
                    masks << QJsonObject{{QStringLiteral("type"), QStringLiteral("udphop")},
                                         {QStringLiteral("settings"), QJsonObject{{QStringLiteral("mode"), QStringLiteral("intervalRemote")},
                                                                                  {QStringLiteral("remotePorts"), QString(hopPorts).remove(QLatin1Char(' '))},
                                                                                  {QStringLiteral("interval"), orDefault(hopInterval, QStringLiteral("30"))}}}};
                if (!masks.isEmpty()) mask = withUdpMasks(typed, masks);
            } else if (net == QLatin1String("kcp") && headerType != QLatin1String("none")) {
                QJsonObject header{{QStringLiteral("header"), headerType}};
                if (headerType == QLatin1String("dns") && !host.trimmed().isEmpty()) header.insert(QStringLiteral("value"), host.trimmed());
                mask = withUdpMasks(typed, QJsonArray{QJsonObject{{QStringLiteral("type"), QStringLiteral("mkcp-legacy")}, {QStringLiteral("settings"), header}}});
            }
            if (mask) stream.insert(QStringLiteral("finalmask"), *mask);
            outbound.insert(QStringLiteral("streamSettings"), stream);
        }
        const QJsonObject config{
            {QStringLiteral("remarks"), name.trimmed().isEmpty() ? QStringLiteral("%1:%2").arg(addr).arg(portNumber) : name.trimmed()},
            {QStringLiteral("outbounds"), QJsonArray{outbound, QJsonObject{{QStringLiteral("tag"), QStringLiteral("direct")}, {QStringLiteral("protocol"), QStringLiteral("freedom")}},
                                                     QJsonObject{{QStringLiteral("tag"), QStringLiteral("block")}, {QStringLiteral("protocol"), QStringLiteral("blackhole")}}}},
        };
        return QString::fromUtf8(QJsonDocument(config).toJson(QJsonDocument::Compact));
    } catch (const Invalid &e) {
        if (problem) *problem = e.problem;
        return {};
    }
}

}  // namespace limcore
