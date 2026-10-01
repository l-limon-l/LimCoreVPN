#pragma once

#include "data/Models.h"

#include <optional>

namespace limcore {

/** A share link parsed into a named outbound. */
struct ParsedLink {
    QString name;
    Outbound outbound;
};

/** Parses vless://, vmess://, trojan:// and ss:// share links. */
namespace ShareLinkParser {

bool isShareLink(const QString &line);

/** Empty for unsupported or malformed links. */
std::optional<ParsedLink> parse(const QString &link);

}  // namespace ShareLinkParser

/** vless://… / vmess://… / trojan://… / ss://… for a server, so it can be shared again. */
namespace ShareLinkEncoder {
QString encode(const QString &name, const Outbound &outbound);
}

}  // namespace limcore
