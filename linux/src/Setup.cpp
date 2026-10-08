// The installer on Linux, in the same window as on Windows (qml/setup/SetupWindow.qml). The
// AppImage is the installer: started from anywhere but ~/.local/share/LimCore, it opens this.
// Installing copies the AppImage there, writes the menu entry (limcore:// links too), the
// desktop shortcut and, if asked, the Steam shortcut with its artwork, then sets up the service
// (pkexec asks for the password once). Nothing outside the user's home but the service.
// LimCore.AppImage --uninstall (the menu entry's action) removes it all again.
#include "app/Setup.h"

#include "SteamShortcut.h"
#include "core/AppPaths.h"
#include "core/Lang.h"
#include "core/ServiceManager.h"
#include "system/SingleInstance.h"
#include "system/WindowsSystem.h"

#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QLocalSocket>
#include <QProcess>
#include <QSaveFile>
#include <QStandardPaths>
#include <QThread>
#include <QWindow>

#include <csignal>
#include <cstdio>
#include <unistd.h>

namespace limcore {

namespace {

QString versionFile() { return QFileInfo(WindowsSystem::installedAppImage()).absolutePath() + QStringLiteral("/version"); }

QString desktopShortcutPath()
{
    QString desktop = QStandardPaths::writableLocation(QStandardPaths::DesktopLocation);
    if (desktop.isEmpty()) desktop = QDir::homePath() + QStringLiteral("/Desktop");
    return desktop + QStringLiteral("/LimCore.desktop");
}

/** The environment for programs this starts: none of the AppImage's own variables. */
QProcessEnvironment cleanEnvironment()
{
    QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
    for (const char *name : {"APPIMAGE", "APPDIR", "ARGV0", "OWD", "LD_LIBRARY_PATH", "QT_PLUGIN_PATH", "QML_IMPORT_PATH", "QML2_IMPORT_PATH",
                             "QT_QPA_PLATFORM_PLUGIN_PATH"})
        env.remove(QLatin1String(name));
    return env;
}

/** Runs [program] and waits; its exit code, or -1. */
int run(const QString &program, const QStringList &args, QString *output = nullptr, int timeoutMs = 600'000)
{
    QProcess p;
    p.setProcessEnvironment(cleanEnvironment());
    p.setProcessChannelMode(QProcess::MergedChannels);
    p.start(program, args);
    if (!p.waitForStarted(10'000)) return -1;
    p.waitForFinished(timeoutMs);
    if (output) *output = QString::fromUtf8(p.readAll()).trimmed();
    return p.exitStatus() == QProcess::NormalExit ? p.exitCode() : -1;
}

/** The running LimCore apps of this user, but not this process. */
QList<pid_t> runningApps()
{
    QList<pid_t> pids;
    const pid_t self = getpid();
    for (const QString &pid : QDir(QStringLiteral("/proc")).entryList(QDir::Dirs)) {
        bool numeric = false;
        const pid_t n = pid_t(pid.toInt(&numeric));
        if (!numeric || n == self) continue;
        QFile comm(QStringLiteral("/proc/%1/comm").arg(pid));
        if (!comm.open(QIODevice::ReadOnly) || comm.readAll().trimmed() != "limcore") continue;
        if (QFileInfo(QStringLiteral("/proc/%1").arg(pid)).ownerId() != getuid()) continue;
        pids << n;
    }
    return pids;
}

/** Asks a running LimCore to quit (it hands over the tunnel to the service), then makes sure. */
void stopApp()
{
    SingleInstance::forwardToRunning({QStringLiteral("--quit")});
    for (int i = 0; i < 30 && !runningApps().isEmpty(); ++i) QThread::msleep(100);
    for (pid_t pid : runningApps()) kill(pid, SIGTERM);
    for (int i = 0; i < 30 && !runningApps().isEmpty(); ++i) QThread::msleep(100);
    for (pid_t pid : runningApps()) kill(pid, SIGKILL);
}

bool writeText(const QString &path, const QByteArray &text)
{
    QDir().mkpath(QFileInfo(path).absolutePath());
    QSaveFile f(path);
    if (!f.open(QIODevice::WriteOnly)) return false;
    f.write(text);
    return f.commit();
}

/** The service's core files out of the AppImage's mount (root can't read that) into a folder of the user's. */
QString stageCore()
{
    const QString dir = AppPaths::dataDir() + QStringLiteral("/service-setup");
    QDir(dir).removeRecursively();
    QDir().mkpath(dir);
    for (const QString &name : {AppPaths::CoreExeName, QStringLiteral("geoip.dat"), QStringLiteral("geosite.dat")})
        if (!QFile::copy(AppPaths::coreDir() + QLatin1Char('/') + name, dir + QLatin1Char('/') + name)) return {};
    QFile::setPermissions(dir + QLatin1Char('/') + AppPaths::CoreExeName, QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner | QFile::ReadGroup
                                                                               | QFile::ExeGroup | QFile::ReadOther | QFile::ExeOther);
    return dir;
}

QString pkexecHint(int code)
{
    using Lang::t;
    if (WindowsSystem::gameMode())
        return t(QStringLiteral("Служба не установлена: в игровом режиме пароль не запросить. Установите её в режиме рабочего стола."),
                 QStringLiteral("The service isn't installed: Game Mode can't ask for a password. Install it in Desktop Mode."));
    if (code == 126)
        return t(QStringLiteral("Служба для режима TUN не установлена: пароль не введён. На Steam Deck его сначала задают в Konsole командой passwd."),
                 QStringLiteral("The TUN service isn't installed: no password given. On a Steam Deck set one first in Konsole with passwd."));
    return t(QStringLiteral("Служба для режима TUN не установлена. Её можно установить из приложения."),
             QStringLiteral("The TUN service isn't installed. You can install it from the app."));
}

}  // namespace

Setup::Setup(const QStringList &args, QObject *parent)
    : QObject(parent)
    , m_settings(std::make_unique<Settings>(AppPaths::dataDir() + QStringLiteral("/settings.json")))
{
    m_verySilent = args.contains(QStringLiteral("--verysilent"));
    m_silent = m_verySilent || args.contains(QStringLiteral("--silent"));
    m_uninstalling = args.contains(QStringLiteral("--uninstall"));
    Lang::setRussian(Lang::russianFor(m_settings->text(QStringLiteral("language"))));
    m_settings->insert(QStringLiteral("theme"), QStringLiteral("SYSTEM"));
    m_settings->insert(QStringLiteral("theme_colors"), QString());

    m_installDir = QFileInfo(WindowsSystem::installedAppImage()).absolutePath();
    if (QFile::exists(WindowsSystem::installedAppImage())) {
        QFile f(versionFile());
        m_installedVersion = f.open(QIODevice::ReadOnly) ? QString::fromUtf8(f.readAll()).trimmed() : QStringLiteral("?");
        m_desktopShortcut = QFile::exists(desktopShortcutPath());
        m_startMenuShortcut = QFile::exists(WindowsSystem::desktopEntryPath());
    }
    m_steamAvailable = SteamShortcut::available() && !WindowsSystem::gameMode();
    // A Steam Deck wants LimCore in Game Mode; elsewhere it's the user's call.
    m_steamShortcut = m_steamAvailable
        && (m_installedVersion.isEmpty() ? WindowsSystem::steamDeck() : SteamShortcut::added(WindowsSystem::installedAppImage()));
}

Setup::~Setup() = default;

QString Setup::version() const { return QStringLiteral(LIMCORE_VERSION); }

bool Setup::systemDark() const { return WindowsSystem::systemDark(); }

QString Setup::systemAccent() const { return WindowsSystem::systemAccent(); }

void Setup::setDarkTitleBar(QWindow *, bool) {}

void Setup::chooseFolder() {}

void Setup::install()
{
    if (m_state == QLatin1String("installing")) return;
    m_state = QStringLiteral("installing");
    m_error.clear();
    m_notice.clear();
    emit stateChanged();
    setProgress(0, Lang::t(QStringLiteral("Подготовка…"), QStringLiteral("Getting ready…")));
    QThread *thread = QThread::create([this] {
        const QString error = m_uninstalling ? removal() : work();
        QMetaObject::invokeMethod(this, [this, error] { finish(error); }, Qt::QueuedConnection);
    });
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

int Setup::runQuietly()
{
    if (!work().isEmpty()) return 1;
    launch();
    return 0;
}

void Setup::setProgress(double progress, const QString &status)
{
    if (QThread::currentThread() != thread()) {
        QMetaObject::invokeMethod(this, [this, progress, status] { setProgress(progress, status); }, Qt::QueuedConnection);
        return;
    }
    m_progress = progress;
    if (!status.isEmpty()) m_status = status;
    emit progressChanged();
}

void Setup::finish(const QString &error)
{
    m_error = error;
    m_state = error.isEmpty() ? QStringLiteral("done") : QStringLiteral("failed");
    if (error.isEmpty()) setProgress(1, Lang::t(QStringLiteral("Готово"), QStringLiteral("Done")));
    emit stateChanged();
}

void Setup::launch()
{
    QProcess p;
    p.setProcessEnvironment(cleanEnvironment());
    p.setProgram(WindowsSystem::installedAppImage());
    p.setWorkingDirectory(QDir::homePath());
    p.startDetached();
}

bool Setup::appWindowShown() const
{
    QLocalSocket socket;
    socket.connectToServer(QStringLiteral("limcore-app-") + qEnvironmentVariable("USERNAME", qEnvironmentVariable("USER")));
    return socket.waitForConnected(50);
}

void Setup::prepareWindow(QWindow *) {}

void Setup::quit() { QCoreApplication::exit(m_state == QLatin1String("failed") ? 1 : 0); }

QString Setup::work()
{
    using Lang::t;
    const QString source = WindowsSystem::appImage();
    const QString target = WindowsSystem::installedAppImage();
    if (source.isEmpty()) return t(QStringLiteral("Установщик запускается из файла AppImage"), QStringLiteral("The installer runs from the AppImage file"));
    if (!QDir().mkpath(m_installDir)) return t(QStringLiteral("Не удалось создать папку %1"), QStringLiteral("Can't create the folder %1")).arg(m_installDir);

    setProgress(0.03, t(QStringLiteral("Закрываем LimCore…"), QStringLiteral("Closing LimCore…")));
    stopApp();

    // The AppImage, in chunks for the ring; a running copy keeps its old file open meanwhile.
    const QString copying = t(QStringLiteral("Копируем файлы…"), QStringLiteral("Copying files…"));
    if (QFileInfo(source).canonicalFilePath() != QFileInfo(target).canonicalFilePath()) {
        QFile in(source);
        QFile out(target + QStringLiteral(".part"));
        if (!in.open(QIODevice::ReadOnly) || !out.open(QIODevice::WriteOnly | QIODevice::Truncate))
            return t(QStringLiteral("Не удалось записать %1"), QStringLiteral("Can't write %1")).arg(target);
        const qint64 total = qMax<qint64>(in.size(), 1);
        qint64 done = 0;
        QByteArray chunk;
        while (!(chunk = in.read(1 << 20)).isEmpty()) {
            if (out.write(chunk) != chunk.size()) return t(QStringLiteral("Не удалось записать %1"), QStringLiteral("Can't write %1")).arg(target);
            done += chunk.size();
            setProgress(0.05 + 0.6 * done / total, copying);
        }
        out.close();
        QFile::setPermissions(out.fileName(), QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner | QFile::ReadGroup | QFile::ExeGroup
                                                  | QFile::ReadOther | QFile::ExeOther);
        if (::rename(QFile::encodeName(out.fileName()).constData(), QFile::encodeName(target).constData()) != 0)
            return t(QStringLiteral("Не удалось записать %1"), QStringLiteral("Can't write %1")).arg(target);
    }
    writeText(versionFile(), version().toUtf8());

    setProgress(0.68, t(QStringLiteral("Создаём ярлыки…"), QStringLiteral("Making shortcuts…")));
    if (m_startMenuShortcut) WindowsSystem::writeDesktopEntry(target);
    else QFile::remove(WindowsSystem::desktopEntryPath());
    if (m_desktopShortcut) {
        // The menu entry's copy; KDE opens a desktop file only if it may be run.
        if (!m_startMenuShortcut) WindowsSystem::writeDesktopEntry(target);
        QFile::remove(desktopShortcutPath());
        QDir().mkpath(QFileInfo(desktopShortcutPath()).absolutePath());
        QFile::copy(WindowsSystem::desktopEntryPath(), desktopShortcutPath());
        QFile::setPermissions(desktopShortcutPath(), QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner | QFile::ReadGroup | QFile::ReadOther);
        run(QStringLiteral("gio"), {QStringLiteral("set"), desktopShortcutPath(), QStringLiteral("metadata::trusted"), QStringLiteral("true")}, nullptr, 5000);
        if (!m_startMenuShortcut) QFile::remove(WindowsSystem::desktopEntryPath());
    } else {
        QFile::remove(desktopShortcutPath());
    }
    if (m_steamAvailable) {
        if (m_steamShortcut) {
            setProgress(0.74, t(QStringLiteral("Добавляем LimCore в Steam…"), QStringLiteral("Adding LimCore to Steam…")));
            const QString error = SteamShortcut::add(target);
            if (!error.isEmpty()) m_notice = error;
        } else {
            SteamShortcut::remove(target);
        }
    }

    // The service (as on Windows): copies the core into a root-owned folder and starts the unit.
    if (!ServiceManager::isInstalled() || ServiceManager::isOutdated()) {
        setProgress(0.82, t(QStringLiteral("Устанавливаем службу LimCore…"), QStringLiteral("Installing the LimCore service…")));
        const QString staged = stageCore();
        const QString pkexec = QStandardPaths::findExecutable(QStringLiteral("pkexec"));
        if (staged.isEmpty() || pkexec.isEmpty()) {
            m_notice = pkexecHint(-1);
        } else {
            QString output;
            const int code = run(pkexec, {staged + QLatin1Char('/') + AppPaths::CoreExeName, QStringLiteral("-install"), staged, QString::number(getuid())},
                                 &output);
            if (code != 0) m_notice = pkexecHint(code);
        }
        QDir(staged).removeRecursively();
    }

    if (m_resetSettings && !m_silent) {
        QFile::remove(AppPaths::dataDir() + QStringLiteral("/settings.json"));
        QDir(AppPaths::dataDir() + QStringLiteral("/logs")).removeRecursively();
    }
    setProgress(0.99, QString());
    return {};
}

QString Setup::removal()
{
    using Lang::t;
    const QString data = AppPaths::dataDir();
    const QString image = WindowsSystem::installedAppImage();

    setProgress(0.05, t(QStringLiteral("Закрываем LimCore…"), QStringLiteral("Closing LimCore…")));
    stopApp();
    if (ServiceManager::isInstalled()) {
        setProgress(0.15, t(QStringLiteral("Удаляем службу LimCore…"), QStringLiteral("Removing the LimCore service…")));
        const QString core = AppPaths::serviceInstallDir() + QLatin1Char('/') + AppPaths::CoreExeName;
        const QString pkexec = QStandardPaths::findExecutable(QStringLiteral("pkexec"));
        if (!pkexec.isEmpty() && QFile::exists(core)) run(pkexec, {core, QStringLiteral("-uninstall")});
    }
    setProgress(0.45, t(QStringLiteral("Удаляем ярлыки…"), QStringLiteral("Removing shortcuts…")));
    SteamShortcut::remove(image);
    QFile::remove(WindowsSystem::desktopEntryPath());
    QFile::remove(desktopShortcutPath());
    WindowsSystem::setLaunchAtLogin(false);
    QFile::remove(qEnvironmentVariable("XDG_DATA_HOME", QDir::homePath() + QStringLiteral("/.local/share"))
                  + QStringLiteral("/icons/hicolor/256x256/apps/limcore.png"));
    run(QStringLiteral("update-desktop-database"), {QFileInfo(WindowsSystem::desktopEntryPath()).absolutePath()}, nullptr, 5000);

    setProgress(0.7, t(QStringLiteral("Удаляем файлы…"), QStringLiteral("Removing files…")));
    // This process runs from the AppImage; its mount stays until it exits.
    QDir(QFileInfo(image).absolutePath()).removeRecursively();
    if (m_removeData) {
        setProgress(0.9, t(QStringLiteral("Удаляем подписки и настройки…"), QStringLiteral("Removing subscriptions and settings…")));
        QDir(data).removeRecursively();
    }
    setProgress(0.99, QString());
    if (QFile::exists(image)) return t(QStringLiteral("Не все файлы удалось удалить: %1"), QStringLiteral("Some files couldn't be removed: %1")).arg(image);
    return {};
}

}  // namespace limcore
