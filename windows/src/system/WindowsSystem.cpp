#include "system/WindowsSystem.h"

#include "core/AppLog.h"

#include <QCoreApplication>
#include <QDir>
#include <QFileInfo>
#include <QSysInfo>

#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <tlhelp32.h>

namespace limcore::WindowsSystem {

namespace {

const QString RunKey = QStringLiteral("Software\\Microsoft\\Windows\\CurrentVersion\\Run");
const QString RunValue = QStringLiteral("LimCore");

std::wstring w(const QString &s) { return s.toStdWString(); }

QString quote(const QString &arg)
{
    if (!arg.contains(QLatin1Char(' ')) && !arg.contains(QLatin1Char('"'))) return arg;
    return QLatin1Char('"') + QString(arg).replace(QLatin1Char('"'), QStringLiteral("\\\"")) + QLatin1Char('"');
}

QString selfExe() { return QDir::toNativeSeparators(QCoreApplication::applicationFilePath()); }

}  // namespace

std::optional<QString> readString(bool machine, const QString &key, const QString &name)
{
    DWORD size = 0;
    const HKEY root = machine ? HKEY_LOCAL_MACHINE : HKEY_CURRENT_USER;
    if (RegGetValueW(root, w(key).c_str(), w(name).c_str(), RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ, nullptr, nullptr, &size) != ERROR_SUCCESS)
        return std::nullopt;
    std::wstring buffer(size / sizeof(wchar_t) + 1, L'\0');
    if (RegGetValueW(root, w(key).c_str(), w(name).c_str(), RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ, nullptr, buffer.data(), &size) != ERROR_SUCCESS)
        return std::nullopt;
    return QString::fromWCharArray(buffer.c_str());
}

std::optional<int> readInt(bool machine, const QString &key, const QString &name)
{
    DWORD value = 0, size = sizeof(value);
    if (RegGetValueW(machine ? HKEY_LOCAL_MACHINE : HKEY_CURRENT_USER, w(key).c_str(), w(name).c_str(), RRF_RT_REG_DWORD, nullptr, &value, &size)
        != ERROR_SUCCESS)
        return std::nullopt;
    return int(value);
}

bool writeString(const QString &key, const QString &name, const QString &value)
{
    const std::wstring data = w(value);
    return RegSetKeyValueW(HKEY_CURRENT_USER, w(key).c_str(), w(name).c_str(), REG_SZ, data.c_str(), DWORD((data.size() + 1) * sizeof(wchar_t)))
        == ERROR_SUCCESS;
}

bool writeInt(const QString &key, const QString &name, int value)
{
    const DWORD data = DWORD(value);
    return RegSetKeyValueW(HKEY_CURRENT_USER, w(key).c_str(), w(name).c_str(), REG_DWORD, &data, sizeof(data)) == ERROR_SUCCESS;
}

void deleteValue(const QString &key, const QString &name) { RegDeleteKeyValueW(HKEY_CURRENT_USER, w(key).c_str(), w(name).c_str()); }

QString packetInterceptor()
{
    static const QList<QPair<QString, QString>> Processes{
        {QStringLiteral("winws.exe"), QStringLiteral("zapret (winws.exe)")},
        {QStringLiteral("goodbyedpi.exe"), QStringLiteral("GoodbyeDPI")},
    };
    if (HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0); snapshot != INVALID_HANDLE_VALUE) {
        PROCESSENTRY32W entry{};
        entry.dwSize = sizeof(entry);
        for (BOOL more = Process32FirstW(snapshot, &entry); more; more = Process32NextW(snapshot, &entry)) {
            const QString exe = QString::fromWCharArray(entry.szExeFile);
            for (const auto &[name, title] : Processes) {
                if (exe.compare(name, Qt::CaseInsensitive) == 0) {
                    CloseHandle(snapshot);
                    return title;
                }
            }
        }
        CloseHandle(snapshot);
    }
    // The WinDivert driver runs only while a program holds it (it removes itself after).
    QString found;
    if (SC_HANDLE manager = OpenSCManagerW(nullptr, nullptr, SC_MANAGER_CONNECT)) {
        for (const wchar_t *name : {L"WinDivert", L"WinDivert14", L"WinDivert1.4"}) {
            SC_HANDLE service = OpenServiceW(manager, name, SERVICE_QUERY_STATUS);
            if (!service) continue;
            SERVICE_STATUS status{};
            const bool running = QueryServiceStatus(service, &status) && status.dwCurrentState == SERVICE_RUNNING;
            CloseServiceHandle(service);
            if (running) {
                found = QStringLiteral("WinDivert");
                break;
            }
        }
        CloseServiceHandle(manager);
    }
    return found;
}

bool isAdmin()
{
    static const bool admin = IsUserAnAdmin();
    return admin;
}

bool isPackaged()
{
    // The installer puts LimCore.exe next to its resources folder in Program Files; a build folder has CMakeFiles.
    return QFileInfo(QCoreApplication::applicationFilePath()).fileName().compare(QStringLiteral("LimCore.exe"), Qt::CaseInsensitive) == 0
        && !QFileInfo::exists(QCoreApplication::applicationDirPath() + QStringLiteral("/CMakeFiles"));
}

bool relaunchAsAdmin(const QStringList &extraArgs)
{
    QStringList args = QCoreApplication::arguments().mid(1) + extraArgs;
    for (auto &a : args) a = quote(a);
    const auto result = reinterpret_cast<INT_PTR>(ShellExecuteW(nullptr, L"runas", w(selfExe()).c_str(), w(args.join(QLatin1Char(' '))).c_str(),
                                                                w(QDir::toNativeSeparators(QDir::currentPath())).c_str(), SW_SHOWNORMAL));
    AppLog::i(QStringLiteral("relaunch as administrator: %1").arg(result), AppLog::Tag::Init);
    return result > 32;
}

bool launchAtLogin() { return readString(false, RunKey, RunValue).has_value(); }

void setLaunchAtLogin(bool enabled)
{
    if (enabled) {
        if (!isPackaged()) return;
        if (!writeString(RunKey, RunValue, QLatin1Char('"') + selfExe() + QStringLiteral("\" ") + AutostartArg))
            AppLog::e(QStringLiteral("autostart: can't write the Run key"), AppLog::Tag::Init);
    } else if (launchAtLogin()) {
        deleteValue(RunKey, RunValue);
    }
}

void registerUrlScheme()
{
    if (!isPackaged()) return;
    const QString root = QStringLiteral("Software\\Classes\\limcore");
    const bool ok = writeString(root, {}, QStringLiteral("URL:LimCore")) && writeString(root, QStringLiteral("URL Protocol"), {})
        && writeString(root + QStringLiteral("\\shell\\open\\command"), {}, QLatin1Char('"') + selfExe() + QStringLiteral("\" \"%1\""));
    if (!ok) AppLog::e(QStringLiteral("url scheme: can't register limcore://"), AppLog::Tag::Init);
}

QString machineId()
{
    static const QString id = readString(true, QStringLiteral("SOFTWARE\\Microsoft\\Cryptography"), QStringLiteral("MachineGuid"))
                                  .value_or(qEnvironmentVariable("USERNAME") + qEnvironmentVariable("COMPUTERNAME"));
    return id;
}

QString osVersion()
{
    const QString build = readString(true, QStringLiteral("SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion"), QStringLiteral("CurrentBuild"))
                              .value_or(QStringLiteral("0"));
    return (build.toInt() >= 22000 ? QStringLiteral("11") : QStringLiteral("10")) + QStringLiteral("_10.0.") + build;
}

QString model()
{
    const QString name = qEnvironmentVariable("COMPUTERNAME", QStringLiteral("PC"));
    const QString arch = QSysInfo::currentCpuArchitecture() == QLatin1String("arm64") ? QStringLiteral("arm64") : QStringLiteral("x86_64");
    return name + QLatin1Char('_') + arch;
}

}  // namespace limcore::WindowsSystem
