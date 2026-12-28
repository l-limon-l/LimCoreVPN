#pragma once

// Shared by the Qt installer, portable app and the standalone (non-Qt) uninstaller.
#include <windows.h>
#include <shlobj.h>

#include <optional>
#include <string>

namespace limcore::UrlAssociations {

using std::wstring;

struct Registry {
    bool changed = false;

    bool exists(HKEY root, const wstring &path) const
    {
        HKEY key;
        const auto status = RegOpenKeyExW(root, path.c_str(), 0, KEY_QUERY_VALUE, &key);
        if (status == ERROR_SUCCESS) RegCloseKey(key);
        // An unreadable key is occupied too.
        return status != ERROR_FILE_NOT_FOUND && status != ERROR_PATH_NOT_FOUND;
    }

    std::optional<wstring> read(HKEY root, const wstring &path, const wchar_t *name) const
    {
        DWORD size = 0;
        if (RegGetValueW(root, path.c_str(), name, RRF_RT_REG_SZ, nullptr, nullptr, &size) != ERROR_SUCCESS) return {};
        wstring value(size / sizeof(wchar_t) + 1, L'\0');
        if (RegGetValueW(root, path.c_str(), name, RRF_RT_REG_SZ, nullptr, value.data(), &size) != ERROR_SUCCESS) return {};
        value.resize(wcslen(value.c_str()));
        return value;
    }

    bool write(HKEY root, const wstring &path, const wchar_t *name, const wstring &value)
    {
        if (RegSetKeyValueW(root, path.c_str(), name, REG_SZ, value.c_str(), DWORD((value.size() + 1) * sizeof(wchar_t))) != ERROR_SUCCESS)
            return false;
        changed = true;
        return true;
    }

    bool erase(HKEY root, const wstring &path, const wchar_t *name)
    {
        if (RegDeleteKeyValueW(root, path.c_str(), name) != ERROR_SUCCESS) return false;
        changed = true;
        return true;
    }

    void prune(HKEY root, const wstring &path) const
    {
        HKEY key;
        if (RegOpenKeyExW(root, path.c_str(), 0, KEY_QUERY_VALUE, &key) != ERROR_SUCCESS) return;
        DWORD children = 0, values = 0;
        const auto rc = RegQueryInfoKeyW(key, nullptr, nullptr, nullptr, &children, nullptr, nullptr, &values, nullptr, nullptr, nullptr, nullptr);
        RegCloseKey(key);
        if (rc == ERROR_SUCCESS && !children && !values) RegDeleteKeyW(root, path.c_str());
    }
};

inline const wstring capabilities = L"Software\\LimCore\\Capabilities";
inline const wstring registered = L"Software\\RegisteredApplications";
inline const wstring classes = L"Software\\Classes\\";
inline const wstring commandKey = L"\\shell\\open\\command";

// Advertise an application-specific ProgID for each scheme in Windows' Default Apps.
// Only supply a fallback handler for an unclaimed scheme. Never edit UserChoice.
inline bool apply(auto &registry, HKEY root, const wstring &exe, bool install)
{
    const wstring command = L"\"" + exe + L"\" \"%1\"";
    const wstring icon = exe + L",0";
    if (install && root == HKEY_CURRENT_USER && registry.exists(HKEY_LOCAL_MACHINE, capabilities)) return true;
    const auto oldIcon = registry.read(root, capabilities, L"ApplicationIcon");
    const bool ownCapabilities = install || oldIcon == icon;
    bool ok = true;
    auto value = [&](const wstring &path, const wchar_t *name, const wstring &data) {
        const auto current = registry.read(root, path, name);
        if (install && current != data) ok &= registry.write(root, path, name, data);
        if (!install && current == data) ok &= registry.erase(root, path, name);
    };
    auto handler = [&](const wstring &path) {
        value(path, L"", L"URL:LimCore");
        value(path, L"URL Protocol", L"");
        value(path + L"\\DefaultIcon", L"", icon);
        value(path + commandKey, L"", command);
        if (!install) {
            for (const wchar_t *part : {L"\\shell\\open\\command", L"\\shell\\open", L"\\shell", L"\\DefaultIcon", L""})
                registry.prune(root, path + part);
        }
    };
    const wstring urls = capabilities + L"\\URLAssociations";
    for (const wchar_t *scheme : {L"limcore", L"happ", L"incy"}) {
        const wstring progId = wstring(L"LimCore.") + scheme;
        const auto previous = registry.read(root, classes + progId + commandKey, L"");
        const wstring direct = classes + scheme;
        const auto current = registry.read(root, direct + commandKey, L"");
        const bool ours = current == command || (install && previous && current == previous);
        const wstring choice = wstring(L"Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\") + scheme + L"\\UserChoice";
        if (ours || (install && !registry.exists(HKEY_CURRENT_USER, direct) && !registry.exists(HKEY_LOCAL_MACHINE, direct)
                     && !registry.exists(HKEY_CURRENT_USER, choice)))
            handler(direct);
        if (install || previous == command) handler(classes + progId);
        if (ownCapabilities) value(urls, scheme, progId);
    }
    if (ownCapabilities) {
        value(capabilities, L"ApplicationName", L"LimCore");
        value(capabilities, L"ApplicationDescription", L"LimCore VPN");
        value(capabilities, L"ApplicationIcon", icon);
        value(registered, L"LimCore", capabilities);
        if (!install) {
            registry.prune(root, urls);
            registry.prune(root, capabilities);
            registry.prune(root, L"Software\\LimCore");
        }
    }
    return ok;
}

inline bool registerApp(HKEY root, const wstring &exe)
{
    Registry registry;
    const bool ok = apply(registry, root, exe, true);
    if (registry.changed) SHChangeNotify(SHCNE_ASSOCCHANGED, SHCNF_IDLIST, nullptr, nullptr);
    return ok;
}

inline void unregisterApp(const wstring &exe)
{
    Registry registry;
    for (HKEY root : {HKEY_LOCAL_MACHINE, HKEY_CURRENT_USER}) apply(registry, root, exe, false);
    if (registry.changed) SHChangeNotify(SHCNE_ASSOCCHANGED, SHCNF_IDLIST, nullptr, nullptr);
}

}  // namespace limcore::UrlAssociations
