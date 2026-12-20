#pragma once

#include <QString>

#ifdef Q_OS_WIN
#include <windows.h>
#include <wlanapi.h>
#else
#include <QDBusConnection>
#include <QDBusInterface>
#include <QVariant>
#include <QDBusObjectPath>
#include <QDBusReply>
#endif

namespace limcore {

// Called on a worker only when a named Wi-Fi rule exists. Never log the SSID.
inline QString presetWifiName()
{
#ifdef Q_OS_WIN
    HANDLE client = nullptr;
    DWORD version = 0;
    if (WlanOpenHandle(2, nullptr, &version, &client) != ERROR_SUCCESS) return {};
    WLAN_INTERFACE_INFO_LIST *interfaces = nullptr;
    QString result;
    if (WlanEnumInterfaces(client, nullptr, &interfaces) == ERROR_SUCCESS) {
        for (DWORD i = 0; i < interfaces->dwNumberOfItems; ++i) {
            const auto &adapter = interfaces->InterfaceInfo[i];
            if (adapter.isState != wlan_interface_state_connected) continue;
            DWORD size = 0;
            void *data = nullptr;
            if (WlanQueryInterface(client, &adapter.InterfaceGuid, wlan_intf_opcode_current_connection, nullptr,
                                   &size, &data, nullptr) != ERROR_SUCCESS) continue;
            if (size >= sizeof(WLAN_CONNECTION_ATTRIBUTES)) {
                const auto &ssid = static_cast<WLAN_CONNECTION_ATTRIBUTES *>(data)->wlanAssociationAttributes.dot11Ssid;
                if (ssid.uSSIDLength <= sizeof(ssid.ucSSID))
                    result = QString::fromUtf8(reinterpret_cast<const char *>(ssid.ucSSID), ssid.uSSIDLength);
            }
            WlanFreeMemory(data);
            if (!result.isEmpty()) break;
        }
        WlanFreeMemory(interfaces);
    }
    WlanCloseHandle(client, nullptr);
    return result;
#else
    const auto bus = QDBusConnection::systemBus();
    const auto service = QStringLiteral("org.freedesktop.NetworkManager");
    QDBusInterface manager(service, QStringLiteral("/org/freedesktop/NetworkManager"), service, bus);
    if (!manager.isValid()) return {};
    manager.setTimeout(1500);
    const QDBusReply<QList<QDBusObjectPath>> devices = manager.call(QStringLiteral("GetDevices"));
    if (!devices.isValid()) return {};
    for (const auto &path : devices.value()) {
        QDBusInterface device(service, path.path(), service + QStringLiteral(".Device"), bus);
        device.setTimeout(1500);
        if (device.property("DeviceType").toUInt() != 2 || device.property("State").toUInt() != 100) continue;
        QDBusInterface wifi(service, path.path(), service + QStringLiteral(".Device.Wireless"), bus);
        wifi.setTimeout(1500);
        const auto ap = wifi.property("ActiveAccessPoint").value<QDBusObjectPath>().path();
        if (ap.isEmpty() || ap == QLatin1String("/")) continue;
        QDBusInterface point(service, ap, service + QStringLiteral(".AccessPoint"), bus);
        point.setTimeout(1500);
        return QString::fromUtf8(point.property("Ssid").toByteArray());
    }
    return {};
#endif
}

} // namespace limcore
