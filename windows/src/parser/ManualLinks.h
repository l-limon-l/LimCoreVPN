#pragma once

#include <QJsonObject>
#include <QString>
#include <optional>

namespace limcore {

/**
 * Share links of protocols Outbound doesn't model: hysteria2:// / hy2://, socks:// / socks5:// and
 * wireguard:// / wg://. Each becomes an Xray config with one proxy outbound (the same JSON as the
 * Kotlin apps' ManualServer), stored like any JSON profile. Port of shared/parser/ManualLinks.kt
 * and Hysteria2Link.kt.
 */
namespace ManualLinks {

bool isLink(const QString &line);

/** The config ("remarks" + "outbounds"), or empty for an unsupported or malformed link. */
std::optional<QJsonObject> parse(const QString &link);

}  // namespace ManualLinks

}  // namespace limcore
