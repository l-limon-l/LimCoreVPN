#pragma once

#include <QString>
#include <optional>

namespace limcore {

/**
 * App links in Happ's format, accepted as happ://… and limcore://… (from provider pages, QR
 * codes, automation apps): add/<subscription or config>, routing/add|onadd/<profile>,
 * routing/off, connect, disconnect, toggle (each also *_without_ui), open, scan, close.
 * Incy subscription links use incy://import/… or incy://add/….
 */
struct DeepLink {
    enum class Kind { Add, RoutingOff, AddRouting, Connect, Disconnect, Toggle, Open, Scan, Close, Encrypted };
    Kind kind;
    QString payload;
    /** routing/onadd also makes the profile the active one. */
    bool activate = false;
    bool withUi = true;

    static std::optional<DeepLink> parse(const QString &link);
};

}  // namespace limcore
