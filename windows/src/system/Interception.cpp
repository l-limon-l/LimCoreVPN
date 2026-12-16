#include "system/Interception.h"

#include "system/PortOwner.h"

#include <QFileInfo>

#ifdef Q_OS_WIN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <iphlpapi.h>
#include <tlhelp32.h>
#include <vector>
#endif

namespace limcore::Interception {

quint16 interceptedPort(const QList<TcpConnection> &connections, const QSet<qint64> &ours, const QSet<quint16> &ourPorts)
{
    for (const TcpConnection &c : connections)
        if (ours.contains(c.pid) && c.remoteLoopback && c.remotePort != 0
            && !ourPorts.contains(c.localPort) && !ourPorts.contains(c.remotePort))
            return c.remotePort;
    return 0;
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

/** Every TCP row of the system: [listening] gets our listeners' ports, the rest goes to [connections]. */
template <typename Table, typename Row>
void readTable(ULONG family, const QSet<qint64> &ours, QSet<quint16> &listening, QList<TcpConnection> &connections)
{
    DWORD size = 0;
    GetExtendedTcpTable(nullptr, &size, FALSE, family, TCP_TABLE_OWNER_PID_ALL, 0);
    std::vector<char> buffer(size + 4096);
    size = DWORD(buffer.size());
    if (GetExtendedTcpTable(buffer.data(), &size, FALSE, family, TCP_TABLE_OWNER_PID_ALL, 0) != NO_ERROR) return;
    const auto *table = reinterpret_cast<const Table *>(buffer.data());
    for (DWORD i = 0; i < table->dwNumEntries; ++i) {
        const Row &row = table->table[i];
        const qint64 pid = row.dwOwningPid;
        if (!ours.contains(pid)) continue;
        if (row.dwState == MIB_TCP_STATE_LISTEN) {
            listening.insert(ntohs(u_short(row.dwLocalPort)));
            continue;
        }
        TcpConnection c;
        c.pid = pid;
        c.localPort = ntohs(u_short(row.dwLocalPort));
        c.remotePort = ntohs(u_short(row.dwRemotePort));
        if constexpr (std::is_same_v<Row, MIB_TCPROW_OWNER_PID>) {
            c.remoteLoopback = (ntohl(row.dwRemoteAddr) >> 24) == 127;
        } else {
            static const UCHAR loopback6[16] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1};
            c.remoteLoopback = memcmp(row.ucRemoteAddr, loopback6, 16) == 0;
        }
        connections << c;
    }
}

}  // namespace

QString productName(const QString &file)
{
    const std::wstring path = file.toStdWString();
    DWORD ignored = 0;
    const DWORD size = GetFileVersionInfoSizeW(path.c_str(), &ignored);
    if (size > 0) {
        std::vector<char> data(size);
        if (GetFileVersionInfoW(path.c_str(), 0, size, data.data())) {
            struct Translation {
                WORD language, codePage;
            } *translations = nullptr;
            UINT length = 0;
            if (VerQueryValueW(data.data(), L"\\VarFileInfo\\Translation", reinterpret_cast<void **>(&translations), &length) && length >= sizeof(Translation)) {
                const QString key = QStringLiteral("\\StringFileInfo\\%1%2\\ProductName")
                                        .arg(translations[0].language, 4, 16, QLatin1Char('0'))
                                        .arg(translations[0].codePage, 4, 16, QLatin1Char('0'));
                wchar_t *value = nullptr;
                if (VerQueryValueW(data.data(), key.toStdWString().c_str(), reinterpret_cast<void **>(&value), &length) && value && length > 1)
                    return QString::fromWCharArray(value).trimmed();
            }
        }
    }
    return QFileInfo(file).fileName();
}

std::optional<Finding> detect(const QStringList &ourNames)
{
    QSet<qint64> ours;
    QStringList ourFiles;
    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snapshot == INVALID_HANDLE_VALUE) return std::nullopt;
    PROCESSENTRY32W entry{};
    entry.dwSize = sizeof(entry);
    for (BOOL more = Process32FirstW(snapshot, &entry); more; more = Process32NextW(snapshot, &entry)) {
        const QString name = QString::fromWCharArray(entry.szExeFile);
        if (!ourNames.contains(name, Qt::CaseInsensitive)) continue;
        ours.insert(entry.th32ProcessID);
        const QString path = imagePath(entry.th32ProcessID);
        if (!path.isEmpty() && !ourFiles.contains(path, Qt::CaseInsensitive)) ourFiles << path;
    }
    CloseHandle(snapshot);
    if (ours.isEmpty()) return std::nullopt;
    QSet<quint16> listening;
    QList<TcpConnection> connections;
    readTable<MIB_TCPTABLE_OWNER_PID, MIB_TCPROW_OWNER_PID>(AF_INET, ours, listening, connections);
    readTable<MIB_TCP6TABLE_OWNER_PID, MIB_TCP6ROW_OWNER_PID>(AF_INET6, ours, listening, connections);
    const quint16 port = interceptedPort(connections, ours, listening);
    if (port == 0) return std::nullopt;
    Finding finding;
    finding.ourFiles = ourFiles;
    if (const auto owner = PortOwner::find(port)) {
        finding.pid = owner->pid;
        finding.file = owner->path.isEmpty() ? owner->name : owner->path;
        finding.product = owner->path.isEmpty() ? owner->name : productName(owner->path);
    }
    if (finding.product.isEmpty()) finding.product = QStringLiteral("port %1").arg(port);
    return finding;
}

#else

QString productName(const QString &file) { return QFileInfo(file).fileName(); }

// Linux: the core runs as root in the service, whose sockets an ordinary user can't map to a
// process; and the antivirus web filters B5 is about are Windows programs.
std::optional<Finding> detect(const QStringList &) { return std::nullopt; }

#endif

}  // namespace limcore::Interception
