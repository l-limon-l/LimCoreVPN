#pragma once

#include <QString>

namespace limcore::SystemProxy {

/**
 * The Windows (WinINet) system proxy of the current user: what browsers and most apps use.
 * The previous settings are saved to proxy-backup.json before they're changed, so they come
 * back even if the app was killed while connected.
 */

/** Points the system proxy at 127.0.0.1:[httpPort]. */
void enable(int httpPort, bool bypassLocal, const QString &exceptions);
/** Puts back what was there before enable(), if anything was changed. */
void restore();
/** A backup left behind means the app ended without restoring (crash, power loss). */
bool hasStaleBackup();
/** The bypass list written to ProxyOverride. */
QString bypassList(bool bypassLocal, const QString &exceptions);

}  // namespace limcore::SystemProxy
