using System;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;

namespace WeaveDiagnosticOnly
{
    public sealed class FocusScope
    {
        public long Hwnd;
        public int Pid, Thread;
        public bool DesktopVerified;
    }
    public sealed class InputRead
    {
        public long tick { get; set; }
        public int foregroundPid { get; set; }
        public int foregroundThread { get; set; }
        public long foregroundHwnd { get; set; }
        public bool activeDesktopVerified { get; set; }
        public bool all256Queried { get; set; }
        public int pressedCount { get; set; }
    }
    public interface IReadOnlyInput
    {
        FocusScope Current();
        short State(int key);
        long Tick();
    }
    public static class Collector
    {
        private static bool Owned(FocusScope x, int pid) =>
            x != null && x.Pid == pid && x.Thread > 0 && x.Hwnd > 0 && x.DesktopVerified;
        // No SetFocus, SetForegroundWindow, SendInput, desktop switch or write.
        // Never query virtual keys on an unknown or foreign desktop.
        public static InputRead Snapshot(IReadOnlyInput native, int ownPid)
        {
            var before = native.Current();
            if (ownPid <= 0 || !Owned(before, ownPid)) return null;
            bool Same(FocusScope scope) => Owned(scope, ownPid) &&
                scope.Hwnd == before.Hwnd && scope.Thread == before.Thread;
            int count = 0;
            // All 256 key-state reads remain bounded, each surrounded by
            // fresh foreground/desktop checks; any observed owner drift aborts.
            for (int key = 0; key < 256; ++key) {
                if (!Same(native.Current())) return null;
                if ((native.State(key) & 0x8000) != 0) count++;
                if (!Same(native.Current())) return null;
            }
            var after = native.Current(); var now = native.Tick();
            if (!Same(after) || now <= 0) return null;
            return new InputRead { tick = now, foregroundPid = ownPid,
                foregroundThread = after.Thread, foregroundHwnd = after.Hwnd,
                activeDesktopVerified = true, all256Queried = true, pressedCount = count };
        }
        public static InputRead NativeSnapshot()
        {
            if (!RuntimeInformation.IsOSPlatform(OSPlatform.Windows)) return null;
            return Snapshot(new Win32Read(), Environment.ProcessId);
        }
    }
    internal sealed class Win32Read : IReadOnlyInput
    {
        const int UOI_NAME = 2, GA_ROOT = 2;
        const uint DESKTOP_READOBJECTS = 1;
        [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
        [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr hwnd, int flags);
        [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint processId);
        [DllImport("user32.dll")] static extern IntPtr GetThreadDesktop(uint thread);
        [DllImport("user32.dll")] static extern IntPtr GetProcessWindowStation();
        [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();
        [DllImport("user32.dll", SetLastError = true)] static extern IntPtr OpenInputDesktop(uint flags, [MarshalAs(UnmanagedType.Bool)]bool inherit, uint access);
        [DllImport("user32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] static extern bool CloseDesktop(IntPtr desktop);
        [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true, ExactSpelling = true)] [return: MarshalAs(UnmanagedType.Bool)]
        static extern bool GetUserObjectInformationW(IntPtr h, int index, StringBuilder buffer, uint bytes, out uint needed);
        [DllImport("user32.dll")] static extern short GetAsyncKeyState(int key);
        static string Name(IntPtr handle)
        {
            if (handle == IntPtr.Zero) return null;
            var b = new StringBuilder(256);
            if (!GetUserObjectInformationW(handle, UOI_NAME, b, checked((uint)b.Capacity * 2), out uint n) ||
                n == 0 || n > b.Capacity * 2) return null;
            return b.ToString();
        }
        public FocusScope Current()
        {
            IntPtr h = GetForegroundWindow();
            if (h == IntPtr.Zero || GetAncestor(h, GA_ROOT) != h) return null;
            uint thread = GetWindowThreadProcessId(h, out uint pid);
            // This may safely HOLD on a hosted headless/foreign foreground.
            if (thread == 0 || pid == 0 || pid != Environment.ProcessId ||
                Name(GetProcessWindowStation()) != "WinSta0") return null;
            IntPtr input = OpenInputDesktop(0, false, DESKTOP_READOBJECTS);
            if (input == IntPtr.Zero) return null;
            bool active;
            try {
                var name = Name(input);
                active = name == "Default" && Name(GetThreadDesktop(thread)) == name &&
                    Name(GetThreadDesktop(GetCurrentThreadId())) == name;
            }
            finally { if (!CloseDesktop(input)) active = false; }
            if (!active || GetForegroundWindow() != h || GetWindowThreadProcessId(h, out uint afterPid) != thread || afterPid != pid)
                return null;
            return new FocusScope { Hwnd = h.ToInt64(), Pid = checked((int)pid), Thread = checked((int)thread), DesktopVerified = true };
        }
        public short State(int key) => GetAsyncKeyState(key);
        public long Tick() => Stopwatch.GetTimestamp();
    }
}
