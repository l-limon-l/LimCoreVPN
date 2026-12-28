#pragma once

#include <QJsonObject>
#include <QString>
#include <optional>

namespace limcore::AmneziaVpn {

/** An Amnezia vpn:// export containing an AWG client profile, as a full Xray config. */
std::optional<QJsonObject> parse(const QString &link);

}  // namespace limcore::AmneziaVpn
