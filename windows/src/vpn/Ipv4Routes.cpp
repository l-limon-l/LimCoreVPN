#include "vpn/Ipv4Routes.h"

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

}  // namespace limcore
