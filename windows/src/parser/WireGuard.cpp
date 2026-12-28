#include "parser/WireGuard.h"

#include "parser/ManualLinks.h"

#include <QHostAddress>
#include <QJsonArray>
#include <QRegularExpression>
#include <array>
#include <utility>

namespace limcore {

namespace {

using Fields = QMap<QString, QString>;
using Problem = ManualServer::Problem;

QString normalized(QString name)
{
    return name.trimmed().toLower().remove(QLatin1Char('_')).remove(QLatin1Char('-'));
}

}  // namespace

// Input keys can be written as HeaderProtectionKey or header_protection_key. Only
// explicitly supported keys ever travel from a URL or INI file to the device.
QString WireGuard::optionName(const QString &name)
{
    static const auto names = [] {
        Fields map;
        for (const char *entry : {"jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5",
                                  "header_protection_key", "random_trailers", "disable_cookies", "content_padding_addition", "rekey_after_time",
                                  "rekey_timeout", "reject_after_time", "keepalive_timeout", "max_handshake_attempts"}) {
            const QString key = QString::fromLatin1(entry);
            map.insert(normalized(key), key);
        }
        return map;
    }();
    return names.value(normalized(name));
}

namespace {

// WireGuard keys are 32 bytes. Xray accepts both base64 alphabets and hex.
bool validKey(const QString &value)
{
    static const QRegularExpression key(QStringLiteral(R"(\A(?:[0-9a-fA-F]{64}|(?:[A-Za-z0-9+/]{43}|[A-Za-z0-9_-]{43})=?)\z)"));
    return key.match(value).hasMatch();
}

bool controlChars(const QString &text)
{
    for (QChar c : text)
        if (c.category() == QChar::Other_Control) return true;
    return false;
}

std::optional<quint32> decimal(const QString &s)
{
    if (s.isEmpty() || s.size() > 10) return std::nullopt;
    for (QChar c : s)
        if (c < QLatin1Char('0') || c > QLatin1Char('9')) return std::nullopt;
    bool ok;
    const auto value = s.toUInt(&ok);
    if (!ok) return std::nullopt;
    return value;
}

using Range = std::pair<quint32, quint32>;

std::optional<Range> parseRange(const QString &s, quint32 limit)
{
    const qsizetype dash = s.indexOf(QLatin1Char('-'));
    const auto low = decimal(s.left(dash));
    const auto high = dash < 0 ? low : decimal(s.mid(dash + 1));
    if (!low || !high || *low > *high || *high > limit) return std::nullopt;
    return Range{*low, *high};
}

bool amneziaSettings(const Fields &options, QJsonObject &out)
{
    std::array<Range, 4> headers{{{1, 1}, {2, 2}, {3, 3}, {4, 4}}};
    for (const auto &[key, value] : options.asKeyValueRange()) {
        if (value.isEmpty() || controlChars(value)) return false;
        if (key == QLatin1String("header_protection_key")) {
            if (!validKey(value)) return false;
            const auto bytes = value.size() == 64 ? QByteArray::fromHex(value.toLatin1())
                : QByteArray::fromBase64(value.toLatin1(), value.contains(QLatin1Char('-')) || value.contains(QLatin1Char('_'))
                                                             ? QByteArray::Base64UrlEncoding : QByteArray::Base64Encoding);
            if (bytes.size() != 32 || bytes == QByteArray(32, '\0')) return false;
            out.insert(key, value.size() == 64 ? value : QString::fromLatin1(bytes.toBase64()));
        } else if (key == QLatin1String("random_trailers") || key == QLatin1String("disable_cookies")) {
            const QString flag = value.toLower();
            if (flag == QLatin1String("true") || flag == QLatin1String("1") || flag == QLatin1String("on") || flag == QLatin1String("yes")) out.insert(key, true);
            else if (flag == QLatin1String("false") || flag == QLatin1String("0") || flag == QLatin1String("off") || flag == QLatin1String("no")) out.insert(key, false);
            else return false;
        } else if (key.startsWith(QLatin1Char('j')) || key.startsWith(QLatin1Char('s'))) {
            const auto v = decimal(value);
            if (!v || *v > (key == QLatin1String("jc") ? 128U : 1500U)) return false;
            out.insert(key, int(*v));
        } else if (key.startsWith(QLatin1Char('i'))) {
            if (!value.startsWith(QLatin1Char('<')) || !value.endsWith(QLatin1Char('>'))) return false;
            out.insert(key, value);
        } else {
            // H1-H4 and the AWG 3.1 timers may be ranges.
            const auto max = key == QLatin1String("content_padding_addition") ? 1500U : 0xffffffffU;
            const auto range = parseRange(value, max);
            if (!range) return false;
            if (key.startsWith(QLatin1Char('h'))) headers.at(key.at(1).digitValue() - 1) = *range;
            out.insert(key, value);
        }
    }
    // The device needs a unique message type even for headers left at their defaults.
    for (size_t i = 1; i < headers.size(); ++i)
        for (size_t j = 0; j < i; ++j)
            if (headers[i].first <= headers[j].second && headers[j].first <= headers[i].second) return false;
    const auto jmax = out.value(QStringLiteral("jmax")).toInt();
    if (out.value(QStringLiteral("jmin")).toInt() > jmax || (!jmax && out.value(QStringLiteral("jc")).toInt() > 0)) return false;
    if (out.contains(QStringLiteral("header_protection_key")))
        for (int i = 1; i <= 4; ++i)
            if (out.value(QStringLiteral("s%1").arg(i)).toInt() < 12) return false;
    return true;
}

QStringList splitList(QString text)
{
    QStringList result;
    for (const QString &part : text.replace(QLatin1Char('\n'), QLatin1Char(',')).split(QLatin1Char(',')))
        if (!part.trimmed().isEmpty()) result << part.trimmed();
    return result;
}

bool validAddress(const QString &text, bool allowPrefix)
{
    const qsizetype slash = text.indexOf(QLatin1Char('/'));
    const QString host = text.left(slash);
    static const QRegularExpression allowed(QStringLiteral(R"(\A[0-9a-fA-F:.]+\z)"));
    if (host.size() > 45 || !allowed.match(host).hasMatch()) return false;
    const QHostAddress ip(host);
    if (ip.isNull()) return false;
    const bool ipv6 = ip.protocol() == QAbstractSocket::IPv6Protocol;
    if (!ipv6 && host != ip.toString()) return false; // reject abbreviated/octal IPv4 forms
    if (slash < 0) return true;
    const auto mask = decimal(text.mid(slash + 1));
    return allowPrefix && text.size() - slash <= 4 && mask && *mask <= (ipv6 ? 128U : 32U);
}

bool validEndpoint(const QString &value)
{
    const qsizetype colon = value.lastIndexOf(QLatin1Char(':'));
    if (colon < 1 || value.size() - colon > 6) return false;
    const auto port = decimal(value.mid(colon + 1));
    if (!port || !*port || *port > 65535) return false;
    const QString host = value.left(colon);
    if (host.startsWith(QLatin1Char('[')))
        return host.endsWith(QLatin1Char(']')) && host.contains(QLatin1Char(':')) && validAddress(host.mid(1, host.size() - 2), false);
    static const QRegularExpression endpointHost(QStringLiteral(R"(\A[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*\.?\z)"));
    return host.size() <= 253 && endpointHost.match(host).hasMatch();
}

std::optional<QJsonArray> reservedBytes(const QString &value)
{
    QJsonArray bytes;
    if (value.contains(QLatin1Char(','))) {
        for (const QString &part : splitList(value)) {
            const auto byte = decimal(part);
            if (!byte || *byte > 255) return std::nullopt;
            bytes.append(int(*byte));
        }
    } else {
        const auto raw = QByteArray::fromBase64(value.toLatin1(), QByteArray::AbortOnBase64DecodingErrors);
        for (const char b : raw) bytes.append(int(uchar(b)));
    }
    if (bytes.size() != 3) return std::nullopt;
    return bytes;
}

// Allow comments after values without splitting base64 padding, packet syntax or IPv6.
QString uncomment(QStringView raw)
{
    if (raw.startsWith(QChar(0xFEFF))) raw = raw.mid(1);
    raw = raw.left(raw.indexOf(QLatin1Char('#'))).trimmed();
    for (qsizetype i = 0; i < raw.size(); ++i)
        if (raw.at(i) == QLatin1Char(';') && (i == 0 || raw.at(i - 1).isSpace())) return raw.left(i).trimmed().toString();
    return raw.toString();
}

void addDefaults(Fields &values, const Fields &defaults)
{
    for (const auto &[name, value] : defaults.asKeyValueRange()) {
        const QString key = normalized(name);
        if (!values.contains(key)) values.insert(key, value.trimmed());
    }
}

}  // namespace

bool ManualLinks::isWireGuardConfig(const QString &text)
{
    for (QStringView raw : QStringView(text).tokenize(QLatin1Char('\n'))) {
        raw = raw.trimmed();
        if (raw.startsWith(QChar(0xFEFF))) raw = raw.mid(1).trimmed();
        if (raw.isEmpty() || raw.startsWith(QLatin1Char('#')) || raw.startsWith(QLatin1Char(';'))) continue;
        if (!raw.startsWith(QLatin1Char('['))) return false;
        const auto line = uncomment(raw);
        return line.compare(QLatin1String("[interface]"), Qt::CaseInsensitive) == 0;
    }
    return false;
}

QString WireGuard::endpoint(const QString &host, int port)
{
    const QString wrapped = host.contains(QLatin1Char(':')) && !host.startsWith(QLatin1Char('[')) ? QLatin1Char('[') + host + QLatin1Char(']') : host;
    return wrapped + QLatin1Char(':') + QString::number(port);
}

void WireGuard::readQuery(const Fields &query)
{
    for (const auto &[name, value] : query.asKeyValueRange()) {
        const QString key = optionName(name);
        if (!key.isEmpty()) options.insert(key, value);
    }
}

bool WireGuard::readOptions(const QString &text)
{
    for (QStringView raw : QStringView(text).tokenize(QLatin1Char('\n'))) {
        const auto line = uncomment(raw);
        if (line.isEmpty()) continue;
        const auto eq = line.indexOf(QLatin1Char('='));
        const QString key = optionName(line.left(eq));
        if (eq < 1 || key.isEmpty() || options.contains(key)) return false;
        options.insert(key, line.mid(eq + 1).trimmed());
    }
    return !options.isEmpty();
}

std::optional<WireGuard> WireGuard::fromConf(const QString &text, const Fields &ifaceDefaults, const Fields &peerDefaults)
{
    if (text.size() > 65536 || text.toUtf8().size() > 65536) return std::nullopt;
    for (QChar c : text)
        if (c.category() == QChar::Other_Control && c != QLatin1Char('\n') && c != QLatin1Char('\r') && c != QLatin1Char('\t'))
            return std::nullopt;
    Fields iface;
    QList<Fields> peers;
    Fields *current = nullptr;
    for (QStringView raw : QStringView(text).tokenize(QLatin1Char('\n'))) {
        const auto line = uncomment(raw);
        if (line.isEmpty()) continue;
        if (!current && line.compare(QLatin1String("[interface]"), Qt::CaseInsensitive) == 0) {
            current = &iface;
            continue;
        }
        if (current && line.compare(QLatin1String("[peer]"), Qt::CaseInsensitive) == 0) {
            current = &peers.emplaceBack();
            continue;
        }
        const auto eq = line.indexOf(QLatin1Char('='));
        if (!current || eq < 1 || line.startsWith(QLatin1Char('['))) return std::nullopt;
        const auto key = normalized(line.left(eq));
        const auto value = line.mid(eq + 1).trimmed();
        if (!optionName(key).isEmpty()) {
            if (current != &iface || current->contains(key)) return std::nullopt;
            if (value.isEmpty()) continue;
        }
        if (current->contains(key) && (key == QLatin1String("address") || key == QLatin1String("allowedips") || key == QLatin1String("dns")))
            (*current)[key] += QLatin1Char(',') + value;
        else
            current->insert(key, value);
    }
    if (peers.isEmpty()) return std::nullopt;
    addDefaults(iface, ifaceDefaults);
    if (peers.size() == 1) addDefaults(peers.first(), peerDefaults);

    WireGuard result;
    result.secretKey = iface.value(QStringLiteral("privatekey"));
    result.address = iface.value(QStringLiteral("address"));
    result.mtu = iface.value(QStringLiteral("mtu"), QStringLiteral("1420"));
    result.dns = iface.value(QStringLiteral("dns"));
    result.reserved = iface.value(QStringLiteral("reserved"));
    result.readQuery(iface);
    for (const Fields &p : std::as_const(peers)) {
        result.peers.append(Peer{p.value(QStringLiteral("endpoint")), p.value(QStringLiteral("publickey")), p.value(QStringLiteral("presharedkey")),
                                 p.value(QStringLiteral("allowedips"), QStringLiteral("0.0.0.0/0, ::/0")), p.value(QStringLiteral("persistentkeepalive"))});
    }
    return result;
}

ManualServer::Problem WireGuard::settings(QJsonObject &out) const
{
    const bool awg = !options.isEmpty();
    if (requireAmnezia && !awg) return Problem::Amnezia;
    const auto keyValid = [&](const QString &key) {
        return !key.isEmpty() && !controlChars(key) && (!(strictKeys || awg) || validKey(key));
    };
    if (!keyValid(secretKey)) return Problem::Keys;
    const auto addresses = splitList(address);
    if (addresses.isEmpty() || peers.isEmpty()) return Problem::Address;
    for (const auto &ip : addresses)
        if (!validAddress(ip, true)) return Problem::Address;
    out.insert(QStringLiteral("secretKey"), secretKey);
    out.insert(QStringLiteral("address"), QJsonArray::fromStringList(addresses));
    QJsonArray dnsServers;
    // DNS may also include search domains. Xray's remoteDNS accepts only IP literals.
    for (const auto &ip : splitList(dns))
        if (validAddress(ip, false)) dnsServers.append(QHostAddress(ip).toString());
    if (!dnsServers.isEmpty()) out.insert(QStringLiteral("remoteDNS"), dnsServers);
    if (!mtu.isEmpty()) {
        const auto m = decimal(mtu);
        if (!m || *m < 576 || *m > (awg ? 1900U : 65535U)) return Problem::Number;
        out.insert(QStringLiteral("mtu"), int(*m));
    }
    if (!reserved.isEmpty()) {
        const auto bytes = reservedBytes(reserved);
        if (!bytes) return Problem::Number;
        if (awg && *bytes != QJsonArray{0, 0, 0}) return Problem::Amnezia;
        if (!awg) out.insert(QStringLiteral("reserved"), *bytes);
    }
    if (awg) {
        QJsonObject amnezia;
        if (!amneziaSettings(options, amnezia) ||
            out.value(QStringLiteral("mtu")).toInt(1420) + amnezia.value(QStringLiteral("s4")).toInt() > 1960)
            return Problem::Amnezia;
        out.insert(QStringLiteral("amnezia"), amnezia);
        out.insert(QStringLiteral("noKernelTun"), true);
    }
    QJsonArray serverList;
    for (const auto &p : peers) {
        if (!validEndpoint(p.endpoint)) return Problem::Address;
        if (!keyValid(p.publicKey) || (!p.preSharedKey.isEmpty() && !keyValid(p.preSharedKey))) return Problem::Keys;
        QJsonObject peer{{QStringLiteral("endpoint"), p.endpoint}, {QStringLiteral("publicKey"), p.publicKey}};
        if (!p.preSharedKey.isEmpty()) peer.insert(QStringLiteral("preSharedKey"), p.preSharedKey);
        auto ips = splitList(p.allowedIps);
        if (ips.isEmpty()) return Problem::Address;
        for (auto &ip : ips) {
            if (!validAddress(ip, true)) return Problem::Address;
            if (!ip.contains(QLatin1Char('/'))) ip += ip.contains(QLatin1Char(':')) ? QStringLiteral("/128") : QStringLiteral("/32");
        }
        peer.insert(QStringLiteral("allowedIPs"), QJsonArray::fromStringList(ips));
        if (!p.keepAlive.isEmpty()) {
            const auto interval = p.keepAlive.compare(QLatin1String("off"), Qt::CaseInsensitive) == 0 ? QStringLiteral("0") : p.keepAlive;
            const auto keep = parseRange(interval, 65535);
            if (!keep) return Problem::Number;
            peer.insert(QStringLiteral("keepAlive"), int(keep->first));
        }
        serverList.append(peer);
    }
    out.insert(QStringLiteral("peers"), serverList);
    return Problem::None;
}

}  // namespace limcore
