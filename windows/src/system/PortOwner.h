#pragma once

#include <QString>
#include <optional>

namespace limcore {

/**
 * Who listens on a local TCP port (docs/happ-spec/happ-desktop.md A6): the system's listener
 * table with process ids (Windows: GetExtendedTcpTable; Linux: /proc/net/tcp{,6} and the
 * processes' sockets), then the program's name and path.
 */
namespace PortOwner {

struct Owner {
    qint64 pid = 0;
    QString name;  // file name, e.g. "nginx.exe"
    QString path;  // full path, if it could be read
};

/** The process listening on TCP [port] (any local address); none if nobody or it can't be told. */
std::optional<Owner> find(quint16 port);
/** Whether TCP [port] on 127.0.0.1 can't be listened on right now. */
bool busy(quint16 port);
/** Ends process [pid]; an empty string on success, else why not, for the user. */
QString kill(qint64 pid);
/** The text for a system error code from kill (A6: not found, denied, busy, antivirus, policy…). */
QString errorText(int code);
/** Whether [owner] is a LimCore core left over (limcore-core), which LimCore stops without asking. */
bool isOurCore(const Owner &owner);

}  // namespace PortOwner

}  // namespace limcore
