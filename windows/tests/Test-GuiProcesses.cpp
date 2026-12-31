// Exercise the production guard against real processes and a captured zero-thread snapshot shape.
#define wmain WeaveSetupMain
#include "../setup/Weave.Setup.cpp"
#undef wmain

namespace {
// Window behaviour of the desktop app: "tray" is a released version, "current" knows the maintenance request.
std::wstring Behaviour;
bool TrayAvailable = true;
LRESULT CALLBACK FixtureWindow(HWND window, UINT message, WPARAM wParam, LPARAM lParam) {
    if (Behaviour != L"stuck") {
        if (Behaviour == L"current" && message == RegisterWindowMessageW(L"Weave.QuitForMaintenance.v1")) { PostQuitMessage(0); return 0; }
        if (Behaviour == L"tray" && message == RegisterWindowMessageW(L"TaskbarCreated")) { TrayAvailable = false; return 0; }
        if (message == WM_CLOSE) { if (!TrayAvailable) PostQuitMessage(0); return 0; }
    }
    else if (message == WM_CLOSE) return 0;
    return DefWindowProcW(window, message, wParam, lParam);
}
int RunFixtureWindow(const wchar_t* behaviour) {
    Behaviour = behaviour;
    WNDCLASSW type{}; type.lpfnWndProc = FixtureWindow; type.hInstance = GetModuleHandleW(nullptr); type.lpszClassName = L"WeaveGuiFixture";
    Require(RegisterClassW(&type) != 0, "Register fixture window");
    // Never shown, like a window that is already in the notification area.
    Require(CreateWindowExW(0, type.lpszClassName, L"Weave", WS_OVERLAPPEDWINDOW, 0, 0, 10, 10, nullptr, nullptr, type.hInstance, nullptr) != nullptr,
        "Create fixture window");
    // Bounded, so a failed test never leaves the fixture behind.
    SetTimer(nullptr, 0, 60000, nullptr);
    MSG message{};
    while (GetMessageW(&message, nullptr, 0, 0) > 0) {
        if (message.hwnd == nullptr && message.message == WM_TIMER) return 2;
        DispatchMessageW(&message);
    }
    return 0;
}
BOOL CALLBACK FindFixture(HWND window, LPARAM data) {
    auto& wanted = *reinterpret_cast<std::pair<DWORD, bool>*>(data);
    DWORD owner = 0; wchar_t title[16]{};
    GetWindowThreadProcessId(window, &owner);
    if (owner != wanted.first || !GetWindowTextW(window, title, 16) || std::wstring(title) != L"Weave") return TRUE;
    wanted.second = true;
    return FALSE;
}

struct Child {
    PROCESS_INFORMATION info{};
    explicit Child(const fs::path& executable, const wchar_t* window = nullptr) {
        STARTUPINFOW startup{}; startup.cb = sizeof startup;
        auto command = L"\"" + executable.wstring() + L"\"";
        if (window) command += std::wstring(L" --window ") + window;
        const DWORD flags = window ? CREATE_NO_WINDOW : CREATE_SUSPENDED | CREATE_NO_WINDOW;
        Require(CreateProcessW(executable.c_str(), command.data(), nullptr, nullptr, FALSE,
            flags, nullptr, executable.parent_path().c_str(), &startup, &info), "Create GUI fixture");
        if (!window) return;
        std::pair<DWORD, bool> wanted{info.dwProcessId, false};
        for (int attempt = 0; attempt < 200 && !wanted.second; ++attempt) {
            EnumWindows(FindFixture, reinterpret_cast<LPARAM>(&wanted));
            if (!wanted.second) Sleep(50);
        }
        Require(wanted.second, "GUI fixture window did not appear");
    }
    bool Running() const { return WaitForSingleObject(info.hProcess, 0) == WAIT_TIMEOUT; }
    DWORD ExitCode() const {
        DWORD code = 0;
        Require(!Running() && GetExitCodeProcess(info.hProcess, &code), "Read GUI fixture exit code");
        return code;
    }
    void Exit() {
        Require(TerminateProcess(info.hProcess, 0), "Exit owned GUI fixture");
        Require(WaitForSingleObject(info.hProcess, 10000) == WAIT_OBJECT_0, "Wait for owned GUI fixture exit");
    }
    ~Child() {
        if (info.hProcess) {
            if (WaitForSingleObject(info.hProcess, 0) == WAIT_TIMEOUT) {
                TerminateProcess(info.hProcess, 1);
                WaitForSingleObject(info.hProcess, 10000);
            }
            CloseHandle(info.hProcess);
        }
        if (info.hThread) CloseHandle(info.hThread);
    }
    Child(const Child&) = delete;
};

DWORD ThreadCount(DWORD pid) {
    Handle snapshot(CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0));
    Require(snapshot.value != INVALID_HANDLE_VALUE, "Snapshot GUI fixture");
    PROCESSENTRY32W entry{}; entry.dwSize = sizeof entry;
    Require(Process32FirstW(snapshot.value, &entry), "Read GUI fixture snapshot");
    do {
        if (entry.th32ProcessID == pid) return entry.cntThreads;
    } while (Process32NextW(snapshot.value, &entry));
    Require(GetLastError() == ERROR_NO_MORE_FILES, "Complete GUI fixture snapshot");
    return MAXDWORD;
}

void DenyQuery(HANDLE process) {
    PSECURITY_DESCRIPTOR descriptor = nullptr;
    Require(ConvertStringSecurityDescriptorToSecurityDescriptorW(
        L"D:P(D;;0x1000;;;WD)(A;;GA;;;SY)(A;;GA;;;BA)", SDDL_REVISION_1, &descriptor, nullptr), "Build fixture process DACL");
    LocalMemory memory; memory.value = descriptor;
    Require(SetKernelObjectSecurity(process, DACL_SECURITY_INFORMATION, descriptor), "Restrict fixture process query");
}

void DisableDebugPrivilegeForTests() {
    // Keep query-denial fixtures deterministic even if the CI launcher enabled SeDebugPrivilege.
    // This only reduces privileges in this short-lived test process.
    Handle token(nullptr);
    Require(OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, &token.value), "Open test privilege token");
    TOKEN_PRIVILEGES privilege{}; privilege.PrivilegeCount = 1;
    Require(LookupPrivilegeValueW(nullptr, SE_DEBUG_NAME, &privilege.Privileges[0].Luid), "Resolve test debug privilege");
    Require(AdjustTokenPrivileges(token.value, FALSE, &privilege, 0, nullptr, nullptr), "Disable test debug privilege");
    const DWORD error = GetLastError();
    if (error != ERROR_SUCCESS && error != ERROR_NOT_ALL_ASSIGNED) Fail("Disable test debug privilege", error);
}

bool PostFixtureClose(const Child& child) {
    std::pair<DWORD, HWND> found{child.info.dwProcessId, nullptr};
    EnumWindows([](HWND window, LPARAM data) -> BOOL {
        auto& wanted = *reinterpret_cast<std::pair<DWORD, HWND>*>(data);
        DWORD owner = 0; wchar_t title[16]{};
        GetWindowThreadProcessId(window, &owner);
        if (owner != wanted.first || !GetWindowTextW(window, title, 16) || std::wstring(title) != L"Weave") return TRUE;
        wanted.second = window;
        return FALSE;
    }, reinterpret_cast<LPARAM>(&found));
    return found.second && PostMessageW(found.second, WM_CLOSE, 0, 0) != FALSE;
}

void ExpectBlocked(const fs::path& root, DWORD code) {
    try { RequireClosedGui(root); }
    catch (const std::system_error& error) {
        if (static_cast<DWORD>(error.code().value()) != code) throw;
        return;
    }
    Fail("Running GUI was not blocked", ERROR_INVALID_DATA);
}
}

int wmain(int argc, wchar_t** argv) {
    try {
        if (argc == 3 && std::wstring(argv[1]) == L"--window") return RunFixtureWindow(argv[2]);
        // Read-only entry point for verifying the actual reporting machine's process list.
        if (argc == 3 && std::wstring(argv[1]) == L"--check") {
            RequireClosedGui(fs::absolute(argv[2]));
            std::cout << "Production GUI process guard passed.\n";
            return 0;
        }
        Require(argc == 2, "Expected a task-owned fixture directory");
        DisableDebugPrivilegeForTests();
        const auto directory = fs::absolute(argv[1]) / (L"gui-fixture-" + std::to_wstring(GetCurrentProcessId()) + L"-" + std::to_wstring(GetTickCount64()));
        const auto root = directory / L"installation";
        const auto installed = root / L"versions" / L"test" / L"Weave.Windows.exe";
        const auto foreign = directory / L"foreign" / L"Weave.Windows.exe";
        fs::create_directories(installed.parent_path());
        fs::create_directories(foreign.parent_path());
        wchar_t self[32768];
        const DWORD size = GetModuleFileNameW(nullptr, self, 32768);
        Require(size > 0 && size < 32768, "Locate native test executable");
        fs::copy_file(self, installed);
        fs::copy_file(self, foreign);
        {
            Child live(installed);
            Require(ThreadCount(live.info.dwProcessId) > 0, "Suspended GUI must retain an execution thread");
            ExpectBlocked(root, ERROR_INSTALL_ALREADY_RUNNING);
            std::cout << "PASS: live installed GUI still blocks maintenance.\n";
        }
        {
            Child live(foreign);
            RequireClosedGui(root);
            std::cout << "PASS: readable foreign GUI does not block this installation.\n";
            DenyQuery(live.info.hProcess);
            Handle denied(OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, live.info.dwProcessId));
            const DWORD error = GetLastError();
            Require(!denied.value && error == ERROR_ACCESS_DENIED, "Fixture must deny process query");
            ExpectBlocked(root, ERROR_ACCESS_DENIED);
            std::cout << "PASS: inaccessible live GUI remains fail-closed.\n";
            // Normal exits disappear from Toolhelp immediately on many Windows builds.
            // Replay the reporting machine's delayed-teardown record against a real
            // query-denied process, so this regression cannot silently pass without
            // exercising the exact zero-thread/access-denied combination.
            PROCESSENTRY32W exited{}; exited.dwSize = sizeof exited;
            exited.th32ProcessID = live.info.dwProcessId;
            wcscpy_s(exited.szExeFile, L"Weave.Windows.exe");
            RequireClosedGuiProcess(root, exited);
            std::cout << "PASS: captured zero-thread query-denied record is ignored.\n";
            live.Exit();
            const auto threads = ThreadCount(live.info.dwProcessId);
            Require(threads == 0 || threads == MAXDWORD, "Exited GUI must be absent or have zero threads");
            RequireClosedGui(root);
            std::cout << "PASS: retained exited GUI does not block maintenance.\n";
        }
        {
            Child released(installed, L"tray"), current(installed, L"current"), other(foreign, L"tray");
            Require(PostFixtureClose(released), "Send the plain close request");
            Sleep(500);
            Require(released.Running(), "A released app must stay in the notification area after a plain close");
            CloseGui(root, 10000);
            Require(released.ExitCode() == 0 && current.ExitCode() == 0, "Running app versions must exit normally before an upgrade");
            Require(other.Running(), "Another installation must not be closed");
            RequireClosedGui(root);
            std::cout << "PASS: setup closes released and current tray apps of this installation only.\n";
        }
        {
            Child stuck(installed, L"stuck");
            CloseGui(root, 500);
            Require(stuck.ExitCode() == 1, "A hung app must not block the upgrade");
            std::cout << "PASS: setup ends a hung app after waiting.\n";
        }
        return 0;
    }
    catch (const std::exception& error) { std::cerr << error.what() << '\n'; return 1; }
}
