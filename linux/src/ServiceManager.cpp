// The LimCore service on Linux: the systemd unit limcore.service (limcore-core -service as
// root, native/libcore/cmd/limcore-core/service_linux.go), installed and removed through
// pkexec, which asks for the user's password once.
#include "core/ServiceManager.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"
#include "core/CoreClient.h"
#include "core/Lang.h"
#include "system/WindowsSystem.h"

#include <QCryptographicHash>
#include <QDir>
#include <QFile>
#include <QProcess>
#include <QStandardPaths>

#include <unistd.h>

namespace limcore {

namespace {

const QString UnitPath = QStringLiteral("/etc/systemd/system/limcore.service");

QByteArray sha256(const QString &path)
{
    QFile f(path);
    if (!f.open(QIODevice::ReadOnly)) return {};
    QCryptographicHash hash(QCryptographicHash::Sha256);
    hash.addData(&f);
    return hash.result();
}

/**
 * A copy of the core files root can read: the AppImage's own folder is a FUSE mount only its
 * user may open, root included.
 */
QString stageCore(QString &error)
{
    const QString dir = AppPaths::dataDir() + QStringLiteral("/service-setup");
    QDir(dir).removeRecursively();
    QDir().mkpath(dir);
    for (const QString &name : {AppPaths::CoreExeName, QStringLiteral("geoip.dat"), QStringLiteral("geosite.dat")}) {
        const QString from = AppPaths::coreDir() + QLatin1Char('/') + name;
        const QString to = dir + QLatin1Char('/') + name;
        if (!QFile::copy(from, to)) {
            error = QStringLiteral("can't copy ") + from;
            return {};
        }
    }
    QFile::setPermissions(dir + QLatin1Char('/') + AppPaths::CoreExeName,
                          QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner | QFile::ReadGroup | QFile::ExeGroup | QFile::ReadOther | QFile::ExeOther);
    return dir;
}

}  // namespace

ServiceManager::ServiceManager(CoreClient *core, QObject *parent) : QObject(parent), m_core(core) {}

bool ServiceManager::isInstalled() { return QFile::exists(UnitPath); }

bool ServiceManager::isOutdated()
{
    const QString dir = AppPaths::serviceInstallDir();
    if (dir.isEmpty()) return false;
    const QString installed = dir + QLatin1Char('/') + AppPaths::CoreExeName;
    const QString bundled = AppPaths::coreExe();
    if (!QFile::exists(installed) || !QFile::exists(bundled)) return false;
    return sha256(installed) != sha256(bundled);
}

void ServiceManager::setState(State state)
{
    if (state == m_state) return;
    m_state = state;
    emit stateChanged();
}

void ServiceManager::setBusy(bool busy)
{
    if (busy == m_busy) return;
    m_busy = busy;
    emit busyChanged();
}

void ServiceManager::refresh()
{
    if (!isInstalled()) {
        m_core->useService(false);
        setState(State::NotInstalled);
        return;
    }
    m_core->pingService(3'000, [this](bool reachable) {
        m_core->useService(reachable);
        setState(!reachable ? State::Stopped : isOutdated() ? State::NeedsUpdate : State::Running);
    });
}

void ServiceManager::install()
{
    if (m_busy) return;
    setBusy(true);
    QString error;
    const QString dir = stageCore(error);
    if (dir.isEmpty()) {
        AppLog::e(QStringLiteral("service install: ") + error, AppLog::Tag::Service);
        m_lastError = error;
        setBusy(false);
        emit finished(false);
        return;
    }
    runElevated(dir + QLatin1Char('/') + AppPaths::CoreExeName + QStringLiteral("\n-install\n") + dir + QLatin1Char('\n') + QString::number(getuid()),
                [this, dir](int code) {
                    const bool ok = code == 0;
                    QDir(dir).removeRecursively();
                    setBusy(false);
                    refresh();
                    emit finished(ok);
                });
}

void ServiceManager::uninstall()
{
    if (m_busy) return;
    const QString dir = AppPaths::serviceInstallDir();
    if (dir.isEmpty()) {
        refresh();
        emit finished(true);
        return;
    }
    setBusy(true);
    runElevated(dir + QLatin1Char('/') + AppPaths::CoreExeName + QStringLiteral("\n-uninstall"), [this](int code) {
        const bool ok = code == 0;
        setBusy(false);
        refresh();
        emit finished(ok);
    });
}

void ServiceManager::reset()
{
    if (m_busy) return;
    const QString dir = AppPaths::serviceInstallDir();
    if (dir.isEmpty()) return emit resetFinished(ResetOutcome::Failed);
    setBusy(true);
    runElevated(dir + QLatin1Char('/') + AppPaths::CoreExeName + QStringLiteral("\n-reset"), [this](int code) {
        setBusy(false);
        refresh();
        emit resetFinished(code == 0 ? ResetOutcome::Done : code == 2 ? ResetOutcome::Forced : code < 0 ? ResetOutcome::Refused : ResetOutcome::Failed);
    });
}

void ServiceManager::runElevated(const QString &args, std::function<void(int)> done)
{
    using Lang::t;
    m_lastError.clear();
    const QStringList command = args.split(QLatin1Char('\n'));
    const QString pkexec = QStandardPaths::findExecutable(QStringLiteral("pkexec"));
    if (pkexec.isEmpty()) {
        m_lastError = t(QStringLiteral("Нет pkexec (polkit): установите службу из терминала: sudo \"%1\" %2"),
                        QStringLiteral("No pkexec (polkit): install the service from a terminal: sudo \"%1\" %2"))
                          .arg(command.value(0), command.mid(1).join(QLatin1Char(' ')));
        QMetaObject::invokeMethod(this, [done] { done(-1); }, Qt::QueuedConnection);
        return;
    }
    auto *process = new QProcess(this);
    process->setProcessChannelMode(QProcess::MergedChannels);
    connect(process, &QProcess::finished, this, [this, process, command, done](int code, QProcess::ExitStatus status) {
        using Lang::t;
        const QString output = QString::fromUtf8(process->readAll()).trimmed();
        process->deleteLater();
        const bool ok = status == QProcess::NormalExit && code == 0;
        AppLog::i(command.value(1) + QStringLiteral(": exit code %1%2").arg(code).arg(output.isEmpty() ? QString() : QStringLiteral(", ") + output),
                  AppLog::Tag::Service);
        if (ok) return done(0);
        if (WindowsSystem::gameMode()) {
            // Game Mode runs no polkit agent: nothing can ask for the password there.
            m_lastError = t(QStringLiteral("В игровом режиме пароль не запросить: установите службу в режиме рабочего стола"),
                            QStringLiteral("Game Mode can't ask for a password: install the service in Desktop Mode"));
        } else if (code == 126) {
            m_lastError = t(QStringLiteral("Пароль не введён. На Steam Deck его сначала нужно задать: Konsole → passwd"),
                            QStringLiteral("No password given. On a Steam Deck set one first: Konsole → passwd"));
        } else if (code == 127) {
            m_lastError = t(QStringLiteral("Не удалось запросить пароль (нет агента polkit)"), QStringLiteral("Couldn't ask for the password (no polkit agent)"));
        } else if (!output.isEmpty()) {
            m_lastError = output.section(QLatin1Char('\n'), -1);
        }
        // pkexec's own refusals (126 no password, 127 no agent) count as "not allowed".
        done(status != QProcess::NormalExit ? 1 : code == 126 || code == 127 ? -1 : code);
    });
    process->start(pkexec, command);
}

}  // namespace limcore
