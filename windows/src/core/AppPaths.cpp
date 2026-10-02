#include "core/AppPaths.h"

#include <QCoreApplication>
#include <QDir>

namespace limcore::AppPaths {

namespace {

QString envDir(const char *name, const QString &fallback)
{
    const QString value = qEnvironmentVariable(name);
    return QDir::cleanPath(value.isEmpty() ? fallback : value);
}

QString made(const QString &path)
{
    QDir().mkpath(path);
    return path;
}

}  // namespace

QString dataDir()
{
    return made(envDir("APPDATA", QDir::homePath() + QStringLiteral("/.config")) + QStringLiteral("/LimCore"));
}

QString logsDir() { return made(dataDir() + QStringLiteral("/logs")); }

QString coreDir()
{
    const QString custom = qEnvironmentVariable("LIMCORE_CORE_DIR");
    if (!custom.isEmpty()) return QDir::cleanPath(custom);
    return QCoreApplication::applicationDirPath() + QStringLiteral("/resources");
}

QString coreExe() { return coreDir() + QLatin1Char('/') + CoreExeName; }

QString serviceLogsDir() { return envDir("ProgramData", QStringLiteral("C:/ProgramData")) + QStringLiteral("/LimCore/logs"); }

QString geoDir(const QString &profileId, bool service)
{
    const QString root = service ? envDir("ProgramData", QStringLiteral("C:/ProgramData")) + QStringLiteral("/LimCore") : dataDir();
    return root + QStringLiteral("/geo/") + profileId;
}

QString serviceInstallDir() { return envDir("ProgramFiles", QStringLiteral("C:/Program Files")) + QStringLiteral("/LimCore/core"); }

}  // namespace limcore::AppPaths
