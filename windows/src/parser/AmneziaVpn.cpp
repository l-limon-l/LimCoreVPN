#include "parser/AmneziaVpn.h"

#include "parser/ManualLinks.h"
#include "parser/ShareUrl.h"
#include "parser/WireGuard.h"

#include <QHostAddress>
#include <QJsonArray>
#include <QJsonDocument>
#include <QMap>
#include <QStringList>
#include <QVariant>
#include <QtEndian>
#include <zlib.h>

namespace limcore::AmneziaVpn {

namespace {

constexpr int MaxJson = 256 * 1024;
constexpr int MaxLink = 512 * 1024;

QJsonObject decode(const QString &link)
{
    if (link.size() > MaxLink || !link.startsWith(QLatin1String("vpn://"), Qt::CaseInsensitive)) return {};
    const QByteArray payload = ShareUrl::decode(link.mid(6).section(QLatin1Char('#'), 0, 0).trimmed()).toLatin1();
    const auto alphabet = payload.contains('-') || payload.contains('_') ? QByteArray::Base64UrlEncoding : QByteArray::Base64Encoding;
    const auto bytes = QByteArray::fromBase64(payload, alphabet | QByteArray::AbortOnBase64DecodingErrors);
    if (bytes.size() < 5) return {};
    // Older exports carry the UTF-8 JSON itself in base64.
    QByteArrayView raw(bytes);
    if (raw.startsWith("\xef\xbb\xbf")) raw = raw.sliced(3);
    if (bytes.size() <= MaxJson && raw.trimmed().startsWith('{')) return QJsonDocument::fromJson(bytes).object();

    // qCompress prefixes zlib with a big-endian size. Some encoders omit the prefix.
    // qUncompress treats the size only as a hint, so enforce both limits with uncompress2.
    const bool prefixed = bytes.at(0) == '\0';
    const quint32 limit = prefixed ? qFromBigEndian<quint32>(bytes.constData()) : MaxJson;
    if (!limit || limit > MaxJson) return {};
    const int offset = prefixed ? 4 : 0;
    const auto *source = reinterpret_cast<const Bytef *>(bytes.constData() + offset);
    const auto available = static_cast<uLong>(bytes.size() - offset);
    uLong consumed = available;
    uLongf length = limit;
    QByteArray json(limit, Qt::Uninitialized);
    if (uncompress2(reinterpret_cast<Bytef *>(json.data()), &length, source, &consumed) != Z_OK
        || consumed != available || (prefixed && length != limit))
        return {};
    json.truncate(length);
    return QJsonDocument::fromJson(json).object();
}

QJsonObject awgContainer(const QJsonObject &doc)
{
    const QString preferred = doc.value(QStringLiteral("defaultContainer")).toString();
    QJsonObject first;
    for (const auto &value : doc.value(QStringLiteral("containers")).toArray()) {
        const auto container = value.toObject();
        const auto name = container.value(QStringLiteral("container")).toString();
        if (name != QLatin1String("amnezia-awg") && name != QLatin1String("amnezia-awg2") && name != QLatin1String("amnezia-awg3")) continue;
        auto awg = container.value(QStringLiteral("awg")).toObject();
        if (awg.isEmpty()) awg = container.value(name.mid(8)).toObject();
        if (name == preferred) return awg;
        if (first.isEmpty()) first = awg;
    }
    return first;
}

QString scalar(const QJsonValue &value)
{
    if (value.isString() || value.isDouble() || value.isBool()) return value.toVariant().toString().trimmed();
    return {};
}

QStringList list(const QJsonValue &value)
{
    QStringList items;
    const auto values = value.isArray() ? value.toArray() : QJsonArray{value};
    for (const auto &entry : values)
        for (auto part : scalar(entry).split(QLatin1Char(',')))
            if (!part.trimmed().isEmpty()) items << part.trimmed();
    return items;
}

QString key(QString name) { return name.toLower().remove(QLatin1Char('_')).remove(QLatin1Char('-')); }

}  // namespace

std::optional<QJsonObject> parse(const QString &link)
{
    const auto doc = decode(link);
    const auto awg = awgContainer(doc);
    if (awg.isEmpty()) return std::nullopt;
    const auto last = awg.value(QStringLiteral("last_config"));
    QJsonObject client = last.toObject();
    if (last.isString()) {
        const auto text = last.toString();
        if (ManualLinks::isWireGuardConfig(text))
            client.insert(QStringLiteral("config"), text);
        else
            client = QJsonDocument::fromJson(text.toUtf8()).object();
    }
    if (!last.isNull() && !last.isUndefined() && client.isEmpty()) return std::nullopt;

    // The exported .conf may be partial. Client fields override container defaults.
    QJsonObject fields;
    for (const auto &source : {awg, client})
        for (auto it = source.constBegin(); it != source.constEnd(); ++it)
            if (!it.value().isNull()) fields.insert(key(it.key()), it.value());
    const auto get = [&fields](const char *name) { return scalar(fields.value(key(QLatin1String(name)))); };
    QString config = get("config");
    if (config.isEmpty()) config = QStringLiteral("[Interface]\n[Peer]");
    QMap<QString, QString> iface, peer;
    const auto put = [](QMap<QString, QString> &section, const char *name, const QString &value) {
        if (!value.isEmpty()) section.insert(QLatin1String(name), value);
    };
    put(iface, "PrivateKey", get("client_priv_key"));
    auto addresses = list(fields.value(QStringLiteral("clientip"))) + list(fields.value(QStringLiteral("clientipv6")));
    addresses.removeDuplicates();
    for (auto &ip : addresses)
        if (!ip.contains(QLatin1Char('/'))) ip += ip.contains(QLatin1Char(':')) ? QStringLiteral("/128") : QStringLiteral("/32");
    put(iface, "Address", addresses.join(QLatin1Char(',')));
    put(iface, "MTU", get("mtu"));
    for (auto it = fields.constBegin(); it != fields.constEnd(); ++it) {
        const auto name = WireGuard::optionName(it.key());
        if (name.isEmpty()) continue;
        const auto value = scalar(it.value());
        if (!value.isEmpty()) iface.insert(name, value);
    }
    QStringList docDns;
    for (const auto &name : {QStringLiteral("dns1"), QStringLiteral("dns2")}) {
        const auto address = scalar(doc.value(name));
        const QHostAddress ip(address);
        if (ip.isNull() || !ip.scopeId().isEmpty() || (ip.protocol() == QAbstractSocket::IPv4Protocol && ip.toString() != address)) continue;
        docDns << ip.toString();
        config.replace(QLatin1Char('$') + name.toUpper(), ip.toString());
    }
    const auto dns = list(fields.value(QStringLiteral("dns")));
    put(iface, "DNS", (dns.isEmpty() ? docDns : dns).join(QLatin1Char(',')));

    put(peer, "PublicKey", get("server_pub_key"));
    put(peer, "PresharedKey", get("psk_key"));
    put(peer, "PersistentKeepalive", get("persistent_keep_alive"));
    put(peer, "AllowedIPs", list(fields.value(QStringLiteral("allowedips"))).join(QLatin1Char(',')));
    auto host = get("hostName");
    if (host.isEmpty()) host = scalar(doc.value(QStringLiteral("hostName")));
    const auto port = get("port");
    if (!host.isEmpty() && !port.isEmpty()) {
        if (host.contains(QLatin1Char(':')) && !host.startsWith(QLatin1Char('['))) host = QLatin1Char('[') + host + QLatin1Char(']');
        put(peer, "Endpoint", host + QLatin1Char(':') + port);
    }

    auto result = ManualLinks::parseWireGuardConfig(config, iface, peer);
    if (!result || !result->value(QStringLiteral("outbounds"))[0][QStringLiteral("settings")][QStringLiteral("amnezia")].isObject())
        return std::nullopt;
    auto title = scalar(doc.value(QStringLiteral("description")));
    if (title.isEmpty()) title = scalar(doc.value(QStringLiteral("hostName")));
    if (!title.isEmpty()) result->insert(QStringLiteral("remarks"), title);
    return result;
}

}  // namespace limcore::AmneziaVpn
