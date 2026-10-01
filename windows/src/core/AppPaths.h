#pragma once

#include <QString>

namespace limcore::AppPaths {

/** %APPDATA%\LimCore: settings, servers, traffic statistics, logs (created on first use). */
QString dataDir();
QString logsDir();
/** limcore-core.exe, wintun.dll and the geo files: LIMCORE_CORE_DIR, else resources\ next to LimCore.exe. */
QString coreDir();
QString coreExe();
/** %ProgramData%\LimCore\logs, where the service's core writes Xray's logs. */
QString serviceLogsDir();
/** %ProgramFiles%\LimCore\core, the service's own copy of the core. */
QString serviceInstallDir();

inline const QString CoreExeName = QStringLiteral("limcore-core.exe");

}  // namespace limcore::AppPaths
