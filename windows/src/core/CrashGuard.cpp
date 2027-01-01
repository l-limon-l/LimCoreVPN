#include "core/CrashGuard.h"

#include <QDateTime>
#include <QFile>
#include <QSysInfo>
#include <cstdio>
#include <cstring>

#ifdef Q_OS_WIN
#include <windows.h>
#else
#include <csignal>
#include <execinfo.h>
#include <fcntl.h>
#include <unistd.h>
#endif

namespace limcore::CrashGuard {

namespace {

QString g_marker;
QtMessageHandler g_previous = nullptr;

#ifdef Q_OS_WIN
HANDLE g_file = INVALID_HANDLE_VALUE;

void append(const char *text)
{
    if (g_file == INVALID_HANDLE_VALUE) return;
    DWORD written = 0;
    WriteFile(g_file, text, DWORD(strlen(text)), &written, nullptr);
    FlushFileBuffers(g_file);
}

LONG WINAPI onException(EXCEPTION_POINTERS *info)
{
    char line[512];
    const auto *record = info->ExceptionRecord;
    HMODULE module = nullptr;
    char name[MAX_PATH] = "?";
    if (GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                           static_cast<LPCSTR>(record->ExceptionAddress), &module)) {
        GetModuleFileNameA(module, name, MAX_PATH);
    }
    const char *base = strrchr(name, '\\');
    snprintf(line, sizeof line, "exception 0x%08lX at %s+0x%llX\n", record->ExceptionCode, base ? base + 1 : name,
             static_cast<unsigned long long>(reinterpret_cast<uintptr_t>(record->ExceptionAddress) - reinterpret_cast<uintptr_t>(module)));
    append(line);
    // Each frame as module+offset: enough to find the function with the build's PDB.
    void *frames[32];
    const USHORT count = RtlCaptureStackBackTrace(0, 32, frames, nullptr);
    for (USHORT i = 0; i < count; ++i) {
        HMODULE m = nullptr;
        char path[MAX_PATH] = "?";
        if (GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, static_cast<LPCSTR>(frames[i]), &m))
            GetModuleFileNameA(m, path, MAX_PATH);
        const char *file = strrchr(path, '\\');
        snprintf(line, sizeof line, "#%u %s+0x%llX\n", unsigned(i), file ? file + 1 : path,
                 static_cast<unsigned long long>(reinterpret_cast<uintptr_t>(frames[i]) - reinterpret_cast<uintptr_t>(m)));
        append(line);
    }
    return EXCEPTION_CONTINUE_SEARCH;
}
#else
int g_fd = -1;

void onSignal(int signal)
{
    if (g_fd >= 0) {
        const char *name = signal == SIGSEGV ? "SIGSEGV" : signal == SIGABRT ? "SIGABRT" : signal == SIGBUS ? "SIGBUS"
                         : signal == SIGFPE ? "SIGFPE" : signal == SIGILL ? "SIGILL" : "signal";
        (void)!write(g_fd, "signal ", 7);
        (void)!write(g_fd, name, strlen(name));
        (void)!write(g_fd, "\n", 1);
        void *frames[48];
        const int count = backtrace(frames, 48);
        backtrace_symbols_fd(frames, count, g_fd);
        fsync(g_fd);
    }
    ::signal(signal, SIG_DFL);
    raise(signal);
}
#endif

void onMessage(QtMsgType type, const QMessageLogContext &context, const QString &message)
{
    if (type == QtFatalMsg) {
        const QByteArray line = "qFatal: " + message.toUtf8() + '\n';
#ifdef Q_OS_WIN
        append(line.constData());
#else
        if (g_fd >= 0) (void)!write(g_fd, line.constData(), size_t(line.size()));
#endif
    }
    if (g_previous) g_previous(type, context, message);
}

}  // namespace

bool graphicsCrash(const QString &dataDir)
{
    QFile marker(dataDir + QStringLiteral("/running.txt"));
    if (!marker.open(QIODevice::ReadOnly)) return false;
    marker.readLine(512); // version and start time
    const QByteArray fault = marker.readLine(512).trimmed().toLower();
    if (!fault.startsWith("exception 0xc0000005 at ")) return false;
    const QByteArray module = fault.mid(sizeof("exception 0xc0000005 at ") - 1).split('+').first();
    if (module == "nvwgf2umx.dll" || module == "fps-mon64.dll") return true;
    // QtGui handles much more than drawing. Require the Quick render stack too.
    if (module != "qt6gui.dll" && module != "qt6quick.dll") return false;
    return marker.read(4096).toLower().count(" qt6quick.dll+0x") >= 4;
}

QString install(const QString &dataDir, const QString &version)
{
    g_marker = dataDir + QStringLiteral("/running.txt");
    QString previous;
    QFile old(g_marker);
    if (old.open(QIODevice::ReadOnly)) {
        const QString text = QString::fromUtf8(old.readAll()).trimmed();
        old.close();
        // Only the header: the app was killed (power off, kill -9, a Steam Deck's session ending), not a crash.
        if (text.contains(QLatin1Char('\n'))) previous = text;
    }
    QFile marker(g_marker);
    if (marker.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        marker.write(QStringLiteral("LimCore %1 on %2 (%3), started %4\n")
                         .arg(version, QSysInfo::prettyProductName(), QSysInfo::currentCpuArchitecture(),
                              QDateTime::currentDateTimeUtc().toString(Qt::ISODate))
                         .toUtf8());
        marker.close();
    }
#ifdef Q_OS_WIN
    g_file = CreateFileW(reinterpret_cast<LPCWSTR>(g_marker.utf16()), FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_DELETE, nullptr,
                         OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    SetUnhandledExceptionFilter(onException);
#else
    g_fd = open(QFile::encodeName(g_marker).constData(), O_WRONLY | O_APPEND | O_CLOEXEC);
    for (const int s : {SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL}) ::signal(s, onSignal);
#endif
    g_previous = qInstallMessageHandler(onMessage);
    return previous;
}

void cleanExit()
{
    if (g_marker.isEmpty()) return;
#ifdef Q_OS_WIN
    if (g_file != INVALID_HANDLE_VALUE) CloseHandle(g_file);
    g_file = INVALID_HANDLE_VALUE;
#else
    if (g_fd >= 0) close(g_fd);
    g_fd = -1;
#endif
    QFile::remove(g_marker);
}

}  // namespace limcore::CrashGuard
