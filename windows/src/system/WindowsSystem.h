#pragma once

#include <QString>
#include <QStringList>
#include <optional>

namespace limcore::WindowsSystem {

inline const QString AutostartArg = QStringLiteral("--autostart");

bool isAdmin();
/** Whether this is the installed LimCore.exe (not a build folder), so it can be registered with Windows. */
bool isPackaged();
/** Starts another copy of the app as administrator (UAC); true if it was launched, then this one should quit. */
bool relaunchAsAdmin(const QStringList &extraArgs = {});

bool launchAtLogin();
void setLaunchAtLogin(bool enabled);
/** Registers limcore:// links for the current user so they open this app. */
void registerUrlScheme();

/** Stable id of this Windows installation (MachineGuid). */
QString machineId();
/** "11_10.0.26300" like Happ's x-ver-os. */
QString osVersion();
/** "PC-NAME_x86_64". */
QString model();
/**
 * A running DPI bypass that catches the system's packets and sends them again itself (zapret's
 * winws, GoodbyeDPI, anything on the WinDivert driver; Linux: zapret's nfqws/tpws). Those resent
 * packets lose what the VPN set on them, so connections drop. Its name, or empty if none.
 */
QString packetInterceptor();

/** Registry helpers (HKEY_CURRENT_USER or HKEY_LOCAL_MACHINE by [machine]). */
std::optional<QString> readString(bool machine, const QString &key, const QString &name);
std::optional<int> readInt(bool machine, const QString &key, const QString &name);
bool writeString(const QString &key, const QString &name, const QString &value);
bool writeInt(const QString &key, const QString &name, int value);
void deleteValue(const QString &key, const QString &name);

}  // namespace limcore::WindowsSystem
