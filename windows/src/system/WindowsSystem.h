#pragma once

#include <QString>
#include <QStringList>
#include <optional>

// The system the app runs on. The name stays from the Windows app; on Linux the same functions
// are ../linux/src/LinuxSystem.cpp, with a few of its own below.
namespace limcore::WindowsSystem {

inline const QString AutostartArg = QStringLiteral("--autostart");

bool isAdmin();
/** This process's working set (Windows) / resident set (Linux) in bytes, 0 if unknown. */
qint64 processMemory();
/** Whether this is the installed LimCore.exe (not a build folder), so it can be registered with Windows. */
bool isPackaged();
/** Starts another copy of the app as administrator (UAC); true if it was launched, then this one should quit. */
bool relaunchAsAdmin(const QStringList &extraArgs = {});

bool launchAtLogin();
void setLaunchAtLogin(bool enabled);
/** Advertises the supported URL schemes while preserving other apps' default handlers. */
void registerUrlScheme();

/** Stable id of this Windows installation (MachineGuid; Linux: /etc/machine-id). */
QString machineId();
/** "Windows" or "Linux", as the x-device-os header names it. */
QString osName();
/** "11_10.0.26300" like Happ's x-ver-os (Linux: "steamos_3.7.13"). */
QString osVersion();
/** "PC-NAME_x86_64" (a Steam Deck: "Steam Deck_x86_64"). */
QString model();

#ifdef Q_OS_WIN

/** Optional [ok] distinguishes an absent registry value (true) from an unreadable one (false). */
std::optional<QString> readString(bool machine, const QString &key, const QString &name, bool *ok = nullptr);
std::optional<int> readInt(bool machine, const QString &key, const QString &name, bool *ok = nullptr);
bool writeString(const QString &key, const QString &name, const QString &value);
bool writeInt(const QString &key, const QString &name, int value);
bool deleteValue(const QString &key, const QString &name);

/** The graphics adapter Direct3D uses by default, empty if there is none. */
QString graphicsAdapter();
/** Whether that adapter is Windows' own CPU renderer (no graphics card, or no driver for it). */
bool softwareGraphics();
#else
/** The AppImage the app runs from ($APPIMAGE), empty when it runs from a build folder. */
QString appImage();
/** Where the installer puts the AppImage: ~/.local/share/LimCore/LimCore.AppImage. */
QString installedAppImage();
/**
 * "deb" or "rpm" when the system's package manager installed LimCore (/usr/lib/limcore, the
 * file share/limcore/package names the kind), else empty. Such a LimCore has no installer
 * window and is updated with a new package, not by swapping the AppImage.
 */
QString systemPackage();
/** What menu entries, autostart and Steam start: the installed AppImage or /usr/bin/limcore. */
QString launcher();
/** The menu entry it writes: ~/.local/share/applications/limcore.desktop. */
QString desktopEntryPath();
/** Writes the menu entry (and limcore:// links) for [appImage]; the icon goes next to it. */
bool writeDesktopEntry(const QString &appImage);
/** Running on a Steam Deck (its board, whatever the system). */
bool steamDeck();
/** Steam's Game Mode (gamescope): full screen, no tray, Steam's keyboard. */
bool gameMode();
/** Opens Steam's on-screen keyboard (Game Mode has no other). */
void showSteamKeyboard();
/** "SteamOS 3.7.13" for the logs. */
QString prettyOsName();
/** Whether the desktop uses a dark theme (KDE's colours, GNOME's color-scheme); dark if unknown. */
bool systemDark();
/** The desktop's accent colour (#RRGGBB, KDE), empty if there is none. */
QString systemAccent();
#endif

}  // namespace limcore::WindowsSystem
