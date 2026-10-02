#pragma once

#include <QLocalServer>
#include <QObject>
#include <QStringList>

namespace limcore {

/**
 * One running app per user. The first instance listens on a local socket; a second launch
 * hands its arguments (a limcore:// link, or nothing = "show the window") to it and exits.
 */
class SingleInstance : public QObject {
    Q_OBJECT

public:
    explicit SingleInstance(QObject *parent = nullptr);

    /** Sends [args] to a running instance; true if there was one. */
    static bool forwardToRunning(const QStringList &args);
    /** Becomes the running instance. */
    bool listen();

signals:
    /** A later launch's arguments. */
    void received(const QStringList &args);

private:
    static QString name();
    QLocalServer m_server;
};

}  // namespace limcore
