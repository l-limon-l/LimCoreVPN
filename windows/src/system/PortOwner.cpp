#include "system/PortOwner.h"

#include "core/Lang.h"

#include <QFileInfo>
#include <QHostAddress>
#include <QTcpServer>

#ifdef Q_OS_WIN
// Winsock first: WIN32_LEAN_AND_MEAN leaves it out of windows.h, and iphlpapi needs its types.
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <iphlpapi.h>
#include <vector>
#else
#include <QDir>
#include <QFile>
#include <QSet>
#include <cerrno>
#include <csignal>
#include <unistd.h>
#endif

namespace limcore::PortOwner {

bool busy(quint16 port)
{
    QTcpServer probe;
    return !probe.listen(QHostAddress::LocalHost, port) && probe.serverError() == QAbstractSocket::AddressInUseError;
}

bool isOurCore(const Owner &owner)
{
    const QString base = QFileInfo(owner.name).completeBaseName().toLower();
    return base == QLatin1String("limcore-core");
}

QString errorText(int code)
{
#ifdef Q_OS_WIN
    switch (code) {
    case ERROR_FILE_NOT_FOUND:
    case ERROR_PATH_NOT_FOUND:
    case ERROR_INVALID_PARAMETER:  // OpenProcess of a process that is gone
        return Lang::t(QStringLiteral("файл не найден"), QStringLiteral("file not found"));
    case ERROR_ACCESS_DENIED:
        return Lang::t(QStringLiteral("отказано в доступе"), QStringLiteral("access denied"));
    case ERROR_SHARING_VIOLATION:
    case ERROR_LOCK_VIOLATION:
        return Lang::t(QStringLiteral("файл занят"), QStringLiteral("the file is in use"));
    case ERROR_BAD_EXE_FORMAT:
        return Lang::t(QStringLiteral("это не программа для этой системы"), QStringLiteral("not a program for this system"));
    case ERROR_VIRUS_INFECTED:
    case ERROR_VIRUS_DELETED:
        return Lang::t(QStringLiteral("заблокировано антивирусом"), QStringLiteral("blocked by the antivirus"));
    case ERROR_ACCESS_DISABLED_BY_POLICY:
        return Lang::t(QStringLiteral("заблокировано политикой системы"), QStringLiteral("blocked by the system's policy"));
    }
#else
    switch (code) {
    case ESRCH:
    case ENOENT:
        return Lang::t(QStringLiteral("файл не найден"), QStringLiteral("file not found"));
    case EPERM:
    case EACCES:
        return Lang::t(QStringLiteral("отказано в доступе"), QStringLiteral("access denied"));
    case ETXTBSY:
    case EBUSY:
        return Lang::t(QStringLiteral("файл занят"), QStringLiteral("the file is in use"));
    case ENOEXEC:
        return Lang::t(QStringLiteral("это не программа для этой системы"), QStringLiteral("not a program for this system"));
    }
#endif
    return Lang::t(QStringLiteral("код ошибки %1"), QStringLiteral("error code %1")).arg(code);
}

#ifdef Q_OS_WIN

namespace {
QString imagePath(DWORD pid)
{
    HANDLE process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
    if (!process) return {};
    wchar_t buffer[MAX_PATH * 4];
    DWORD size = DWORD(std::size(buffer));
    QString path;
    if (QueryFullProcessImageNameW(process, 0, buffer, &size)) path = QString::fromWCharArray(buffer, int(size));
    CloseHandle(process);
    return path;
}

template <typename Table, typename Row>
std::optional<qint64> listener(ULONG family, quint16 port)
{
    DWORD size = 0;
    GetExtendedTcpTable(nullptr, &size, FALSE, family, TCP_TABLE_OWNER_PID_LISTENER, 0);
    std::vector<char> buffer(size + 1024);
    size = DWORD(buffer.size());
    if (GetExtendedTcpTable(buffer.data(), &size, FALSE, family, TCP_TABLE_OWNER_PID_LISTENER, 0) != NO_ERROR) return std::nullopt;
    const auto *table = reinterpret_cast<const Table *>(buffer.data());
    for (DWORD i = 0; i < table->dwNumEntries; ++i) {
        const Row &row = table->table[i];
        if (ntohs(u_short(row.dwLocalPort)) == port) return qint64(row.dwOwningPid);
    }
    return std::nullopt;
}
}  // namespace

std::optional<Owner> find(quint16 port)
{
    auto pid = listener<MIB_TCPTABLE_OWNER_PID, MIB_TCPROW_OWNER_PID>(AF_INET, port);
    if (!pid) pid = listener<MIB_TCP6TABLE_OWNER_PID, MIB_TCP6ROW_OWNER_PID>(AF_INET6, port);
    if (!pid) return std::nullopt;
    Owner owner;
    owner.pid = *pid;
    owner.path = imagePath(DWORD(*pid));
    owner.name = owner.path.isEmpty() ? (*pid == 4 ? QStringLiteral("System") : QString()) : QFileInfo(owner.path).fileName();
    return owner;
}

QString kill(qint64 pid)
{
    HANDLE process = OpenProcess(PROCESS_TERMINATE | SYNCHRONIZE, FALSE, DWORD(pid));
    if (!process) return errorText(int(GetLastError()));
    QString error;
    if (!TerminateProcess(process, 1)) error = errorText(int(GetLastError()));
    else WaitForSingleObject(process, 3000);
    CloseHandle(process);
    return error;
}

#else

namespace {
/** Inodes of the sockets listening on [port] (state 0A) in /proc/net/tcp or tcp6. */
QSet<QString> listeningInodes(quint16 port)
{
    QSet<QString> inodes;
    for (const char *table : {"/proc/net/tcp", "/proc/net/tcp6"}) {
        QFile f(QString::fromLatin1(table));
        if (!f.open(QIODevice::ReadOnly)) continue;
        f.readLine();  // header
        while (!f.atEnd()) {
            const QList<QByteArray> fields = f.readLine().simplified().split(' ');
            if (fields.size() < 10 || fields[3] != "0A") continue;
            const QByteArray local = fields[1];
            const int colon = local.lastIndexOf(':');
            bool ok = false;
            if (colon > 0 && local.mid(colon + 1).toUInt(&ok, 16) == port && ok) inodes.insert(QString::fromLatin1(fields[9]));
        }
    }
    return inodes;
}
}  // namespace

std::optional<Owner> find(quint16 port)
{
    const QSet<QString> inodes = listeningInodes(port);
    if (inodes.isEmpty()) return std::nullopt;
    const QStringList pids = QDir(QStringLiteral("/proc")).entryList(QDir::Dirs | QDir::NoDotAndDotDot);
    for (const QString &pid : pids) {
        bool numeric = false;
        const qint64 id = pid.toLongLong(&numeric);
        if (!numeric) continue;
        // Other users' processes can't be looked into: then the owner stays unknown.
        const QDir fds(QStringLiteral("/proc/%1/fd").arg(pid));
        for (const QString &fd : fds.entryList(QDir::AllEntries | QDir::System | QDir::Hidden | QDir::NoDotAndDotDot)) {
            // readlink itself: QFile::symLinkTarget makes "socket:[…]" a path inside the folder.
            char buffer[64];
            const ssize_t n = ::readlink(QFile::encodeName(fds.filePath(fd)).constData(), buffer, sizeof buffer - 1);
            if (n <= 0) continue;
            const QString target = QString::fromLatin1(buffer, int(n));
            if (!target.startsWith(QLatin1String("socket:["))) continue;
            if (!inodes.contains(target.mid(8, target.size() - 9))) continue;
            Owner owner;
            owner.pid = id;
            owner.path = QFile::symLinkTarget(QStringLiteral("/proc/%1/exe").arg(pid));
            QFile comm(QStringLiteral("/proc/%1/comm").arg(pid));
            owner.name = owner.path.isEmpty() && comm.open(QIODevice::ReadOnly) ? QString::fromUtf8(comm.readAll().trimmed()) : QFileInfo(owner.path).fileName();
            return owner;
        }
    }
    return Owner{};  // someone listens, but who isn't readable
}

QString kill(qint64 pid)
{
    if (::kill(pid_t(pid), SIGTERM) != 0) return errorText(errno);
    for (int i = 0; i < 30 && ::kill(pid_t(pid), 0) == 0; ++i) usleep(100'000);
    if (::kill(pid_t(pid), 0) == 0 && ::kill(pid_t(pid), SIGKILL) != 0) return errorText(errno);
    return {};
}

#endif

}  // namespace limcore::PortOwner
