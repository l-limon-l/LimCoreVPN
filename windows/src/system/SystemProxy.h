#pragma once

#include <QString>

namespace limcore::SystemProxy {

/**
 * The current user's desktop proxy (WinINet, GNOME or KDE).
 * The previous settings are saved to proxy-backup.json before they're changed, so they come
 * back even if the app was killed while connected.
 */

/** Points the system proxy at 127.0.0.1:[httpPort]. Rolls back partial changes on failure. */
bool enable(int httpPort, bool bypassLocal, const QString &exceptions);
/** Restores the last snapshot. On failure it is kept for another attempt. */
bool restore();
/** A backup left behind means the app ended without restoring (crash, power loss). */
bool hasStaleBackup();
/** The bypass list written to ProxyOverride. */
QString bypassList(bool bypassLocal, const QString &exceptions);

}  // namespace limcore::SystemProxy
