#pragma once

#include <QJsonObject>
#include <QMap>
#include <QString>
#include <optional>

namespace limcore {

/**
 * Share links of protocols Outbound doesn't model: hysteria2:// / hy2://, socks:// / socks5:// and
 * WireGuard and AmneziaWG (wg://, awg://, vpn://). Each becomes an Xray config with one proxy outbound (the same JSON as the
 * Kotlin apps' ManualServer), stored like any JSON profile. Port of shared/parser/ManualLinks.kt
 * and Hysteria2Link.kt.
 */
namespace ManualLinks {

bool isLink(const QString &line);

/** Match the [Interface] header after a possible BOM, comments and blank lines. */
bool isWireGuardConfig(const QString &text);
/** One WireGuard or AmneziaWG .conf with one or more peers, as a full Xray config. */
std::optional<QJsonObject> parseWireGuardConfig(const QString &text, const QMap<QString, QString> &ifaceDefaults = {},
                                               const QMap<QString, QString> &peerDefaults = {});

/** The config ("remarks" + "outbounds"), or empty for an unsupported or malformed link. */
std::optional<QJsonObject> parse(const QString &link);

}  // namespace ManualLinks

}  // namespace limcore
