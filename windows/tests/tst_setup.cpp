// Exercise the actual stub's process launches without running its install/uninstall actions.
#define wWinMain setupEntry
#include "../setup/SetupStub.cpp"
#undef wWinMain

#include <iostream>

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
