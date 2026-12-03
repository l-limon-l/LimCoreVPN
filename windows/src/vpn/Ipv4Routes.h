#pragma once

#include <QList>
#include <QString>
#include <algorithm>
#include <array>
#include <optional>

namespace limcore {

/** An IPv4 network, e.g. 192.168.0.0/16. */
struct Cidr {
    quint32 address = 0;
    int prefix = 0;

    quint64 size() const { return quint64(1) << (32 - prefix); }
    quint64 end() const { return address + size() - 1; }
    bool overlaps(const Cidr &other) const { return address <= other.end() && other.address <= end(); }
    bool within(const Cidr &other) const { return address >= other.address && end() <= other.end(); }
    QString toString() const;
    bool operator==(const Cidr &) const = default;

    /** "10.0.0.0/8" or a single address "1.2.3.4"; empty if invalid. Host bits are cleared. */
    static std::optional<Cidr> parse(const QString &text);
};

/** An IPv6 network, e.g. 2001:db8::/32. */
struct Cidr6 {
    std::array<quint8, 16> address{};
    int prefix = 0;

    /** The first [bits] bits of both are equal. */
    bool samePrefix(const Cidr6 &other, int bits) const;
    bool overlaps(const Cidr6 &other) const { return samePrefix(other, std::min(prefix, other.prefix)); }
    bool within(const Cidr6 &other) const { return prefix >= other.prefix && samePrefix(other, other.prefix); }
    QString toString() const;
    bool operator==(const Cidr6 &) const = default;

    /** "2001:db8::/32" or a single address "2001:db8::1"; empty if invalid or IPv4. Host bits are cleared. */
    static std::optional<Cidr6> parse(const QString &text);
};

/** An excluded route of either family is valid. */
inline bool validRoute(const QString &text) { return Cidr::parse(text).has_value() || Cidr6::parse(text).has_value(); }

namespace Ipv4Routes {

/** Private and link-local networks. */
QList<Cidr> lan();
/** Routes covering all of IPv4 except [excluded], as few prefixes as possible. */
QList<Cidr> complement(const QList<Cidr> &excluded);

}  // namespace Ipv4Routes

namespace Ipv6Routes {

/** Routes covering all of IPv6 except [excluded], as few prefixes as possible. */
QList<Cidr6> complement(const QList<Cidr6> &excluded);

}  // namespace Ipv6Routes

}  // namespace limcore
