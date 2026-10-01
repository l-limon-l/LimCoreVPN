#pragma once

#include <QList>
#include <QString>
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

namespace Ipv4Routes {

/** Private and link-local networks. */
QList<Cidr> lan();
/** Routes covering all of IPv4 except [excluded], as few prefixes as possible. */
QList<Cidr> complement(const QList<Cidr> &excluded);

}  // namespace Ipv4Routes

}  // namespace limcore
