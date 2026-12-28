// Exercise the actual stub's process launches without running its install/uninstall actions.
#define wWinMain setupEntry
#include "../setup/SetupStub.cpp"
#undef wWinMain

#include <iostream>
#include <map>
#include <tuple>

namespace {

// Keep the setup logic under test away from the real registry, even for reads.
struct MemoryRegistry {
    using Key = std::tuple<HKEY, std::wstring, std::wstring>;
    std::map<Key, std::wstring> values;
    int writes = 0;

    bool exists(HKEY root, const std::wstring &path) const
    {
        for (const auto &[key, value] : values)
            if (std::get<0>(key) == root && (std::get<1>(key) == path || std::get<1>(key).starts_with(path + L"\\"))) return true;
        return false;
    }
    std::optional<std::wstring> read(HKEY root, const std::wstring &path, const wchar_t *name) const
    {
        const auto it = values.find({root, path, name});
        if (it == values.end()) return {};
        return it->second;
    }
    bool write(HKEY root, const std::wstring &path, const wchar_t *name, const std::wstring &data)
    {
        ++writes;
        values[{root, path, name}] = data;
        return true;
    }
    bool erase(HKEY root, const std::wstring &path, const wchar_t *name) { return values.erase({root, path, name}) == 1; }
    void prune(HKEY, const std::wstring &) {}
};

bool testUrlAssociations()
{
    using namespace UrlAssociations;
    const wstring exe = L"C:\\Program Files\\LimCore\\LimCore.exe";
    const wstring command = L"\"" + exe + L"\" \"%1\"";
    const wstring happ = classes + L"happ" + commandKey;
    const wstring incy = classes + L"incy" + commandKey;
    const wstring urls = capabilities + L"\\URLAssociations";
    const HKEY user = HKEY_CURRENT_USER, machine = HKEY_LOCAL_MACHINE;
    MemoryRegistry r;
    if (!apply(r, machine, exe, true) || r.read(machine, happ, L"") != command || r.read(machine, incy, L"") != command) return false;
    const int writes = r.writes;
    if (!apply(r, machine, exe, true) || !apply(r, user, exe, true) || r.writes != writes) return false;
    // A provider took over the scheme after installation. Keep that command on update and removal.
    r.write(machine, happ, L"", L"Happ.exe");
    const wstring moved = L"D:\\LimCore\\LimCore.exe";
    if (!apply(r, machine, moved, true) || r.read(machine, happ, L"") != L"Happ.exe"
        || r.read(machine, incy, L"") != L"\"" + moved + L"\" \"%1\"") return false;
    if (!apply(r, machine, exe, false) || !r.read(machine, incy, L"")) return false;
    if (!apply(r, machine, moved, false) || r.read(machine, happ, L"") != L"Happ.exe" || r.exists(machine, capabilities)
        || r.exists(machine, classes + L"incy")) return false;

    for (HKEY root : {machine, user}) {
        MemoryRegistry existing;
        existing.write(machine, happ, L"", L"Happ.exe");
        existing.write(user, L"Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\incy\\UserChoice", L"ProgId", L"Incy.App");
        const auto original = existing.values;
        if (!apply(existing, root, exe, true) || existing.read(machine, happ, L"") != L"Happ.exe"
            || existing.exists(user, classes + L"happ") || existing.exists(root, classes + L"incy")) return false;
        for (const wchar_t *scheme : {L"happ", L"incy", L"limcore"}) {
            const auto prog = existing.read(root, urls, scheme);
            if (!prog || existing.read(root, classes + *prog + commandKey, L"") != command) return false;
        }
        if (!apply(existing, root, exe, false) || existing.values != original) return false;
    }
    return true;
}

}  // namespace

int wmain(int argc, wchar_t **argv)
{
    if (hasArg(argc, argv, L"/child")) {
        if (hasArg(argc, argv, L"/release-cwd") && !releaseWorkingDirectory()) return 1;
        HANDLE ready = OpenEventW(EVENT_MODIFY_STATE, FALSE, argAfter(argc, argv, L"/ready").c_str());
        HANDLE finish = OpenEventW(SYNCHRONIZE, FALSE, argAfter(argc, argv, L"/finish").c_str());
        if (!ready || !finish) return 1;
        SetEvent(ready);
        const DWORD result = WaitForSingleObject(finish, 10000);
        CloseHandle(ready);
        CloseHandle(finish);
        return result == WAIT_OBJECT_0 ? 0 : 1;
    }

    if (!testUrlAssociations()) {
        std::cerr << "Unexpected URL registration or removal\n";
        return 1;
    }
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    const fs::path original = fs::current_path();
    const fs::path scratch = fs::temp_directory_path() / (L"LimCore-setup-test-" + std::to_wstring(GetCurrentProcessId()));
    const std::wstring eventPrefix = L"Local\\LimCoreSetupTest-" + std::to_wstring(GetCurrentProcessId());
    HANDLE ready = CreateEventW(nullptr, TRUE, FALSE, (eventPrefix + L"-ready").c_str());
    HANDLE finish = CreateEventW(nullptr, TRUE, FALSE, (eventPrefix + L"-finish").c_str());
    bool passed = ready && finish;

    // First prove that a live process with an inherited cwd prevents deletion, then
    // check both fixes while the child remains alive (rather than waiting out the lock).
    for (int mode : {0, 1, 2}) {
        if (!passed) break;
        const bool control = mode == 0;
        const bool releaseInChild = mode == 2;
        const fs::path target = scratch / std::to_wstring(mode);
        fs::create_directories(target);
        fs::current_path(target);
        ResetEvent(ready);
        ResetEvent(finish);
        std::wstring args = L"/child /ready " + eventPrefix + L"-ready /finish " + eventPrefix + L"-finish";
        HANDLE process = nullptr;
        if (control || releaseInChild) {
            // Explorer (or a shell) starts the original Uninstall.exe from its own folder.
            // The child uses exactly the cwd release performed at the stub's entry point.
            if (releaseInChild) args += L" /release-cwd";
            std::wstring line = L"\"" + selfPath() + L"\" " + args;
            STARTUPINFOW si{sizeof si};
            PROCESS_INFORMATION pi{};
            if (CreateProcessW(nullptr, line.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
                CloseHandle(pi.hThread);
                process = pi.hProcess;
            }
        } else {
            // The temporary stub / Qt app must not inherit the installation folder.
            run(selfPath(), args, false, nullptr, &process);
        }
        const bool started = process && WaitForSingleObject(ready, 5000) == WAIT_OBJECT_0;
        fs::current_path(original);
        std::error_code ec;
        const bool removed = started && fs::remove(target, ec);
        const bool expected = control ? started && !removed && bool(ec) : removed;
        if (!expected) std::cerr << "Unexpected directory deletion result in mode " << mode << '\n';
        SetEvent(finish);
        if (process) {
            WaitForSingleObject(process, 12000);
            CloseHandle(process);
        }
        passed = passed && expected;
    }
    fs::current_path(original);
    std::error_code ec;
    fs::remove_all(scratch, ec);
    if (ready) CloseHandle(ready);
    if (finish) CloseHandle(finish);
    CoUninitialize();
    return passed ? 0 : 1;
}
