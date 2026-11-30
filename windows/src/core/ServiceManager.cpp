#include "core/ServiceManager.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"
#include "core/CoreClient.h"

#include <QCryptographicHash>
#include <QDir>
#include <QFile>
#include <QWinEventNotifier>

#include <windows.h>
#include <shellapi.h>

namespace limcore {

namespace {

const wchar_t *const ServiceKey = L"SYSTEM\\CurrentControlSet\\Services\\LimCoreService";

QByteArray sha256(const QString &path)
{
    QFile f(path);
    if (!f.open(QIODevice::ReadOnly)) return {};
    QCryptographicHash hash(QCryptographicHash::Sha256);
    hash.addData(&f);
    return hash.result();
}

}  // namespace

ServiceManager::ServiceManager(CoreClient *core, QObject *parent) : QObject(parent), m_core(core) {}

bool ServiceManager::isInstalled()
{
    HKEY key;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, ServiceKey, 0, KEY_READ, &key) != ERROR_SUCCESS) return false;
    RegCloseKey(key);
    return true;
}

bool ServiceManager::isOutdated()
{
    const QString installed = AppPaths::serviceInstallDir() + QLatin1Char('/') + AppPaths::CoreExeName;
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
    runElevated(QStringLiteral("-install \"%1\"").arg(QDir::toNativeSeparators(AppPaths::coreDir())), [this](int code) {
        const bool ok = code == 0;
        setBusy(false);
        refresh();
        emit finished(ok);
    });
}

void ServiceManager::uninstall()
{
    if (m_busy) return;
    setBusy(true);
    runElevated(QStringLiteral("-uninstall"), [this](int code) {
        const bool ok = code == 0;
        setBusy(false);
        refresh();
        emit finished(ok);
    });
}

void ServiceManager::reset()
{
    if (m_busy) return;
    setBusy(true);
    runElevated(QStringLiteral("-reset"), [this](int code) {
        setBusy(false);
        refresh();
        emit resetFinished(code == 0 ? ResetOutcome::Done : code == 2 ? ResetOutcome::Forced : code < 0 ? ResetOutcome::Refused : ResetOutcome::Failed);
    });
}

void ServiceManager::runElevated(const QString &args, std::function<void(int)> done)
{
    const std::wstring file = QDir::toNativeSeparators(AppPaths::coreExe()).toStdWString();
    const std::wstring dir = QDir::toNativeSeparators(AppPaths::coreDir()).toStdWString();
    const std::wstring params = args.toStdWString();
    SHELLEXECUTEINFOW info{};
    info.cbSize = sizeof(info);
    info.fMask = SEE_MASK_NOCLOSEPROCESS;
    info.lpVerb = L"runas";
    info.lpFile = file.c_str();
    info.lpParameters = params.c_str();
    info.lpDirectory = dir.c_str();
    info.nShow = SW_HIDE;
    if (!ShellExecuteExW(&info) || !info.hProcess) {
        AppLog::e(args + QStringLiteral(": not started (UAC declined?)"), AppLog::Tag::Service);
        QMetaObject::invokeMethod(this, [done] { done(-1); }, Qt::QueuedConnection);
        return;
    }
    // Waits for the elevated process without blocking the interface.
    auto *notifier = new QWinEventNotifier(info.hProcess, this);
    connect(notifier, &QWinEventNotifier::activated, this, [notifier, args, done](HANDLE process) {
        notifier->setEnabled(false);
        DWORD code = 1;
        GetExitCodeProcess(process, &code);
        CloseHandle(process);
        notifier->deleteLater();
        AppLog::i(args + QStringLiteral(": exit code %1").arg(code), AppLog::Tag::Service);
        done(int(code));
    });
}

}  // namespace limcore
