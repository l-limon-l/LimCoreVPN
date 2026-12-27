#pragma once

#include "system/ProxySession.h"

namespace limcore::SystemProxy {

struct WinInetStore {
    virtual ~WinInetStore() = default;
    // Null represents an absent value, Undefined a failed read.
    virtual QJsonValue read(const QString &name) = 0;
    virtual bool write(const QString &name, const QJsonValue &value) = 0;
    virtual void notify() = 0;
};

class WinInetProxy final : public Backend {
public:
    explicit WinInetProxy(WinInetStore &store) : m_store(store) {}
    QJsonObject capture() override;
    bool apply(const QJsonObject &before, int port, const QString &bypass) override;
    bool replay(const QJsonObject &before) override;

private:
    WinInetStore &m_store;
};

}  // namespace limcore::SystemProxy
