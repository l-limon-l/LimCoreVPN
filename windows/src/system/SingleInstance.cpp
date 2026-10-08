#include "system/SingleInstance.h"

#include <QLocalSocket>

namespace limcore {

namespace {

const QByteArray Token = "limcore-instance-v2";

}  // namespace

SingleInstance::SingleInstance(QObject *parent) : QObject(parent)
{
    connect(&m_server, &QLocalServer::newConnection, this, [this] {
        while (QLocalSocket *socket = m_server.nextPendingConnection()) {
            connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);
            connect(socket, &QLocalSocket::readyRead, socket, [this, socket] {
                if (!socket->canReadLine()) return;
                const QByteArray all = socket->readAll();
                const QList<QByteArray> lines = all.split('\n');
                if (lines.value(0) != Token) return socket->abort();
                socket->write("\1");
                socket->flush();
                QStringList args;
                for (qsizetype i = 1; i < lines.size(); ++i)
                    if (!lines[i].isEmpty()) args << QString::fromUtf8(lines[i]);
                emit received(args);
            });
        }
    });
}

QString SingleInstance::name() { return QStringLiteral("limcore-app-") + qEnvironmentVariable("USERNAME", qEnvironmentVariable("USER")); }

bool SingleInstance::forwardToRunning(const QStringList &args)
{
    QLocalSocket socket;
    socket.connectToServer(name());
    if (!socket.waitForConnected(1000)) return false;
    QByteArray message = Token + '\n';
    for (const QString &a : args) message += QString(a).replace(QLatin1Char('\n'), QLatin1Char(' ')).toUtf8() + '\n';
    // The receiver reads once it has a line; everything goes in one write.
    socket.write(message);
    socket.flush();
    if (!socket.waitForReadyRead(2000)) return false;
    return socket.read(1) == "\1";
}

bool SingleInstance::listen()
{
    // A stale socket name after a crash would block listening.
    QLocalServer::removeServer(name());
    m_server.setSocketOptions(QLocalServer::UserAccessOption);
    return m_server.listen(name());
}

}  // namespace limcore
