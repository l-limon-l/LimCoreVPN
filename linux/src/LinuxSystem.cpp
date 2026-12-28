// WindowsSystem's functions on Linux (the header keeps the Windows app's name).
#include "system/WindowsSystem.h"

#include "core/AppLog.h"

#include <QColor>
#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QHash>
#include <QProcess>
#include <QSaveFile>
#include <QStandardPaths>
#include <QSysInfo>

#include <optional>
#include <unistd.h>

namespace limcore::WindowsSystem {

namespace {

QString home() { return QDir::homePath(); }

QString dataHome() { return qEnvironmentVariable("XDG_DATA_HOME", home() + QStringLiteral("/.local/share")); }

QString configHome() { return qEnvironmentVariable("XDG_CONFIG_HOME", home() + QStringLiteral("/.config")); }

QString autostartPath() { return configHome() + QStringLiteral("/autostart/limcore.desktop"); }

QString readTrimmed(const QString &path)
{
    QFile f(path);
    if (!f.open(QIODevice::ReadOnly)) return {};
    return QString::fromUtf8(f.readAll()).trimmed();
}

QHash<QString, QString> osRelease()
{
    QHash<QString, QString> values;
    for (const char *path : {"/etc/os-release", "/usr/lib/os-release"}) {
        const QString text = readTrimmed(QString::fromLatin1(path));
        if (text.isEmpty()) continue;
        for (const QString &line : text.split(QLatin1Char('\n'))) {
            const qsizetype eq = line.indexOf(QLatin1Char('='));
            if (eq <= 0) continue;
            QString value = line.mid(eq + 1).trimmed();
            if (value.size() >= 2 && (value.startsWith(QLatin1Char('"')) || value.startsWith(QLatin1Char('\''))))
                value = value.mid(1, value.size() - 2);
            values.insert(line.left(eq).trimmed(), value);
        }
        break;
    }
    return values;
}

bool writeText(const QString &path, const QString &text, bool executable = false)
{
    QDir().mkpath(QFileInfo(path).absolutePath());
    QSaveFile f(path);
    if (!f.open(QIODevice::WriteOnly)) return false;
    f.write(text.toUtf8());
    if (!f.commit()) return false;
    if (executable) QFile::setPermissions(path, QFile::permissions(path) | QFile::ExeOwner | QFile::ExeGroup | QFile::ExeOther);
    return true;
}

/** A path as a desktop entry's Exec wants it. */
QString execQuoted(const QString &path)
{
    QString escaped = path;
    for (const char *c : {"\\", "\"", "`", "$"}) escaped.replace(QLatin1String(c), QLatin1Char('\\') + QLatin1String(c));
    return QLatin1Char('"') + escaped + QLatin1Char('"');
}

/** The icon as a file: Plasma's desktop doesn't find a theme name in the user's own icons. */
QString iconPath() { return dataHome() + QStringLiteral("/icons/hicolor/256x256/apps/limcore.png"); }

const QString LinkTypes = QStringLiteral("MimeType=x-scheme-handler/limcore;x-scheme-handler/happ;x-scheme-handler/incy;\n");

QString entry(const QString &appImage, const QString &extraArgs, bool withActions)
{
    QString text = QStringLiteral(
                       "[Desktop Entry]\n"
                       "Type=Application\n"
                       "Name=LimCore\n"
                       "GenericName=VPN\n"
                       "GenericName[ru]=VPN\n"
                       "Comment=Xray VPN client\n"
                       "Comment[ru]=VPN-клиент на Xray\n"
                       "Exec=%1 %2\n"
                       "Icon=%3\n"
                       "Terminal=false\n"
                       "Categories=Network;\n"
                       "Keywords=vpn;proxy;xray;vless;\n"
                       "StartupWMClass=limcore\n")
                       .arg(execQuoted(appImage), extraArgs, iconPath());
    if (withActions) {
        text += LinkTypes;
        text += QStringLiteral("Actions=Uninstall;\n\n"
                               "[Desktop Action Uninstall]\n"
                               "Name=Uninstall LimCore\n"
                               "Name[ru]=Удалить LimCore\n"
                               "Exec=%1 --uninstall\n")
                    .arg(execQuoted(appImage));
    }
    return text;
}

bool saveDesktopEntry(const QString &text)
{
    if (!writeText(desktopEntryPath(), text, true)) {
        AppLog::e(QStringLiteral("url scheme: can't write ") + desktopEntryPath(), AppLog::Tag::Init);
        return false;
    }
    QProcess::startDetached(QStringLiteral("update-desktop-database"), {QFileInfo(desktopEntryPath()).absolutePath()});
    return true;
}

}  // namespace

QString appImage() { return qEnvironmentVariable("APPIMAGE"); }

QString installedAppImage() { return dataHome() + QStringLiteral("/LimCore/LimCore.AppImage"); }

QString systemPackage()
{
    static const QString kind = [] {
        if (!appImage().isEmpty()) return QString();
        // Written by linux/packages.sh next to the core: share/limcore beside bin.
        return readTrimmed(QCoreApplication::applicationDirPath() + QStringLiteral("/../share/limcore/package"));
    }();
    return kind;
}

QString launcher() { return systemPackage().isEmpty() ? installedAppImage() : QStringLiteral("/usr/bin/limcore"); }

QString desktopEntryPath() { return dataHome() + QStringLiteral("/applications/limcore.desktop"); }

bool writeDesktopEntry(const QString &image)
{
    // The icon the entry names, in the user's hicolor theme.
    const QString icon = iconPath();
    QDir().mkpath(QFileInfo(icon).absolutePath());
    QFile::remove(icon);
    QFile::copy(QStringLiteral(":/qt/qml/LimCore/resources/limcore.png"), icon);
    QFile::setPermissions(icon, QFile::ReadOwner | QFile::WriteOwner | QFile::ReadGroup | QFile::ReadOther);
    if (!saveDesktopEntry(entry(image, QStringLiteral("%u"), true))) return false;
    // Advertise Happ and Incy as alternatives, leaving their defaults to the user.
    QProcess::startDetached(QStringLiteral("xdg-mime"), {QStringLiteral("default"), QStringLiteral("limcore.desktop"), QStringLiteral("x-scheme-handler/limcore")});
    return true;
}

bool isAdmin()
{
    static const bool root = geteuid() == 0;
    return root;
}

bool isPackaged()
{
    if (!systemPackage().isEmpty()) return true;
    const QString image = appImage();
    return !image.isEmpty() && QFileInfo(image).canonicalFilePath() == QFileInfo(installedAppImage()).canonicalFilePath();
}

bool relaunchAsAdmin(const QStringList &)
{
    // The app never runs as root on Linux: TUN goes through the service.
    return false;
}

bool launchAtLogin() { return QFile::exists(autostartPath()); }

void setLaunchAtLogin(bool enabled)
{
    if (!enabled) {
        QFile::remove(autostartPath());
        return;
    }
    if (!isPackaged()) return;
    if (!writeText(autostartPath(), entry(launcher(), AutostartArg, false)))
        AppLog::e(QStringLiteral("autostart: can't write ") + autostartPath(), AppLog::Tag::Init);
}

void registerUrlScheme()
{
    // The installer writes the entry; an entry pointing elsewhere (the file was moved) is fixed here.
    // A package brings its own in /usr/share/applications.
    if (!isPackaged() || !systemPackage().isEmpty()) return;
    QFile f(desktopEntryPath());
    if (f.open(QIODevice::ReadOnly)) {
        QString text = QString::fromUtf8(f.readAll());
        if (text.contains(execQuoted(installedAppImage()))) {
            // In-place AppImage updates skip Setup. Preserve custom menu fields and default apps.
            const QString previous = QStringLiteral("MimeType=x-scheme-handler/limcore;\n");
            if (text.contains(previous)) saveDesktopEntry(text.replace(previous, LinkTypes));
            return;
        }
    }
    writeDesktopEntry(installedAppImage());
}

QString machineId()
{
    static const QString id = [] {
        QString value = readTrimmed(QStringLiteral("/etc/machine-id"));
        if (value.isEmpty()) value = readTrimmed(QStringLiteral("/var/lib/dbus/machine-id"));
        if (value.isEmpty()) value = qEnvironmentVariable("USER") + QSysInfo::machineHostName();
        return value;
    }();
    return id;
}

QString osName() { return QStringLiteral("Linux"); }

QString osVersion()
{
    const auto release = osRelease();
    const QString id = release.value(QStringLiteral("ID"), QStringLiteral("linux"));
    QString version = release.value(QStringLiteral("VERSION_ID"));
    if (version.isEmpty()) version = release.value(QStringLiteral("BUILD_ID"));
    if (version.isEmpty()) version = QSysInfo::kernelVersion().section(QLatin1Char('-'), 0, 0);
    return id + QLatin1Char('_') + version;
}

QString prettyOsName()
{
    const auto release = osRelease();
    const QString name = release.value(QStringLiteral("PRETTY_NAME"), release.value(QStringLiteral("NAME"), QStringLiteral("Linux")));
    return name + QStringLiteral(", kernel ") + QSysInfo::kernelVersion();
}

bool steamDeck()
{
    static const bool deck = [] {
        const QString vendor = readTrimmed(QStringLiteral("/sys/class/dmi/id/board_vendor"));
        const QString board = readTrimmed(QStringLiteral("/sys/class/dmi/id/board_name"));
        return vendor == QLatin1String("Valve") && (board == QLatin1String("Jupiter") || board == QLatin1String("Galileo"));
    }();
    return deck;
}

QString model()
{
    const QString arch = QSysInfo::currentCpuArchitecture() == QLatin1String("arm64") ? QStringLiteral("arm64") : QStringLiteral("x86_64");
    const QString name = steamDeck() ? QStringLiteral("Steam Deck") : QSysInfo::machineHostName();
    return (name.isEmpty() ? QStringLiteral("PC") : name) + QLatin1Char('_') + arch;
}

bool gameMode()
{
    static const bool game = qEnvironmentVariable("XDG_CURRENT_DESKTOP").contains(QLatin1String("gamescope"), Qt::CaseInsensitive)
        || !qEnvironmentVariableIsEmpty("GAMESCOPE_WAYLAND_DISPLAY") || qEnvironmentVariable("SteamGamepadUI") == QLatin1String("1")
        || qEnvironmentVariable("LIMCORE_GAME_MODE") == QLatin1String("1");
    return game;
}

void showSteamKeyboard()
{
    if (!gameMode()) return;
    // Steam hands its own links to the running client.
    if (!QStandardPaths::findExecutable(QStringLiteral("steam")).isEmpty())
        QProcess::startDetached(QStringLiteral("steam"), {QStringLiteral("steam://open/keyboard")});
    else
        QProcess::startDetached(QStringLiteral("xdg-open"), {QStringLiteral("steam://open/keyboard")});
}

}  // namespace limcore::WindowsSystem

namespace limcore::WindowsSystem {

namespace {

/** A key of KDE's kdeglobals ("[Colors:Window]" group, "BackgroundNormal" key). */
QString kdeGlobal(const QString &group, const QString &key)
{
    QFile f(configHome() + QStringLiteral("/kdeglobals"));
    if (!f.open(QIODevice::ReadOnly)) return {};
    QString current;
    for (const QString &raw : QString::fromUtf8(f.readAll()).split(QLatin1Char('\n'))) {
        const QString line = raw.trimmed();
        if (line.startsWith(QLatin1Char('['))) {
            current = line.mid(1, line.size() - 2);
            continue;
        }
        if (current == group && line.section(QLatin1Char('='), 0, 0).trimmed() == key) return line.section(QLatin1Char('='), 1).trimmed();
    }
    return {};
}

std::optional<QColor> rgb(const QString &value)
{
    const QStringList parts = value.split(QLatin1Char(','));
    if (parts.size() < 3) return std::nullopt;
    return QColor(parts[0].toInt(), parts[1].toInt(), parts[2].toInt());
}

}  // namespace

bool systemDark()
{
    if (const auto window = rgb(kdeGlobal(QStringLiteral("Colors:Window"), QStringLiteral("BackgroundNormal")))) return window->lightness() < 128;
    QProcess p;
    p.start(QStringLiteral("gsettings"), {QStringLiteral("get"), QStringLiteral("org.gnome.desktop.interface"), QStringLiteral("color-scheme")});
    if (p.waitForFinished(2000) && p.exitCode() == 0) {
        const QByteArray scheme = p.readAllStandardOutput();
        if (scheme.contains("dark")) return true;
        if (scheme.contains("light")) return false;
    }
    return true;
}

QString systemAccent()
{
    auto accent = rgb(kdeGlobal(QStringLiteral("General"), QStringLiteral("AccentColor")));
    if (!accent) accent = rgb(kdeGlobal(QStringLiteral("Colors:Selection"), QStringLiteral("BackgroundNormal")));
    return accent ? accent->name(QColor::HexRgb).toUpper() : QString();
}

}  // namespace limcore::WindowsSystem

namespace limcore::WindowsSystem {

qint64 processMemory()
{
    QFile statm(QStringLiteral("/proc/self/statm"));
    if (!statm.open(QIODevice::ReadOnly)) return 0;
    const QList<QByteArray> fields = statm.readAll().split(' ');
    if (fields.size() < 2) return 0;
    return fields.at(1).toLongLong() * sysconf(_SC_PAGESIZE);
}

}  // namespace limcore::WindowsSystem
