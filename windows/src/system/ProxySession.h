#pragma once

#include <QJsonObject>
#include <QString>

namespace limcore::SystemProxy {

/** Platform-specific operations. Snapshot keys are also read after an app upgrade. */
struct Backend {
    virtual ~Backend() = default;
    virtual QJsonObject capture() = 0;
    virtual bool apply(const QJsonObject &before, int port, const QString &bypass) = 0;
    virtual bool replay(const QJsonObject &before) = 0;
};

Backend &platformBackend();

class Session {
public:
    Session(Backend &backend, const QString &path) : m_backend(backend), m_path(path) {}
    bool enable(int port, const QString &bypass);
    bool restore();

private:
    Backend &m_backend;
    QString m_path;
};

}  // namespace limcore::SystemProxy
