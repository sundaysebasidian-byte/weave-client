using System.Runtime.InteropServices;
using System.Text;
using System.Security.Cryptography;

namespace Weave.Windows;

internal static class WindowActivation
{
    // An isolated WEAVE_DATA_ROOT is a distinct desktop instance. An exact
    // normalized path digest scopes both the harmless message and HWND marker:
    // another Weave profile cannot acknowledge our show request.
    private static readonly string ProfileKey = Convert.ToHexString(SHA256.HashData(
        Encoding.UTF8.GetBytes(Path.TrimEndingDirectorySeparator(Path.GetFullPath(AppPaths.DataRoot)))));
    private static readonly string OwnerProperty = "Weave.InstanceOwner.v2." + ProfileKey;
    private static readonly IntPtr OwnerValue = new(1);
    internal static readonly uint Message = RegisterWindowMessage("Weave.ShowExistingWindow.v2." + ProfileKey);
    internal static bool IsShowMessage(uint message) => Message != 0 && message == Message;
    private static bool IsCurrentProcessWindow(IntPtr window) => window != IntPtr.Zero &&
        GetWindowThreadProcessId(window, out var owner) != 0 && owner == (uint)Environment.ProcessId;
    internal static bool MarkOwnedWindow(IntPtr window) => Message != 0 && IsCurrentProcessWindow(window) &&
        GetProp(window, OwnerProperty) == IntPtr.Zero && IsCurrentProcessWindow(window) && SetProp(window, OwnerProperty, OwnerValue);
    internal static void UnmarkOwnedWindow(IntPtr window)
    {
        if (IsCurrentProcessWindow(window) && GetProp(window, OwnerProperty) == OwnerValue && IsCurrentProcessWindow(window))
            RemoveProp(window, OwnerProperty);
    }
    private static bool OwnsProfileWindow(IntPtr window, uint processId) =>
        GetWindowThreadProcessId(window, out var owner) != 0 && owner == processId &&
        GetProp(window, OwnerProperty) == OwnerValue;

    // MainWindowHandle may be zero for a window hidden in the tray.
    internal static bool TryShow(int processId)
    {
        if (Message == 0 || processId <= 0) return false;
        var found = false;
        EnumWindows((window, _) =>
        {
            if (!OwnsProfileWindow(window, (uint)processId)) return true;
            var title = new StringBuilder(64);
            GetWindowText(window, title, title.Capacity);
            if (title.ToString() != "Weave") return true;
            AllowSetForegroundWindow((uint)processId);
            // The HWND can retire or be reused while activation is requested.
            // Check both the actual PID and profile marker immediately before
            // posting; the per-profile message also stays distinct on reuse.
            if (!OwnsProfileWindow(window, (uint)processId)) return true;
            found = PostMessage(window, Message, IntPtr.Zero, IntPtr.Zero);
            return !found;
        }, IntPtr.Zero);
        return found;
    }

    private delegate bool WindowCallback(IntPtr window, IntPtr data);
    [DllImport("user32.dll")] private static extern bool EnumWindows(WindowCallback callback, IntPtr data);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint processId);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr window, StringBuilder text, int capacity);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern uint RegisterWindowMessage(string name);
    [DllImport("user32.dll")] private static extern bool PostMessage(IntPtr window, uint message, IntPtr wParam, IntPtr lParam);
    [DllImport("user32.dll")] private static extern bool AllowSetForegroundWindow(uint processId);
    [DllImport("user32.dll", EntryPoint = "SetPropW", CharSet = CharSet.Unicode, ExactSpelling = true)] private static extern bool SetProp(IntPtr window, string property, IntPtr value);
    [DllImport("user32.dll", EntryPoint = "GetPropW", CharSet = CharSet.Unicode, ExactSpelling = true)] private static extern IntPtr GetProp(IntPtr window, string property);
    [DllImport("user32.dll", EntryPoint = "RemovePropW", CharSet = CharSet.Unicode, ExactSpelling = true)] private static extern IntPtr RemoveProp(IntPtr window, string property);
}
