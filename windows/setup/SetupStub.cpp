// LimCore-Setup.exe: asks for administrator rights once (setup.manifest), unpacks the app it
// carries (Payload.h) into a temporary folder and runs its LimCore.exe --setup, the installer's
// window in the app's own look (src/app/Setup.cpp, qml/setup/SetupWindow.qml). While the files
// unpack, a plain window in the installer's colours with the logo where the installer draws it
// stands in for it. Without a payload it is Uninstall.exe, installed next to LimCore.exe.
//
// Inno Setup's switches still work, as older apps update with them: /SILENT shows only the
// progress, /VERYSILENT nothing; both start LimCore again afterwards.

#include "Payload.h"

#include <windows.h>
#include <compressapi.h>
#include <dwmapi.h>
#include <shellapi.h>
#include <shlobj.h>
#include <tlhelp32.h>
#include <algorithm>
// GDI+ wants min and max, which NOMINMAX takes away.
namespace Gdiplus { using std::min; using std::max; }
#include <gdiplus.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <memory>
#include <cstring>
#include <cwchar>
#include <filesystem>
#include <fstream>
#include <string>
#include <thread>
#include <vector>
#include "../src/system/UrlAssociations.h"

namespace fs = std::filesystem;
using namespace limcore;

namespace {

// The installer window's size (compact for /SILENT updates), its logo and the stand-in's bar
// (qml/setup/SetupWindow.qml draws them in the same places), in logical pixels.
constexpr int kWidth = 600, kHeight = 560, kHeightCompact = 300, kHeightUninstall = 410, kLogo = 96, kLogoTop = 76;
constexpr int kBarTop = kLogoTop + kLogo + 44, kBarWidth = 160, kBarHeight = 4;
constexpr wchar_t kUninstallKey[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{6F3E2A41-8C7B-4D55-9A0E-3B1F7C2D9E84}_is1";

bool russian()
{
    switch (PRIMARYLANGID(GetUserDefaultUILanguage())) {
    case LANG_RUSSIAN: case LANG_BELARUSIAN: case LANG_UKRAINIAN: case LANG_KAZAK: return true;
    default: return false;
    }
}
const wchar_t *tr(const wchar_t *ru, const wchar_t *en) { return russian() ? ru : en; }

bool hasArg(int argc, wchar_t **argv, const wchar_t *name)
{
    for (int i = 1; i < argc; ++i)
        if (_wcsicmp(argv[i], name) == 0) return true;
    return false;
}

std::wstring argAfter(int argc, wchar_t **argv, const wchar_t *name)
{
    for (int i = 1; i + 1 < argc; ++i)
        if (_wcsicmp(argv[i], name) == 0) return argv[i + 1];
    return {};
}

std::wstring selfPath()
{
    std::wstring path(MAX_PATH, L'\0');
    for (;;) {
        const DWORD n = GetModuleFileNameW(nullptr, path.data(), static_cast<DWORD>(path.size()));
        if (n < path.size()) return path.substr(0, n);
        path.resize(path.size() * 2);
    }
}

std::wstring knownFolder(REFKNOWNFOLDERID id)
{
    PWSTR p = nullptr;
    std::wstring result;
    if (SUCCEEDED(SHGetKnownFolderPath(id, 0, nullptr, &p))) result = p;
    CoTaskMemFree(p);
    return result;
}

void removeTree(const fs::path &path)
{
    // Files of a process that has just exited can stay locked for a moment.
    for (int attempt = 0; attempt < 20; ++attempt) {
        std::error_code ec;
        fs::remove_all(path, ec);
        if (!fs::exists(path, ec)) return;
        Sleep(250);
    }
}

bool releaseWorkingDirectory()
{
    const std::wstring cwd = knownFolder(FOLDERID_System);
    return !cwd.empty() && SetCurrentDirectoryW(cwd.c_str());
}

DWORD run(const std::wstring &exe, const std::wstring &args, bool wait, DWORD *pid = nullptr, HANDLE *process = nullptr)
{
    // Never pass on the launcher's working directory: it may be the installation folder
    // being deleted, or the temporary app folder this stub removes after the child exits.
    const std::wstring cwd = knownFolder(FOLDERID_System);
    std::wstring line = L"\"" + exe + L"\" " + args;
    STARTUPINFOW si{sizeof si};
    PROCESS_INFORMATION pi{};
    if (!CreateProcessW(exe.c_str(), line.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, cwd.c_str(), &si, &pi))
        return static_cast<DWORD>(-1);
    CloseHandle(pi.hThread);
    if (pid) *pid = pi.dwProcessId;
    DWORD code = 0;
    if (wait) {
        WaitForSingleObject(pi.hProcess, 120000);
        GetExitCodeProcess(pi.hProcess, &code);
    }
    if (process) *process = pi.hProcess;
    else CloseHandle(pi.hProcess);
    return code;
}

std::atomic<uint64_t> g_written{0}, g_total{0};

// ---- Unpacking ---------------------------------------------------------------------------

/** The payload's files written into [dir]; false if there's none or it's broken. */
bool unpack(const std::wstring &exe, const fs::path &dir)
{
    std::ifstream in(fs::path(exe), std::ios::binary);
    in.seekg(0, std::ios::end);
    const auto total = static_cast<uint64_t>(in.tellg());
    if (total < sizeof(payload::Trailer)) return false;
    payload::Trailer trailer{};
    in.seekg(total - sizeof trailer);
    in.read(reinterpret_cast<char *>(&trailer), sizeof trailer);
    if (std::memcmp(trailer.magic, payload::kMagic, sizeof trailer.magic) != 0 || trailer.size > total - sizeof trailer) return false;
    std::vector<char> packed(trailer.size);
    in.seekg(total - sizeof trailer - trailer.size);
    in.read(packed.data(), static_cast<std::streamsize>(packed.size()));
    if (!in) return false;

    DECOMPRESSOR_HANDLE decompressor = nullptr;
    if (!CreateDecompressor(COMPRESS_ALGORITHM_LZMS, nullptr, &decompressor)) return false;
    SIZE_T size = 0;
    Decompress(decompressor, packed.data(), packed.size(), nullptr, 0, &size);
    std::vector<char> raw(size);
    const bool ok = Decompress(decompressor, packed.data(), packed.size(), raw.data(), raw.size(), &size);
    CloseDecompressor(decompressor);
    if (!ok) return false;
    packed.clear();
    packed.shrink_to_fit();
    g_total = raw.size();

    size_t at = 0;
    auto take = [&](void *to, size_t n) {
        if (at + n > raw.size()) return false;
        std::memcpy(to, raw.data() + at, n);
        at += n;
        return true;
    };
    while (at < raw.size()) {
        uint16_t length = 0;
        if (!take(&length, sizeof length)) return false;
        std::wstring rel(length, L'\0');
        if (!take(rel.data(), length * sizeof(wchar_t))) return false;
        uint64_t bytes = 0;
        if (!take(&bytes, sizeof bytes) || at + bytes > raw.size()) return false;
        const fs::path target = dir / rel;
        std::error_code ec;
        fs::create_directories(target.parent_path(), ec);
        std::ofstream out(target, std::ios::binary | std::ios::trunc);
        out.write(raw.data() + at, static_cast<std::streamsize>(bytes));
        if (!out) return false;
        at += bytes;
        g_written = at;
    }
    return true;
}

// ---- The stand-in window -----------------------------------------------------------------

// It fades in and fills a thin bar under the logo as the files unpack, the way a Mac boots;
// the installer's first frame draws the same bar, full, and lets it fade (SetupWindow.qml).
struct Splash {
    HWND hwnd = nullptr;
    HICON logo = nullptr;
    bool dark = true;
    ULONGLONG shownAt = 0;
    double bar = 0;  // as drawn, easing toward the work done
    bool fading = true;
};
Splash g_splash;
std::atomic<bool> g_finished{false};
double g_base = 0.3;

/** How far the unpacking is: decompressing (unmeasured) creeps toward a third, writing does the rest. */
double workDone()
{
    if (g_finished) return 1;
    const uint64_t total = g_total.load();
    if (!total) {
        const double t = (GetTickCount64() - g_splash.shownAt) / 1000.0;
        return g_base * (1 - std::exp(-t * 1.5));
    }
    return g_base + (1 - g_base) * double(g_written.load()) / double(total);
}

bool systemDark()
{
    DWORD value = 1, size = sizeof value;
    RegGetValueW(HKEY_CURRENT_USER, L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", L"AppsUseLightTheme",
                 RRF_RT_REG_DWORD, nullptr, &value, &size);
    return value == 0;
}

/** A rounded bar from (x, y), [w] × [h], its ends half circles. */
std::unique_ptr<Gdiplus::GraphicsPath> pill(float x, float y, float w, float h)
{
    auto path = std::make_unique<Gdiplus::GraphicsPath>();
    if (w < h) w = h;
    path->AddArc(x, y, h, h, 90, 180);
    path->AddArc(x + w - h, y, h, h, 270, 180);
    path->CloseFigure();
    return path;
}

void paintSplash(HWND hwnd, HDC target)
{
    RECT rc;
    GetClientRect(hwnd, &rc);
    const int w = rc.right, h = rc.bottom;
    const double k = GetDpiForWindow(hwnd) / 96.0;
    // Drawn off screen, then copied in one go: no flicker while the bar moves.
    HDC dc = CreateCompatibleDC(target);
    HBITMAP bitmap = CreateCompatibleBitmap(target, w, h);
    HGDIOBJ old = SelectObject(dc, bitmap);
    // The neutral palette's window colour and ink (Palette.js), as the installer starts with them.
    const bool dark = g_splash.dark;
    {
        Gdiplus::Graphics g(dc);
        g.Clear(dark ? Gdiplus::Color(255, 0x0A, 0x0A, 0x0A) : Gdiplus::Color(255, 0xE7, 0xE7, 0xE7));
    }
    const int size = static_cast<int>(kLogo * k + 0.5);
    DrawIconEx(dc, (w - size) / 2, static_cast<int>(kLogoTop * k + 0.5), g_splash.logo, size, size, 0, nullptr, DI_NORMAL);
    {
        Gdiplus::Graphics g(dc);
        g.SetSmoothingMode(Gdiplus::SmoothingModeAntiAlias);
        g.SetPixelOffsetMode(Gdiplus::PixelOffsetModeHalf);
        const float bw = float(kBarWidth * k), bh = float(kBarHeight * k);
        const float bx = (w - bw) / 2, by = float(kBarTop * k);
        Gdiplus::SolidBrush track(dark ? Gdiplus::Color(255, 0x2B, 0x2B, 0x2B) : Gdiplus::Color(255, 0xC7, 0xC7, 0xC7));
        Gdiplus::SolidBrush fill(dark ? Gdiplus::Color(255, 0xE6, 0xE6, 0xE6) : Gdiplus::Color(255, 0x1B, 0x1B, 0x1B));
        g.FillPath(&track, pill(bx, by, bw, bh).get());
        if (g_splash.bar > 0.002) g.FillPath(&fill, pill(bx, by, float(bw * g_splash.bar), bh).get());
    }
    BitBlt(target, 0, 0, w, h, dc, 0, 0, SRCCOPY);
    SelectObject(dc, old);
    DeleteObject(bitmap);
    DeleteDC(dc);
}

LRESULT CALLBACK splashProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp)
{
    switch (msg) {
    case WM_ERASEBKGND:
        return 1;
    case WM_PAINT: {
        PAINTSTRUCT ps;
        HDC dc = BeginPaint(hwnd, &ps);
        paintSplash(hwnd, dc);
        EndPaint(hwnd, &ps);
        return 0;
    }
    default:
        return DefWindowProcW(hwnd, msg, wp, lp);
    }
}

void showSplash(HINSTANCE instance, int height)
{
    g_splash.dark = systemDark();
    WNDCLASSW wc{};
    wc.lpfnWndProc = splashProc;
    wc.hInstance = instance;
    wc.hCursor = LoadCursor(nullptr, IDC_APPSTARTING);
    wc.lpszClassName = L"LimCoreSetupSplash";
    RegisterClassW(&wc);

    RECT work;
    SystemParametersInfoW(SPI_GETWORKAREA, 0, &work, 0);
    const int dpi = static_cast<int>(GetDpiForSystem());
    const int w = MulDiv(kWidth, dpi, 96), h = MulDiv(height, dpi, 96);
    g_splash.logo = static_cast<HICON>(LoadImageW(instance, MAKEINTRESOURCEW(1), IMAGE_ICON, MulDiv(kLogo, dpi, 96), MulDiv(kLogo, dpi, 96), 0));
    // Layered while it fades in; a plain window afterwards, for DWM's shadow.
    g_splash.hwnd = CreateWindowExW(WS_EX_APPWINDOW | WS_EX_LAYERED, wc.lpszClassName, L"LimCore", WS_POPUP,
                                    work.left + (work.right - work.left - w) / 2, work.top + (work.bottom - work.top - h) / 2, w, h,
                                    nullptr, nullptr, instance, nullptr);
    SetLayeredWindowAttributes(g_splash.hwnd, 0, 0, LWA_ALPHA);
    // Our own fade instead of Windows' zoom; round corners, as the installer's window has.
    const BOOL noTransitions = TRUE;
    DwmSetWindowAttribute(g_splash.hwnd, 3 /* DWMWA_TRANSITIONS_FORCEDISABLED */, &noTransitions, sizeof noTransitions);
    const DWORD round = 2;  // DWMWCP_ROUND
    DwmSetWindowAttribute(g_splash.hwnd, 33 /* DWMWA_WINDOW_CORNER_PREFERENCE */, &round, sizeof round);
    const BOOL dark = g_splash.dark;
    DwmSetWindowAttribute(g_splash.hwnd, 20 /* DWMWA_USE_IMMERSIVE_DARK_MODE */, &dark, sizeof dark);
    const MARGINS margins{0, 0, 1, 0};
    DwmExtendFrameIntoClientArea(g_splash.hwnd, &margins);
    g_splash.shownAt = GetTickCount64();
    ShowWindow(g_splash.hwnd, SW_SHOWNORMAL);
    UpdateWindow(g_splash.hwnd);
}

/** One frame of the stand-in: the fade-in, the bar easing toward the work done. */
void animateSplash()
{
    if (!g_splash.hwnd) return;
    if (g_splash.fading) {
        const double t = std::min(1.0, (GetTickCount64() - g_splash.shownAt) / 260.0);
        const double eased = 1 - std::pow(1 - t, 3);
        SetLayeredWindowAttributes(g_splash.hwnd, 0, static_cast<BYTE>(eased * 255), LWA_ALPHA);
        if (t >= 1) {
            g_splash.fading = false;
            SetWindowLongPtrW(g_splash.hwnd, GWL_EXSTYLE, GetWindowLongPtrW(g_splash.hwnd, GWL_EXSTYLE) & ~WS_EX_LAYERED);
        }
    }
    const double target = workDone();
    g_splash.bar += (target - g_splash.bar) * 0.16;
    if (target - g_splash.bar < 0.002) g_splash.bar = target;
    InvalidateRect(g_splash.hwnd, nullptr, FALSE);
}

/** Runs the message loop until [process] exits or [onTick] (every frame) says to stop. */
template <typename Tick> void pump(HANDLE process, Tick onTick)
{
    for (;;) {
        const DWORD r = MsgWaitForMultipleObjects(process ? 1 : 0, process ? &process : nullptr, FALSE, 16, QS_ALLINPUT);
        if (process && r == WAIT_OBJECT_0) return;
        MSG msg;
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        animateSplash();
        if (!onTick()) return;
    }
}

int install(HINSTANCE instance, int argc, wchar_t **argv)
{
    const bool verySilent = hasArg(argc, argv, L"/VERYSILENT");
    const bool silent = verySilent || hasArg(argc, argv, L"/SILENT");
    const fs::path dir = fs::temp_directory_path() / (L"LimCore-Setup-" + std::to_wstring(GetTickCount64()));

    Gdiplus::GdiplusStartupInput gdiplusInput;
    ULONG_PTR gdiplus = 0;
    Gdiplus::GdiplusStartup(&gdiplus, &gdiplusInput, nullptr);
    if (!verySilent) showSplash(instance, silent ? kHeightCompact : kHeight);
    std::atomic<bool> unpacked{false}, ok{false};
    std::thread worker([&] {
        ok = unpack(selfPath(), dir);
        unpacked = true;
    });
    // Until the files are out and the bar has visibly reached its end.
    pump(nullptr, [&] {
        if (unpacked && ok) g_finished = true;
        return !(unpacked && (!ok || !g_splash.hwnd || g_splash.bar >= 1));
    });
    worker.join();
    auto closeSplash = [] {
        if (g_splash.hwnd) DestroyWindow(g_splash.hwnd);
        g_splash.hwnd = nullptr;
    };
    if (!ok) {
        closeSplash();
        if (!silent) MessageBoxW(nullptr, tr(L"Установщик повреждён. Скачайте его заново.", L"The installer is damaged. Download it again."),
                                 L"LimCore", MB_ICONERROR);
        removeTree(dir);
        return 1;
    }

    // The installer says when its first frame is drawn (behind the stand-in, in the same place):
    // only then does the stand-in go, so nothing flickers in between.
    const std::wstring readyName = L"Local\\LimCoreSetupReady-" + std::to_wstring(GetCurrentProcessId());
    HANDLE ready = CreateEventW(nullptr, TRUE, FALSE, readyName.c_str());
    std::wstring args = L"--setup --ready " + readyName;
    if (verySilent) args += L" --verysilent";
    else if (silent) args += L" --silent";
    DWORD pid = 0;
    HANDLE process = nullptr;
    if (run((dir / L"LimCore.exe").wstring(), args, false, &pid, &process) == static_cast<DWORD>(-1)) {
        closeSplash();
        removeTree(dir);
        return 1;
    }
    if (g_splash.hwnd) {
        const ULONGLONG until = GetTickCount64() + 20000;
        pump(process, [&] { return WaitForSingleObject(ready, 0) != WAIT_OBJECT_0 && GetTickCount64() < until; });
        closeSplash();
    }
    WaitForSingleObject(process, INFINITE);
    DWORD code = 0;
    GetExitCodeProcess(process, &code);
    CloseHandle(process);
    CloseHandle(ready);
    Gdiplus::GdiplusShutdown(gdiplus);
    removeTree(dir);
    return static_cast<int>(code);
}

// ---- Uninstalling ------------------------------------------------------------------------

void stopApp(const fs::path &dir)
{
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    PROCESSENTRY32W e{sizeof e};
    const std::wstring prefix = dir.wstring();
    for (BOOL more = Process32FirstW(snap, &e); more; more = Process32NextW(snap, &e)) {
        if (_wcsicmp(e.szExeFile, L"LimCore.exe") != 0) continue;
        HANDLE p = OpenProcess(PROCESS_TERMINATE | PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, e.th32ProcessID);
        if (!p) continue;
        wchar_t path[MAX_PATH * 2];
        DWORD n = static_cast<DWORD>(std::size(path));
        if (QueryFullProcessImageNameW(p, 0, path, &n) && _wcsnicmp(path, prefix.c_str(), prefix.size()) == 0) {
            TerminateProcess(p, 0);
            WaitForSingleObject(p, 5000);
        }
        CloseHandle(p);
    }
    CloseHandle(snap);
}

/** The app, without its core and data files, copied from [dir] into [to] for the uninstall window. */
bool copyApp(const fs::path &dir, const fs::path &to)
{
    std::vector<std::pair<fs::path, uint64_t>> files;
    uint64_t total = 0;
    std::error_code ec;
    for (auto it = fs::recursive_directory_iterator(dir, ec); !ec && it != fs::recursive_directory_iterator(); it.increment(ec)) {
        const fs::path rel = fs::relative(it->path(), dir, ec);
        const std::wstring top = rel.begin()->wstring();
        if (_wcsicmp(top.c_str(), L"resources") == 0 || _wcsicmp(top.c_str(), L"core") == 0 || _wcsicmp(top.c_str(), L"Uninstall.exe") == 0) {
            if (it->is_directory()) it.disable_recursion_pending();
            continue;
        }
        if (!it->is_regular_file()) continue;
        const uint64_t size = it->file_size(ec);
        files.emplace_back(rel, size);
        total += size;
    }
    g_total = total ? total : 1;
    uint64_t done = 0;
    for (const auto &[rel, size] : files) {
        const fs::path target = to / rel;
        fs::create_directories(target.parent_path(), ec);
        if (!CopyFileW((dir / rel).c_str(), target.c_str(), FALSE)) return false;
        done += size;
        g_written = done;
    }
    return fs::exists(to / L"LimCore.exe");
}

void closeSplash()
{
    if (g_splash.hwnd) DestroyWindow(g_splash.hwnd);
    g_splash.hwnd = nullptr;
}

/**
 * Uninstalling with the installer's window (LimCore.exe --setup --uninstall): the app is copied
 * into %TEMP% behind the stand-in, as the folder it runs from is being removed. Its exit code,
 * or -1 when the window couldn't start (then the plain dialogs do the job).
 */
int uninstallWithWindow(HINSTANCE instance, const fs::path &dir)
{
    const fs::path app = fs::temp_directory_path() / (L"LimCore-Uninstall-" + std::to_wstring(GetTickCount64()));
    Gdiplus::GdiplusStartupInput gdiplusInput;
    ULONG_PTR gdiplus = 0;
    Gdiplus::GdiplusStartup(&gdiplus, &gdiplusInput, nullptr);
    g_base = 0;
    showSplash(instance, kHeightUninstall);
    std::atomic<bool> copied{false}, ok{false};
    std::thread worker([&] {
        ok = copyApp(dir, app);
        copied = true;
    });
    pump(nullptr, [&] {
        if (copied && ok) g_finished = true;
        return !(copied && (!ok || g_splash.bar >= 1));
    });
    worker.join();
    int code = -1;
    if (ok) {
        const std::wstring readyName = L"Local\\LimCoreSetupReady-" + std::to_wstring(GetCurrentProcessId());
        HANDLE ready = CreateEventW(nullptr, TRUE, FALSE, readyName.c_str());
        DWORD pid = 0;
        HANDLE process = nullptr;
        const std::wstring args = L"--setup --uninstall \"" + dir.wstring() + L"\" --ready " + readyName;
        if (run((app / L"LimCore.exe").wstring(), args, false, &pid, &process) != static_cast<DWORD>(-1)) {
            const ULONGLONG until = GetTickCount64() + 20000;
            pump(process, [&] { return WaitForSingleObject(ready, 0) != WAIT_OBJECT_0 && GetTickCount64() < until; });
            closeSplash();
            WaitForSingleObject(process, INFINITE);
            DWORD exit = 0;
            GetExitCodeProcess(process, &exit);
            CloseHandle(process);
            code = static_cast<int>(exit);
        }
        CloseHandle(ready);
    }
    closeSplash();
    Gdiplus::GdiplusShutdown(gdiplus);
    removeTree(app);
    return code;
}

/** This copy in %TEMP% goes once it has exited. */
void deleteSelfLater(const std::wstring &self)
{
    const std::wstring cmd = knownFolder(FOLDERID_System) + L"\\cmd.exe";
    run(cmd, L"/c ping 127.0.0.1 -n 3 > nul & del /f /q \"" + self + L"\"", false);
}

int uninstall(HINSTANCE instance, int argc, wchar_t **argv)
{
    const bool silent = hasArg(argc, argv, L"/SILENT") || hasArg(argc, argv, L"/VERYSILENT");
    std::wstring from = argAfter(argc, argv, L"/from");
    const std::wstring self = selfPath();
    if (from.empty()) {
        // This file is inside the folder being removed: the work is done by a copy in %TEMP%.
        const fs::path copy = fs::temp_directory_path() / (L"LimCore-Uninstall-" + std::to_wstring(GetTickCount64()) + L".exe");
        std::error_code ec;
        fs::copy_file(self, copy, fs::copy_options::overwrite_existing, ec);
        if (ec) return 1;
        std::wstring args = L"/from \"" + fs::path(self).parent_path().wstring() + L"\"";
        args += L" /parent " + std::to_wstring(GetCurrentProcessId());
        if (silent) args += L" /SILENT";
        return run(copy.wstring(), args, false) == static_cast<DWORD>(-1) ? 1 : 0;
    }
    const fs::path dir = from;

    // The original Uninstall.exe must exit before its copy deletes it. In silent mode
    // there is no copying/window delay to hide this race.
    const std::wstring parent = argAfter(argc, argv, L"/parent");
    if (!parent.empty()) {
        HANDLE launcher = OpenProcess(SYNCHRONIZE, FALSE, wcstoul(parent.c_str(), nullptr, 10));
        if (launcher) {
            const DWORD result = WaitForSingleObject(launcher, 30000);
            CloseHandle(launcher);
            if (result != WAIT_OBJECT_0) {
                deleteSelfLater(self);
                return 1;
            }
        }
    }

    if (!silent) {
        const int code = uninstallWithWindow(instance, dir);
        if (code >= 0) {
            deleteSelfLater(self);
            return code;
        }
    }

    if (!silent && MessageBoxW(nullptr, tr(L"Удалить LimCore с компьютера?", L"Remove LimCore from this computer?"), L"LimCore",
                               MB_ICONQUESTION | MB_YESNO | MB_DEFBUTTON2) != IDYES)
        return 0;

    stopApp(dir);
    const fs::path service = dir / L"core" / L"limcore-core.exe";
    if (fs::exists(service)) run(service.wstring(), L"-uninstall", true);
    for (const auto &folder : {knownFolder(FOLDERID_CommonPrograms), knownFolder(FOLDERID_PublicDesktop)}) {
        std::error_code ec;
        if (!folder.empty()) fs::remove(fs::path(folder) / L"LimCore.lnk", ec);
    }
    removeTree(dir);
    if (fs::exists(dir)) {
        if (!silent) MessageBoxW(nullptr, tr(L"Не все файлы удалось удалить. Закройте программы, использующие папку LimCore, и повторите попытку.",
                                            L"Some files couldn't be removed. Close programs using the LimCore folder and try again."),
                                 L"LimCore", MB_ICONERROR);
        deleteSelfLater(self);
        return 1;
    }
    UrlAssociations::unregisterApp((dir / L"LimCore.exe").wstring());
    RegDeleteTreeW(HKEY_LOCAL_MACHINE, kUninstallKey);

    // The user's data stays unless they say otherwise (No by default, kept when silent).
    if (!silent && MessageBoxW(nullptr,
                               tr(L"Удалить также подписки, серверы и настройки LimCore?\n\nЕсли вы собираетесь установить LimCore снова, нажмите «Нет» — всё останется на месте.",
                                  L"Also remove LimCore's subscriptions, servers and settings?\n\nIf you are going to install LimCore again, choose No to keep them."),
                               L"LimCore", MB_ICONQUESTION | MB_YESNO | MB_DEFBUTTON2) == IDYES) {
        removeTree(fs::path(knownFolder(FOLDERID_RoamingAppData)) / L"LimCore");
        removeTree(fs::path(knownFolder(FOLDERID_ProgramData)) / L"LimCore");
    }
    if (!silent) MessageBoxW(nullptr, tr(L"LimCore удалён.", L"LimCore has been removed."), L"LimCore", MB_ICONINFORMATION);

    // This copy in %TEMP% goes once it has exited.
    const std::wstring cmd = knownFolder(FOLDERID_System) + L"\\cmd.exe";
    run(cmd, L"/c ping 127.0.0.1 -n 3 > nul & del /f /q \"" + self + L"\"", false);
    return 0;
}

}  // namespace

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int)
{
    // Moving the executable alone does not release Windows' current-directory handle.
    // Release it in both the original launcher and its temporary copy, before any work.
    if (!releaseWorkingDirectory()) return 1;
    int argc = 0;
    wchar_t **argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    // An installer carries the app; Uninstall.exe is the same program without it.
    payload::Trailer trailer{};
    {
        std::ifstream in(fs::path(selfPath()), std::ios::binary);
        in.seekg(-static_cast<std::streamoff>(sizeof trailer), std::ios::end);
        in.read(reinterpret_cast<char *>(&trailer), sizeof trailer);
    }
    const bool installer = std::memcmp(trailer.magic, payload::kMagic, sizeof trailer.magic) == 0;
    const int code = installer ? install(instance, argc, argv) : uninstall(instance, argc, argv);
    LocalFree(argv);
    return code;
}
