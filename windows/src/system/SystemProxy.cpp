#include "system/WinInetProxy.h"
#include "system/WindowsSystem.h"

#include <windows.h>
#include <wininet.h>

namespace limcore::SystemProxy {

namespace {

const QString Key = QStringLiteral("Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings");

// The JSON keys are shared with backups written by older versions.
struct Setting { const char *json; const char *name; };
constexpr Setting strings[] = {{"server", "ProxyServer"}, {"override", "ProxyOverride"}, {"autoConfigUrl", "AutoConfigURL"}};

class Registry final : public WinInetStore {
public:
    QJsonValue read(const QString &name) override
    {
        bool ok = false;
        if (name == QLatin1String("ProxyEnable")) {
            const auto v = WindowsSystem::readInt(false, Key, name, &ok);
            if (!ok) return QJsonValue::Undefined;
            return v ? QJsonValue(*v) : QJsonValue(QJsonValue::Null);
        }
        const auto v = WindowsSystem::readString(false, Key, name, &ok);
        if (!ok) return QJsonValue::Undefined;
        return v ? QJsonValue(*v) : QJsonValue(QJsonValue::Null);
    }

    bool write(const QString &name, const QJsonValue &value) override
    {
        if (value.isNull()) return WindowsSystem::deleteValue(Key, name);
        if (value.isDouble()) return WindowsSystem::writeInt(Key, name, value.toInt());
        return WindowsSystem::writeString(Key, name, value.toString());
    }

    void notify() override
    {
        InternetSetOptionW(nullptr, INTERNET_OPTION_SETTINGS_CHANGED, nullptr, 0);
        InternetSetOptionW(nullptr, INTERNET_OPTION_REFRESH, nullptr, 0);
    }
};

}  // namespace

QJsonObject WinInetProxy::capture()
{
    const auto enabled = m_store.read(QStringLiteral("ProxyEnable"));
    if (enabled.isUndefined()) return {};
    QJsonObject data{{QStringLiteral("enabled"), enabled}};
    for (const auto &setting : strings) {
        const auto v = m_store.read(QString::fromLatin1(setting.name));
        if (v.isUndefined()) return {};
        data.insert(QString::fromLatin1(setting.json), v);
    }
    return data;
}

bool WinInetProxy::apply(const QJsonObject &before, int port, const QString &bypass)
{
    if (!m_store.write(QStringLiteral("ProxyServer"), QStringLiteral("127.0.0.1:%1").arg(port))
        || !m_store.write(QStringLiteral("ProxyOverride"), bypass)) return false;
    // A PAC script takes precedence over the manual proxy.
    if (before.value(QStringLiteral("autoConfigUrl")).isString() && !m_store.write(QStringLiteral("AutoConfigURL"), QJsonValue::Null)) return false;
    if (!m_store.write(QStringLiteral("ProxyEnable"), 1)) return false;
    m_store.notify();
    return true;
}

bool WinInetProxy::replay(const QJsonObject &before)
{
    const auto enabled = before.value(QStringLiteral("enabled"));
    if (!enabled.isNull() && (!enabled.isDouble() || enabled.toInt() != enabled.toDouble())) return false;
    for (const auto &setting : strings) {
        const auto value = before.value(QLatin1String(setting.json));
        if (!value.isNull() && !value.isString()) return false;
    }
    bool ok = true;
    for (const auto &setting : strings)
        ok &= m_store.write(QString::fromLatin1(setting.name), before.value(QLatin1String(setting.json)));
    ok &= m_store.write(QStringLiteral("ProxyEnable"), enabled);
    m_store.notify();
    return ok;
}

Backend &platformBackend()
{
    static Registry store;
    static WinInetProxy instance(store);
    return instance;
}

}  // namespace limcore::SystemProxy
