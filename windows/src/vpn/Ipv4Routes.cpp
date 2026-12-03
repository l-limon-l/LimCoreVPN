#include "vpn/Ipv4Routes.h"

#include <QHostAddress>
#include <QStringList>
#include <functional>

namespace limcore {

QString Cidr::toString() const
{
    return QStringLiteral("%1.%2.%3.%4/%5").arg(address >> 24).arg((address >> 16) & 0xFF).arg((address >> 8) & 0xFF).arg(address & 0xFF).arg(prefix);
}

std::optional<Cidr> Cidr::parse(const QString &text)
{
    const QStringList parts = text.trimmed().split(QLatin1Char('/'));
    if (parts.size() > 2) return std::nullopt;
    const QStringList octets = parts[0].split(QLatin1Char('.'));
    if (octets.size() != 4) return std::nullopt;
    quint32 ip = 0;
    for (const QString &octet : octets) {
        bool ok = false;
        const int value = octet.toInt(&ok);
        if (!ok || value < 0 || value > 255) return std::nullopt;
        ip = (ip << 8) | quint32(value);
    }
    int prefix = 32;
    if (parts.size() == 2) {
        bool ok = false;
        prefix = parts[1].toInt(&ok);
        if (!ok) return std::nullopt;
    }
    if (prefix < 0 || prefix > 32) return std::nullopt;
    const quint32 mask = prefix == 0 ? 0 : quint32(0xFFFFFFFFu << (32 - prefix));
    return Cidr{ip & mask, prefix};
}

bool Cidr6::samePrefix(const Cidr6 &other, int bits) const
{
    for (int i = 0; i < 16 && bits > 0; ++i, bits -= 8) {
        const quint8 mask = bits >= 8 ? 0xFF : quint8(0xFF << (8 - bits));
        if ((address[i] & mask) != (other.address[i] & mask)) return false;
    }
    return true;
}

QString Cidr6::toString() const
{
    Q_IPV6ADDR raw;
    for (int i = 0; i < 16; ++i) raw[i] = address[i];
    return QHostAddress(raw).toString() + QLatin1Char('/') + QString::number(prefix);
}

std::optional<Cidr6> Cidr6::parse(const QString &text)
{
    QString value = text.trimmed();
    if (!value.contains(QLatin1Char(':'))) return std::nullopt;
    if (!value.contains(QLatin1Char('/'))) value += QStringLiteral("/128");
    const QStringList parts = value.split(QLatin1Char('/'));
    if (parts.size() != 2) return std::nullopt;
    bool ok = false;
    const int prefix = parts[1].toInt(&ok);
    if (!ok || prefix < 0 || prefix > 128) return std::nullopt;
    QHostAddress host;
    if (!host.setAddress(parts[0]) || host.protocol() != QAbstractSocket::IPv6Protocol || !host.scopeId().isEmpty()) return std::nullopt;
    const Q_IPV6ADDR raw = host.toIPv6Address();
    Cidr6 cidr;
    cidr.prefix = prefix;
    for (int i = 0, bits = prefix; i < 16; ++i, bits -= 8)
        cidr.address[i] = bits >= 8 ? raw[i] : bits <= 0 ? 0 : quint8(raw[i] & quint8(0xFF << (8 - bits)));
    return cidr;
}

namespace Ipv4Routes {

QList<Cidr> lan()
{
    QList<Cidr> result;
    for (const char *net : {"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16"}) result << *Cidr::parse(QLatin1String(net));
    return result;
}

QList<Cidr> complement(const QList<Cidr> &excluded)
{
    QList<Cidr> result;
    std::function<void(const Cidr &)> cover = [&](const Cidr &net) {
        bool inside = false, touches = false;
        for (const Cidr &e : excluded) {
            inside = inside || net.within(e);
            touches = touches || e.overlaps(net);
        }
        if (inside) return;
        if (!touches) {
            result << net;
            return;
        }
        const int half = net.prefix + 1;
        cover(Cidr{net.address, half});
        cover(Cidr{quint32(net.address + (quint64(1) << (32 - half))), half});
    };
    cover(Cidr{0, 0});
    return result;
}

}  // namespace Ipv4Routes

namespace Ipv6Routes {

QList<Cidr6> complement(const QList<Cidr6> &excluded)
{
    QList<Cidr6> result;
    std::function<void(const Cidr6 &)> cover = [&](const Cidr6 &net) {
        bool inside = false, touches = false;
        for (const Cidr6 &e : excluded) {
            inside = inside || net.within(e);
            touches = touches || e.overlaps(net);
        }
        if (inside) return;
        if (!touches) {
            result << net;
            return;
        }
        Cidr6 low = net, high = net;
        low.prefix = high.prefix = net.prefix + 1;
        high.address[net.prefix / 8] |= quint8(0x80 >> (net.prefix % 8));
        cover(low);
        cover(high);
    };
    cover(Cidr6{});
    return result;
}

}  // namespace Ipv6Routes

}  // namespace limcore
