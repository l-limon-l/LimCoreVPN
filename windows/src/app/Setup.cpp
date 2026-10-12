#include "app/Setup.h"

#include "core/AppPaths.h"
#include "core/Lang.h"

#include <QCoreApplication>
#include <QColor>
#include <QDir>
#include <QDirIterator>
#include <QFile>
#include <QFileDialog>
#include <QFileInfo>
#include <QThread>
#include <QTimer>
#include <QWindow>

#include <windows.h>
#include <dwmapi.h>
// WIN32_LEAN_AND_MEAN leaves COM out of windows.h; the shell's interfaces need it.
#include <ole2.h>
#include <exdisp.h>
#include <shldisp.h>
#include <shlobj.h>
#include <shobjidl.h>
#include <tlhelp32.h>
#include <wrl/client.h>

using Microsoft::WRL::ComPtr;

namespace limcore {

namespace {

// Inno Setup's AppId: the Compose app's installer and the Inno one registered LimCore under it.
const wchar_t kUninstallKey[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{6F3E2A41-8C7B-4D55-9A0E-3B1F7C2D9E84}_is1";

const wchar_t *w(const QString &s) { return reinterpret_cast<const wchar_t *>(s.utf16()); }

QString readString(HKEY root, const wchar_t *key, const wchar_t *name)
{
    wchar_t buffer[2048];
    DWORD size = sizeof buffer;
    if (RegGetValueW(root, key, name, RRF_RT_REG_SZ, nullptr, buffer, &size) != ERROR_SUCCESS) return {};
    return QString::fromWCharArray(buffer);
}

std::optional<DWORD> readDword(HKEY root, const wchar_t *key, const wchar_t *name)
{
    DWORD value = 0, size = sizeof value;
    if (RegGetValueW(root, key, name, RRF_RT_REG_DWORD, nullptr, &value, &size) != ERROR_SUCCESS) return std::nullopt;
    return value;
}

bool writeString(const wchar_t *key, const wchar_t *name, const QString &value)
{
    return RegSetKeyValueW(HKEY_LOCAL_MACHINE, key, name, REG_SZ, w(value), static_cast<DWORD>((value.size() + 1) * sizeof(wchar_t)))
           == ERROR_SUCCESS;
}

bool writeDword(const wchar_t *key, const wchar_t *name, DWORD value)
{
    return RegSetKeyValueW(HKEY_LOCAL_MACHINE, key, name, REG_DWORD, &value, sizeof value) == ERROR_SUCCESS;
}

QString knownFolder(REFKNOWNFOLDERID id)
{
    PWSTR p = nullptr;
    QString result;
    if (SUCCEEDED(SHGetKnownFolderPath(id, 0, nullptr, &p))) result = QString::fromWCharArray(p);
    CoTaskMemFree(p);
    return result;
}

/** Ends the LimCore.exe processes started from [dir] (not this one, which runs from %TEMP%). */
void stopApp(const QString &dir)
{
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    PROCESSENTRY32W e{sizeof e};
    const QString prefix = QDir::toNativeSeparators(QDir::cleanPath(dir)) + QLatin1Char('\\');
    for (BOOL more = Process32FirstW(snap, &e); more; more = Process32NextW(snap, &e)) {
        if (e.th32ProcessID == GetCurrentProcessId() || _wcsicmp(e.szExeFile, L"LimCore.exe") != 0) continue;
        HANDLE p = OpenProcess(PROCESS_TERMINATE | PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, e.th32ProcessID);
        if (!p) continue;
        wchar_t path[MAX_PATH * 2];
        DWORD n = static_cast<DWORD>(std::size(path));
        if (QueryFullProcessImageNameW(p, 0, path, &n) && QString::fromWCharArray(path, n).startsWith(prefix, Qt::CaseInsensitive)) {
            TerminateProcess(p, 0);
            WaitForSingleObject(p, 5000);
        }
        CloseHandle(p);
    }
    CloseHandle(snap);
}

bool copyFile(const QString &from, const QString &to)
{
    // A file that was just in use can stay locked for a moment.
    for (int attempt = 0; attempt < 20; ++attempt) {
        if (CopyFileW(w(QDir::toNativeSeparators(from)), w(QDir::toNativeSeparators(to)), FALSE)) return true;
        QThread::msleep(250);
    }
    return false;
}

bool makeShortcut(const QString &link, const QString &target)
{
    ComPtr<IShellLinkW> shell;
    if (FAILED(CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&shell)))) return false;
    const QString exe = QDir::toNativeSeparators(target);
    shell->SetPath(w(exe));
    shell->SetWorkingDirectory(w(QFileInfo(exe).absolutePath()));
    shell->SetIconLocation(w(exe), 0);
    ComPtr<IPersistFile> file;
    if (FAILED(shell.As(&file))) return false;
    return SUCCEEDED(file->Save(w(QDir::toNativeSeparators(link)), TRUE));
}

/**
 * Runs [exe] as the signed-in user: through Explorer's own shell, so an installer running as
 * administrator doesn't hand that on to the app.
 */
bool launchAsUser(const QString &exe)
{
    ComPtr<IShellWindows> windows;
    if (FAILED(CoCreateInstance(CLSID_ShellWindows, nullptr, CLSCTX_LOCAL_SERVER, IID_PPV_ARGS(&windows)))) return false;
    VARIANT empty{};
    long hwnd = 0;
    ComPtr<IDispatch> dispatch;
    if (windows->FindWindowSW(&empty, &empty, SWC_DESKTOP, &hwnd, SWFO_NEEDDISPATCH, &dispatch) != S_OK || !dispatch) return false;
    ComPtr<IServiceProvider> provider;
    ComPtr<IShellBrowser> browser;
    ComPtr<IShellView> view;
    ComPtr<IDispatch> background;
    ComPtr<IShellFolderViewDual> folderView;
    ComPtr<IDispatch> app;
    ComPtr<IShellDispatch2> shell;
    if (FAILED(dispatch.As(&provider)) || FAILED(provider->QueryService(SID_STopLevelBrowser, IID_PPV_ARGS(&browser)))
        || FAILED(browser->QueryActiveShellView(&view)) || FAILED(view->GetItemObject(SVGIO_BACKGROUND, IID_PPV_ARGS(&background)))
        || FAILED(background.As(&folderView)) || FAILED(folderView->get_Application(&app)) || FAILED(app.As(&shell)))
        return false;
    const QString native = QDir::toNativeSeparators(exe);
    BSTR file = SysAllocString(w(native));
    VARIANT args{}, dir{}, operation{}, show{};
    dir.vt = VT_BSTR;
    dir.bstrVal = SysAllocString(w(QFileInfo(native).absolutePath()));
    show.vt = VT_I4;
    show.lVal = SW_SHOWNORMAL;
    const HRESULT hr = shell->ShellExecute(file, args, dir, operation, show);
    SysFreeString(file);
    VariantClear(&dir);
    return SUCCEEDED(hr);
}

/** Runs [exe] hidden and waits for it; its exit code, or -1. */
long runHidden(const QString &exe, const QString &args)
{
    const QString cwd = knownFolder(FOLDERID_System);
    QString line = QStringLiteral("\"%1\" %2").arg(QDir::toNativeSeparators(exe), args);
    STARTUPINFOW si{sizeof si};
    PROCESS_INFORMATION pi{};
    if (!CreateProcessW(w(QDir::toNativeSeparators(exe)), const_cast<wchar_t *>(w(line)), nullptr, nullptr, FALSE, CREATE_NO_WINDOW,
                        nullptr, w(cwd), &si, &pi))
        return -1;
    WaitForSingleObject(pi.hProcess, 120000);
    DWORD code = 0;
    GetExitCodeProcess(pi.hProcess, &code);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return static_cast<long>(code);
}

}  // namespace

Setup::Setup(const QStringList &args, QObject *parent)
    : QObject(parent)
    , m_settings(std::make_unique<Settings>(AppPaths::dataDir() + QStringLiteral("/settings.json")))
{
    m_verySilent = args.contains(QStringLiteral("--verysilent"));
    m_silent = m_verySilent || args.contains(QStringLiteral("--silent"));
    Lang::setRussian(Lang::russianFor(m_settings->text(QStringLiteral("language"))));
    // The installer keeps to the plain dark or light theme, as Windows has it: none of the user's
    // palette or gradients. Only in memory; settings.json stays as it is (it's never saved here).
    m_settings->insert(QStringLiteral("theme"), QStringLiteral("SYSTEM"));
    m_settings->insert(QStringLiteral("theme_colors"), QString());

    // Where LimCore is already (Inno kept it as "Inno Setup: App Path") and what was chosen then.
    m_installedVersion = readString(HKEY_LOCAL_MACHINE, kUninstallKey, L"DisplayVersion");
    m_installDir = readString(HKEY_LOCAL_MACHINE, kUninstallKey, L"InstallLocation");
    if (m_installDir.isEmpty()) m_installDir = readString(HKEY_LOCAL_MACHINE, kUninstallKey, L"Inno Setup: App Path");
    if (m_installDir.isEmpty()) m_installDir = qEnvironmentVariable("ProgramFiles", QStringLiteral("C:\\Program Files")) + QStringLiteral("\\LimCore");
    // Uninstall.exe names the folder it was in.
    if (const int at = args.indexOf(QStringLiteral("--uninstall")); at >= 0 && at + 1 < args.size()) {
        m_uninstalling = true;
        m_installDir = args.at(at + 1);
    }
    m_installDir = QDir::toNativeSeparators(QDir::cleanPath(m_installDir));
    if (const auto v = readDword(HKEY_LOCAL_MACHINE, kUninstallKey, L"LimCore: Desktop Shortcut")) m_desktopShortcut = *v;
    if (const auto v = readDword(HKEY_LOCAL_MACHINE, kUninstallKey, L"LimCore: Start Menu Shortcut")) m_startMenuShortcut = *v;
    const QString innoTasks = readString(HKEY_LOCAL_MACHINE, kUninstallKey, L"Inno Setup: Selected Tasks");
    if (!innoTasks.isEmpty() && !readDword(HKEY_LOCAL_MACHINE, kUninstallKey, L"LimCore: Desktop Shortcut")) {
        const QStringList tasks = innoTasks.split(QLatin1Char(','));
        m_desktopShortcut = tasks.contains(QStringLiteral("desktopicon"));
        m_startMenuShortcut = tasks.contains(QStringLiteral("startmenuicon"));
    }
}

Setup::~Setup() = default;

QString Setup::version() const { return QStringLiteral(LIMCORE_VERSION); }

bool Setup::systemDark() const
{
    return readDword(HKEY_CURRENT_USER, L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", L"AppsUseLightTheme")
               .value_or(1) == 0;
}

QString Setup::systemAccent() const
{
    // DWM keeps it as 0xAABBGGRR.
    const auto value = readDword(HKEY_CURRENT_USER, L"Software\\Microsoft\\Windows\\DWM", L"AccentColor");
    if (!value) return {};
    const quint32 abgr = *value;
    return QColor(abgr & 0xff, (abgr >> 8) & 0xff, (abgr >> 16) & 0xff).name(QColor::HexRgb).toUpper();
}

void Setup::setDarkTitleBar(QWindow *window, bool dark)
{
    if (!window) return;
    const BOOL value = dark;
    DwmSetWindowAttribute(reinterpret_cast<HWND>(window->winId()), 20 /* DWMWA_USE_IMMERSIVE_DARK_MODE */, &value, sizeof(value));
}

void Setup::chooseFolder()
{
    const QString picked = QFileDialog::getExistingDirectory(nullptr, Lang::t(QStringLiteral("Папка для LimCore"), QStringLiteral("Folder for LimCore")),
                                                             QFileInfo(m_installDir).absolutePath());
    if (picked.isEmpty()) return;
    QString dir = QDir::toNativeSeparators(QDir::cleanPath(picked));
    // A folder of its own, as Inno did: "D:\Apps" becomes "D:\Apps\LimCore".
    if (QFileInfo(dir).fileName().compare(QStringLiteral("LimCore"), Qt::CaseInsensitive) != 0) dir += QStringLiteral("\\LimCore");
    m_installDir = dir;
    emit installDirChanged();
}

void Setup::install()
{
    if (m_state == QLatin1String("installing")) return;
    m_state = QStringLiteral("installing");
    m_error.clear();
    emit stateChanged();
    setProgress(0, Lang::t(QStringLiteral("Подготовка…"), QStringLiteral("Getting ready…")));
    QThread *thread = QThread::create([this] {
        CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
        const QString error = m_uninstalling ? removal() : work();
        CoUninitialize();
        QMetaObject::invokeMethod(this, [this, error] { finish(error); }, Qt::QueuedConnection);
    });
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

int Setup::runQuietly()
{
    const QString error = work();
    if (!error.isEmpty()) return 1;
    launchAsUser(m_installDir + QStringLiteral("\\LimCore.exe"));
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

void Setup::launch() { launchAsUser(m_installDir + QStringLiteral("\\LimCore.exe")); }

bool Setup::appWindowShown() const
{
    struct Search {
        QString exe;
        bool found = false;
    } search{QDir::toNativeSeparators(m_installDir + QStringLiteral("\\LimCore.exe"))};
    EnumWindows([](HWND hwnd, LPARAM lp) -> BOOL {
        auto *s = reinterpret_cast<Search *>(lp);
        if (!IsWindowVisible(hwnd) || GetWindowTextLengthW(hwnd) == 0) return TRUE;
        DWORD pid = 0;
        GetWindowThreadProcessId(hwnd, &pid);
        if (pid == GetCurrentProcessId()) return TRUE;
        HANDLE p = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
        if (!p) return TRUE;
        wchar_t path[MAX_PATH * 2];
        DWORD n = static_cast<DWORD>(std::size(path));
        if (QueryFullProcessImageNameW(p, 0, path, &n) && QString::fromWCharArray(path, n).compare(s->exe, Qt::CaseInsensitive) == 0)
            s->found = true;
        CloseHandle(p);
        return s->found ? FALSE : TRUE;
    }, reinterpret_cast<LPARAM>(&search));
    return search.found;
}

void Setup::prepareWindow(QWindow *window)
{
    const BOOL off = TRUE;
    DwmSetWindowAttribute(reinterpret_cast<HWND>(window->winId()), 3 /* DWMWA_TRANSITIONS_FORCEDISABLED */, &off, sizeof off);
}

void Setup::quit() { QCoreApplication::exit(m_state == QLatin1String("failed") ? 1 : 0); }

QString Setup::removal()
{
    using Lang::t;
    const QString dir = m_installDir;
    // Taken before anything is removed (dataDir() makes the folder when it's missing).
    const QString data = AppPaths::dataDir();
    const QString serviceData = knownFolder(FOLDERID_ProgramData) + QStringLiteral("\\LimCore");

    setProgress(0.04, t(QStringLiteral("Закрываем LimCore…"), QStringLiteral("Closing LimCore…")));
    stopApp(dir);
    setProgress(0.1, t(QStringLiteral("Удаляем службу LimCore…"), QStringLiteral("Removing the LimCore service…")));
    const QString service = dir + QStringLiteral("\\core\\limcore-core.exe");
    if (QFile::exists(service)) runHidden(service, QStringLiteral("-uninstall"));

    QFile::remove(knownFolder(FOLDERID_CommonPrograms) + QStringLiteral("\\LimCore.lnk"));
    QFile::remove(knownFolder(FOLDERID_PublicDesktop) + QStringLiteral("\\LimCore.lnk"));

    // The files one by one, for the ring; whatever is left goes with the folder.
    QStringList files;
    for (QDirIterator it(dir, QDir::Files | QDir::Hidden | QDir::System, QDirIterator::Subdirectories); it.hasNext();) files << it.next();
    const QString removing = t(QStringLiteral("Удаляем файлы…"), QStringLiteral("Removing files…"));
    for (int i = 0; i < files.size(); ++i) {
        QFile::setPermissions(files[i], QFile::WriteOwner | QFile::ReadOwner);
        QFile::remove(files[i]);
        if (i % 8 == 0) setProgress(0.16 + 0.7 * i / qMax<qsizetype>(files.size(), 1), removing);
    }
    for (int attempt = 0; attempt < 20 && QDir(dir).exists(); ++attempt) {
        QDir(dir).removeRecursively();
        if (QDir(dir).exists()) QThread::msleep(250);
    }

    if (QDir(dir).exists())
        return t(QStringLiteral("Не все файлы удалось удалить: %1"), QStringLiteral("Some files couldn't be removed: %1")).arg(dir);
    RegDeleteTreeW(HKEY_LOCAL_MACHINE, L"Software\\Classes\\limcore");
    RegDeleteTreeW(HKEY_LOCAL_MACHINE, kUninstallKey);

    if (m_removeData) {
        setProgress(0.9, t(QStringLiteral("Удаляем подписки и настройки…"), QStringLiteral("Removing subscriptions and settings…")));
        QDir(data).removeRecursively();
        QDir(serviceData).removeRecursively();
    }
    setProgress(0.99, QString());
    return {};
}

QString Setup::work()
{
    using Lang::t;
    const QString source = QCoreApplication::applicationDirPath();
    const QString target = m_installDir;
    if (!QDir().mkpath(target)) return t(QStringLiteral("Не удалось создать папку %1"), QStringLiteral("Can't create the folder %1")).arg(target);

    setProgress(0.02, t(QStringLiteral("Закрываем LimCore…"), QStringLiteral("Closing LimCore…")));
    stopApp(target);

    // What the older installers left: the Compose app's Java image and Inno's uninstaller.
    for (const char *dir : {"app", "runtime"}) QDir(target + QLatin1Char('\\') + QLatin1String(dir)).removeRecursively();
    for (const char *file : {"unins000.exe", "unins000.dat", "unins000.msg"}) QFile::remove(target + QLatin1Char('\\') + QLatin1String(file));

    // The files, by size, take most of the bar.
    QStringList files;
    qint64 total = 0;
    for (QDirIterator it(source, QDir::Files, QDirIterator::Subdirectories); it.hasNext();) {
        it.next();
        files << it.filePath();
        total += it.fileInfo().size();
    }
    qint64 done = 0;
    const QString copying = t(QStringLiteral("Копируем файлы…"), QStringLiteral("Copying files…"));
    for (const QString &file : files) {
        const QString rel = QDir(source).relativeFilePath(file);
        const QString to = target + QLatin1Char('\\') + QDir::toNativeSeparators(rel);
        QDir().mkpath(QFileInfo(to).absolutePath());
        if (!copyFile(file, to)) return t(QStringLiteral("Не удалось записать %1"), QStringLiteral("Can't write %1")).arg(to);
        done += QFileInfo(file).size();
        setProgress(0.04 + 0.8 * done / qMax<qint64>(total, 1), copying);
    }

    setProgress(0.86, t(QStringLiteral("Создаём ярлыки…"), QStringLiteral("Making shortcuts…")));
    const QString exe = target + QStringLiteral("\\LimCore.exe");
    const QString startMenu = knownFolder(FOLDERID_CommonPrograms) + QStringLiteral("\\LimCore.lnk");
    const QString desktop = knownFolder(FOLDERID_PublicDesktop) + QStringLiteral("\\LimCore.lnk");
    if (m_startMenuShortcut) makeShortcut(startMenu, exe);
    else QFile::remove(startMenu);
    if (m_desktopShortcut) makeShortcut(desktop, exe);
    else QFile::remove(desktop);

    // limcore:// links open LimCore; the "Apps" entry, with the choices for next time.
    const QString command = QStringLiteral("\"%1\" \"%2\"").arg(exe, QStringLiteral("%1"));
    writeString(L"Software\\Classes\\limcore", nullptr, QStringLiteral("URL:LimCore"));
    writeString(L"Software\\Classes\\limcore", L"URL Protocol", QString());
    writeString(L"Software\\Classes\\limcore\\DefaultIcon", nullptr, exe + QStringLiteral(",0"));
    writeString(L"Software\\Classes\\limcore\\shell\\open\\command", nullptr, command);
    const QString uninstaller = QStringLiteral("\"%1\\Uninstall.exe\"").arg(target);
    qint64 bytes = 0;
    for (QDirIterator it(target, QDir::Files, QDirIterator::Subdirectories); it.hasNext();) bytes += it.nextFileInfo().size();
    writeString(kUninstallKey, L"DisplayName", QStringLiteral("LimCore"));
    writeString(kUninstallKey, L"DisplayVersion", version());
    writeString(kUninstallKey, L"DisplayIcon", exe);
    writeString(kUninstallKey, L"Publisher", QStringLiteral("LimCore"));
    writeString(kUninstallKey, L"URLInfoAbout", QStringLiteral("https://github.com/l-limon-l/LimCore-Desktop"));
    writeString(kUninstallKey, L"InstallLocation", target);
    writeString(kUninstallKey, L"Inno Setup: App Path", target);
    writeString(kUninstallKey, L"UninstallString", uninstaller);
    writeString(kUninstallKey, L"QuietUninstallString", uninstaller + QStringLiteral(" /SILENT"));
    writeDword(kUninstallKey, L"EstimatedSize", static_cast<DWORD>(bytes / 1024));
    writeDword(kUninstallKey, L"NoModify", 1);
    writeDword(kUninstallKey, L"NoRepair", 1);
    writeDword(kUninstallKey, L"LimCore: Desktop Shortcut", m_desktopShortcut);
    writeDword(kUninstallKey, L"LimCore: Start Menu Shortcut", m_startMenuShortcut);
    RegDeleteKeyValueW(HKEY_LOCAL_MACHINE, kUninstallKey, L"Inno Setup: Selected Tasks");
    RegDeleteKeyValueW(HKEY_LOCAL_MACHINE, kUninstallKey, L"UninstallDisplayIcon");

    // The service (as Happ's happd): copies the core into LimCore\core and starts it.
    setProgress(0.9, t(QStringLiteral("Устанавливаем службу LimCore…"), QStringLiteral("Installing the LimCore service…")));
    const QString resources = target + QStringLiteral("\\resources");
    if (runHidden(resources + QStringLiteral("\\limcore-core.exe"), QStringLiteral("-install \"%1\"").arg(resources)) != 0)
        return t(QStringLiteral("Не удалось установить службу LimCore"), QStringLiteral("Can't install the LimCore service"));

    // "Reset the cache and settings": the settings and logs; subscriptions and servers stay.
    if (m_resetSettings && !m_silent) {
        QFile::remove(AppPaths::dataDir() + QStringLiteral("/settings.json"));
        QDir(AppPaths::dataDir() + QStringLiteral("/logs")).removeRecursively();
    }
    setProgress(0.99, QString());
    return {};
}

}  // namespace limcore
