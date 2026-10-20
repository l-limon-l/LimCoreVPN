#pragma once

#include <QString>

namespace limcore {

/**
 * Removes what could identify a user or their servers from logs and error messages before they
 * are sent (core/Telemetry): URLs, e-mails, UUIDs, HWIDs, public IP addresses, host names, long
 * keys and user names in home folder paths. The rules of the Kotlin Scrubber and the telemetry
 * worker's scrub.js; all three are tested against tools/telemetry/scrub-cases.json.
 */
QString scrub(const QString &text);

}  // namespace limcore
