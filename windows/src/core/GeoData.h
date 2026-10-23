#pragma once

#include <QByteArray>
#include <QSet>
#include <QString>
#include <QStringList>
#include <optional>

namespace limcore::GeoData {

/**
 * The country codes (tags) of a v2ray geoip.dat / geosite.dat: both are protobuf lists
 * (GeoIPList / GeoSiteList) of repeated entries in field 1, each entry a message whose field 1
 * is the code string and field 2 its repeated CIDR / Domain messages. Empty with [error] set
 * when the data isn't such a list (truncated, an HTML page, an empty file).
 */
std::optional<QStringList> codes(const QByteArray &data, QString *error = nullptr);
/** codes() of a file. */
std::optional<QStringList> readFile(const QString &path, QString *error = nullptr);
/**
 * The tags of a file lower-cased, for dropping rules the file lacks; empty if it can't be read.
 * Kept per path while its size and time stay the same (the files are a few megabytes).
 */
std::optional<QSet<QString>> tagSet(const QString &path);

/** A tiny list with these codes (one entry each, an empty field 2): tests and the self-test. */
QByteArray make(const QStringList &codes);

}  // namespace limcore::GeoData
