#pragma once

#include <QString>

/**
 * LimCore in Steam's library as a "non-Steam game", so a Steam Deck's Game Mode can start it:
 * an entry in each Steam user's config/shortcuts.vdf (Steam's binary KeyValues) and the
 * library artwork beside it (config/grid: capsule, wide capsule, hero, logo). Steam reads the
 * file when it starts and writes its own copy back, so a running Steam is closed first and
 * started again afterwards (never in Game Mode, where Steam is the session).
 */
namespace limcore::SteamShortcut {

/** A native Steam with at least one user (Flatpak's Steam can't run an AppImage). */
bool available();
/** Whether every Steam user has a shortcut to [exe]. */
bool added(const QString &exe);
/** Adds (or updates) the shortcut to [exe] with its artwork; an error message or empty. Blocks for a while if Steam has to restart. */
QString add(const QString &exe);
/** Removes the shortcuts to [exe] and their artwork. */
void remove(const QString &exe);
/** Steam's id of the shortcut to [exe] (what the artwork files are named after). */
quint32 shortcutId(const QString &exe);

}  // namespace limcore::SteamShortcut
