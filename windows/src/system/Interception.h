#pragma once

#include <QList>
#include <QSet>
#include <QString>
#include <QStringList>
#include <optional>

namespace limcore::Interception {

/**
 * A web filter (an antivirus, e.g. Dr.Web's) that sends programs' connections to a local port of
 * its own makes the core's connections come back into the TUN (docs/happ-spec/happ-desktop.md B5).
 * Seen in the system's TCP table: a connection of one of our processes (the core, the TUN provider)
 * to a loopback address whose port none of ours listens on; that port's listener is the interceptor.
 */

struct TcpConnection {
    qint64 pid = 0;
    bool remoteLoopback = false;
    quint16 remotePort = 0;
    quint16 localPort = 0;
};

struct Finding {
    qint64 pid = 0;
    QString file;     // the interceptor's executable (full path if known)
    QString product;  // its product name from the file's version info, else the file name
    /** Our files to add to the filter's exceptions. */
    QStringList ourFiles;
};

/**
 * The interceptor's listening port among [connections]: one of [ours] (pids) talks to a loopback
 * port. Neither endpoint may be in [ourPorts] (ports our own processes listen on).
 * A matching local port identifies an accepted connection. Returns 0 if no candidate matches.
 */
quint16 interceptedPort(const QList<TcpConnection> &connections, const QSet<qint64> &ours, const QSet<quint16> &ourPorts);

/** The check on this system (Windows; elsewhere nothing is found). [ourNames]: our executables' names. */
std::optional<Finding> detect(const QStringList &ourNames);

/** The product name in [file]'s version info (Windows), else the file name. */
QString productName(const QString &file);

}  // namespace limcore::Interception
