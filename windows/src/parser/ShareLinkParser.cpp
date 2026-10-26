#include "parser/ShareLinkParser.h"

#include "parser/ShareUrl.h"

#include <QJsonDocument>
#include <QJsonObject>
#include <QSet>
#include <QUrl>

namespace limcore {

namespace {

QString orElse(const QString &value, const QString &fallback) { return value.isEmpty() ? fallback : value; }

QString normalizedNetwork(const QString &type)
{
    const QString n = orElse(type, QStringLiteral("tcp"));
    return (n == QLatin1String("http") || n == QLatin1String("h2")) ? QStringLiteral("xhttp") : n;
}

QStringList splitAlpn(const QString &value)
{
    QStringList result;
    for (const QString &part : value.split(QLatin1Char(',')))
        if (!part.trimmed().isEmpty()) result << part;
    return result;
}

/** `pcs`/`vcn` lists: links separate entries with "," or "~", Xray's JSON takes ",". */
QString certList(const QString &value)
{
    QStringList result;
    for (const QString &part : QString(value).replace(QLatin1Char('~'), QLatin1Char(',')).split(QLatin1Char(',')))
        if (!part.trimmed().isEmpty()) result << part.trimmed();
    return result.join(QLatin1Char(','));
}

/** VLESS and Trojan share the Xray standard link format. */
ParsedLink parseStandard(const ShareUrl &url, Protocol protocol)
{
    Outbound o;
    o.protocol = protocol;
    o.network = normalizedNetwork(url.param(QStringLiteral("type")));
    o.security = orElse(url.param(QStringLiteral("security")), protocol == Protocol::Trojan ? QStringLiteral("tls") : QStringLiteral("none"));
    o.address = url.host;
    o.port = url.port;
    o.credential = url.userInfo;
    o.encryption = protocol == Protocol::Vless ? orElse(url.param(QStringLiteral("encryption")), QStringLiteral("none")) : QString();
    o.flow = url.param(QStringLiteral("flow"));
    o.sni = orElse(url.param(QStringLiteral("sni")), url.param(QStringLiteral("peer")));
    o.fingerprint = url.param(QStringLiteral("fp"));
    o.alpn = splitAlpn(url.param(QStringLiteral("alpn")));
    o.allowInsecure = url.param(QStringLiteral("allowInsecure")) == QLatin1String("1") || url.param(QStringLiteral("insecure")) == QLatin1String("1");
    o.pinnedPeerCertSha256 = certList(url.param(QStringLiteral("pcs")));
    o.verifyPeerCertByName = certList(url.param(QStringLiteral("vcn")));
    o.publicKey = url.param(QStringLiteral("pbk"));
    o.shortId = url.param(QStringLiteral("sid"));
    o.spiderX = url.param(QStringLiteral("spx"));
    o.headerType = url.param(QStringLiteral("headerType"));
    o.host = url.param(QStringLiteral("host"));
    o.path = orElse(url.param(QStringLiteral("path")), o.network == QLatin1String("kcp") ? url.param(QStringLiteral("seed")) : QString());
    o.serviceName = url.param(QStringLiteral("serviceName"));
    o.mode = url.param(QStringLiteral("mode"));
    o.authority = url.param(QStringLiteral("authority"));
    o.xhttpExtra = url.param(QStringLiteral("extra"));
    return {orElse(url.fragment, url.host + QLatin1Char(':') + QString::number(url.port)), o};
}

/** vmess://base64(JSON) in the v2rayN format. */
std::optional<ParsedLink> parseVmess(const QString &link)
{
    const auto json = decodeBase64(before(after(link, QStringLiteral("://")), QStringLiteral("#")));
    if (!json) return std::nullopt;
    const auto doc = QJsonDocument::fromJson(json->toUtf8());
    if (!doc.isObject()) return std::nullopt;
    const QJsonObject obj = doc.object();
    // Values come as strings or numbers depending on the generator.
    auto field = [&](const char *name) {
        const auto v = obj.value(QLatin1String(name));
        if (v.isString()) return v.toString();
        if (v.isDouble()) return QString::number(v.toDouble(), 'g', 16);
        if (v.isBool()) return v.toBool() ? QStringLiteral("true") : QStringLiteral("false");
        return QString();
    };
    Outbound o;
    o.protocol = Protocol::Vmess;
    o.network = normalizedNetwork(field("net"));
    o.address = field("add");
    bool ok = false;
    o.port = field("port").toInt(&ok);
    if (!ok) return std::nullopt;
    o.credential = field("id");
    o.encryption = orElse(field("scy"), QStringLiteral("auto"));
    o.security = orElse(field("tls"), QStringLiteral("none"));
    o.sni = field("sni");
    o.fingerprint = field("fp");
    o.alpn = splitAlpn(field("alpn"));
    o.allowInsecure = field("allowInsecure") == QLatin1String("1") || field("allowInsecure") == QLatin1String("true");
    o.pinnedPeerCertSha256 = certList(field("pcs"));
    o.verifyPeerCertByName = certList(field("vcn"));
    o.headerType = field("type") == QLatin1String("none") ? QString() : field("type");
    o.host = field("host");
    o.path = field("path");
    o.serviceName = o.network == QLatin1String("grpc") ? field("path") : QString();
    o.mode = (o.network == QLatin1String("grpc") && field("type") == QLatin1String("multi")) ? QStringLiteral("multi") : QString();
    return ParsedLink{orElse(field("ps"), o.address + QLatin1Char(':') + QString::number(o.port)), o};
}

/** SIP002 (ss://base64(method:password)@host:port) and the legacy ss://base64(all) form. */
std::optional<ParsedLink> parseShadowsocks(const QString &link)
{
    const QString body = after(link, QStringLiteral("://"));
    QString normalized = link;
    if (!before(body, QStringLiteral("#")).contains(QLatin1Char('@'))) {
        const auto decoded = decodeBase64(before(body, QStringLiteral("#")));
        if (!decoded) return std::nullopt;
        const QString fragment = after(body, QStringLiteral("#"));
        normalized = QStringLiteral("ss://") + *decoded + (fragment.isEmpty() ? QString() : QLatin1Char('#') + fragment);
    }
    const auto url = ShareUrl::parse(normalized);
    if (!url) return std::nullopt;
    QString userInfo = url->userInfo;
    if (!userInfo.contains(QLatin1Char(':'))) {
        const auto decoded = decodeBase64(userInfo);
        if (!decoded) return std::nullopt;
        userInfo = *decoded;
    }
    Outbound o;
    o.protocol = Protocol::Shadowsocks;
    o.address = url->host;
    o.port = url->port;
    o.credential = after(userInfo, QStringLiteral(":"));
    o.encryption = before(userInfo, QStringLiteral(":"));
    return ParsedLink{orElse(url->fragment, url->host + QLatin1Char(':') + QString::number(url->port)), o};
}

}  // namespace

bool ShareLinkParser::isShareLink(const QString &line)
{
    static const QSet<QString> schemes{QStringLiteral("vless"), QStringLiteral("vmess"), QStringLiteral("trojan"), QStringLiteral("ss")};
    const int i = line.indexOf(QLatin1String("://"));
    return i > 0 && schemes.contains(line.left(i).toLower());
}

std::optional<ParsedLink> ShareLinkParser::parse(const QString &link)
{
    const QString trimmed = link.trimmed();
    const QString scheme = before(trimmed, QStringLiteral("://")).toLower();
    if (scheme == QLatin1String("vless") || scheme == QLatin1String("trojan")) {
        const auto url = ShareUrl::parse(trimmed);
        if (!url) return std::nullopt;
        return parseStandard(*url, scheme == QLatin1String("vless") ? Protocol::Vless : Protocol::Trojan);
    }
    if (scheme == QLatin1String("vmess")) return parseVmess(trimmed);
    if (scheme == QLatin1String("ss")) return parseShadowsocks(trimmed);
    return std::nullopt;
}

namespace {

// Java's URLEncoder with spaces as %20: '*' stays, '~' is encoded.
QString encodeComponent(const QString &value)
{
    return QString::fromLatin1(QUrl::toPercentEncoding(value, "*", "~"));
}

QString hostPart(const QString &address)
{
    return address.contains(QLatin1Char(':')) ? QLatin1Char('[') + address + QLatin1Char(']') : address;
}

}  // namespace

QString ShareLinkEncoder::encode(const QString &name, const Outbound &o)
{
    switch (o.protocol) {
    case Protocol::Shadowsocks: {
        const QByteArray userInfo = (o.encryption + QLatin1Char(':') + o.credential).toUtf8()
                                        .toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals);
        return QStringLiteral("ss://") + QString::fromLatin1(userInfo) + QLatin1Char('@') + hostPart(o.address) + QLatin1Char(':')
               + QString::number(o.port) + QLatin1Char('#') + encodeComponent(name);
    }
    case Protocol::Vmess: {
        QJsonObject json{
            {QStringLiteral("v"), QStringLiteral("2")},
            {QStringLiteral("ps"), name},
            {QStringLiteral("add"), o.address},
            {QStringLiteral("port"), QString::number(o.port)},
            {QStringLiteral("id"), o.credential},
            {QStringLiteral("aid"), QStringLiteral("0")},
            {QStringLiteral("scy"), orElse(o.encryption, QStringLiteral("auto"))},
            {QStringLiteral("net"), o.network},
            {QStringLiteral("type"), (o.network == QLatin1String("grpc") && o.mode == QLatin1String("multi")) ? QStringLiteral("multi") : orElse(o.headerType, QStringLiteral("none"))},
            {QStringLiteral("host"), o.host},
            {QStringLiteral("path"), o.network == QLatin1String("grpc") ? o.serviceName : o.path},
            {QStringLiteral("tls"), o.security == QLatin1String("none") ? QString() : o.security},
            {QStringLiteral("sni"), o.sni},
            {QStringLiteral("alpn"), o.alpn.join(QLatin1Char(','))},
            {QStringLiteral("fp"), o.fingerprint},
        };
        if (o.allowInsecure) json.insert(QStringLiteral("allowInsecure"), QStringLiteral("1"));
        if (!o.pinnedPeerCertSha256.isEmpty()) json.insert(QStringLiteral("pcs"), o.pinnedPeerCertSha256);
        if (!o.verifyPeerCertByName.isEmpty()) json.insert(QStringLiteral("vcn"), o.verifyPeerCertByName);
        return QStringLiteral("vmess://") + QString::fromLatin1(QJsonDocument(json).toJson(QJsonDocument::Compact).toBase64());
    }
    case Protocol::Vless:
    case Protocol::Trojan: {
        QList<QPair<QString, QString>> params;
        if (o.protocol == Protocol::Vless) params.append({QStringLiteral("encryption"), orElse(o.encryption, QStringLiteral("none"))});
        params.append({QStringLiteral("type"), o.network});
        params.append({QStringLiteral("security"), o.security});
        params.append({QStringLiteral("flow"), o.flow});
        params.append({QStringLiteral("sni"), o.sni});
        params.append({QStringLiteral("fp"), o.fingerprint});
        params.append({QStringLiteral("alpn"), o.alpn.join(QLatin1Char(','))});
        if (o.allowInsecure) params.append({QStringLiteral("allowInsecure"), QStringLiteral("1")});
        params.append({QStringLiteral("pcs"), o.pinnedPeerCertSha256});
        params.append({QStringLiteral("vcn"), o.verifyPeerCertByName});
        params.append({QStringLiteral("pbk"), o.publicKey});
        params.append({QStringLiteral("sid"), o.shortId});
        params.append({QStringLiteral("spx"), o.spiderX});
        params.append({QStringLiteral("headerType"), o.headerType});
        params.append({QStringLiteral("host"), o.host});
        params.append({o.network == QLatin1String("kcp") ? QStringLiteral("seed") : QStringLiteral("path"), o.path});
        params.append({QStringLiteral("serviceName"), o.serviceName});
        params.append({QStringLiteral("mode"), o.mode});
        params.append({QStringLiteral("authority"), o.authority});
        params.append({QStringLiteral("extra"), o.xhttpExtra});
        QStringList query;
        for (const auto &[k, v] : params)
            if (!v.isEmpty()) query << k + QLatin1Char('=') + encodeComponent(v);
        // Plain concatenation: encoded values hold "%40"-like text that QString::arg would take for placeholders.
        return protocolName(o.protocol).toLower() + QStringLiteral("://") + encodeComponent(o.credential) + QLatin1Char('@')
               + hostPart(o.address) + QLatin1Char(':') + QString::number(o.port) + QLatin1Char('?') + query.join(QLatin1Char('&'))
               + QLatin1Char('#') + encodeComponent(name);
    }
    }
    return {};
}

}  // namespace limcore
