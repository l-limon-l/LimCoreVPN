#include "core/AppPaths.h"

#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QFileInfo>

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
#ifdef Q_OS_WIN
    return made(envDir("APPDATA", QDir::homePath() + QStringLiteral("/.config")) + QStringLiteral("/LimCore"));
#else
    // APPDATA still wins: the self-test points it at a scratch copy.
    const QString config = qEnvironmentVariable("XDG_CONFIG_HOME", QDir::homePath() + QStringLiteral("/.config"));
    return made(envDir("APPDATA", config) + QStringLiteral("/LimCore"));
#endif
}

QString logsDir() { return made(dataDir() + QStringLiteral("/logs")); }

QString coreDir()
{
    const QString custom = qEnvironmentVariable("LIMCORE_CORE_DIR");
    if (!custom.isEmpty()) return QDir::cleanPath(custom);
#ifndef Q_OS_WIN
    // Installed (the AppImage): usr/share/limcore beside usr/bin.
    const QString shared = QDir::cleanPath(QCoreApplication::applicationDirPath() + QStringLiteral("/../share/limcore"));
    if (QFileInfo::exists(shared + QLatin1Char('/') + CoreExeName)) return shared;
#endif
    return QCoreApplication::applicationDirPath() + QStringLiteral("/resources");
}

QString coreExe() { return coreDir() + QLatin1Char('/') + CoreExeName; }

#ifdef Q_OS_WIN
QString serviceLogsDir() { return envDir("ProgramData", QStringLiteral("C:/ProgramData")) + QStringLiteral("/LimCore/logs"); }

QString geoDir(const QString &profileId, bool service)
{
    const QString root = service ? envDir("ProgramData", QStringLiteral("C:/ProgramData")) + QStringLiteral("/LimCore") : dataDir();
    return root + QStringLiteral("/geo/") + profileId;
}

QString serviceInstallDir() { return envDir("ProgramFiles", QStringLiteral("C:/Program Files")) + QStringLiteral("/LimCore/core"); }
#else
// The service's own folders (native/libcore/cmd/limcore-core/service_linux.go).
QString serviceLogsDir() { return QStringLiteral("/var/lib/limcore/logs"); }

QString geoDir(const QString &profileId, bool service)
{
    return (service ? QStringLiteral("/var/lib/limcore") : dataDir()) + QStringLiteral("/geo/") + profileId;
}

QString serviceInstallDir()
{
    QFile unit(QStringLiteral("/etc/systemd/system/limcore.service"));
    if (!unit.open(QIODevice::ReadOnly)) return {};
    for (const QByteArray &line : unit.readAll().split('\n')) {
        const QByteArray trimmed = line.trimmed();
        if (trimmed.startsWith("ExecStart=")) return QFileInfo(QString::fromUtf8(trimmed.mid(10)).section(QLatin1Char(' '), 0, 0)).absolutePath();
    }
    return {};
}
#endif

}  // namespace limcore::AppPaths
