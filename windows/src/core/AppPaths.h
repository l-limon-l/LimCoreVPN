#pragma once

#include <QString>

namespace limcore::AppPaths {

/** %APPDATA%\LimCore (Linux: ~/.config/LimCore): settings, servers, traffic statistics, logs (created on first use). */
QString dataDir();
QString logsDir();
/** limcore-core.exe, wintun.dll and the geo files: LIMCORE_CORE_DIR, else resources\ next to LimCore.exe. */
QString coreDir();
QString coreExe();
/** %ProgramData%\LimCore\logs (Linux: /var/lib/limcore/logs), where the service's core writes Xray's logs. */
QString serviceLogsDir();
/** A routing profile's geo files: %APPDATA%\LimCore\geo\<id>, or the service's %ProgramData%\LimCore\geo\<id>. */
QString geoDir(const QString &profileId, bool service);
/** %ProgramFiles%\LimCore\core, the service's own copy of the core (Linux: the folder its systemd unit runs it from). */
QString serviceInstallDir();

#ifdef Q_OS_WIN
inline const QString CoreExeName = QStringLiteral("limcore-core.exe");
#else
inline const QString CoreExeName = QStringLiteral("limcore-core");
#endif

}  // namespace limcore::AppPaths
