using System.Runtime.InteropServices;
using Weave.Windows.Core;

namespace Weave.Windows;

// Reads the signed-in user's settings for the active network connection. This API does
// not resolve a PAC, choose a proxy for a URL, send traffic, or set any Windows option.
internal static class WindowsProxyObservation
{
    [StructLayout(LayoutKind.Sequential)]
    private struct Config { internal int AutoDetect; internal nint Pac; internal nint Proxy; internal nint Bypass; }

    [DllImport("winhttp.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool WinHttpGetIEProxyConfigForCurrentUser(out Config config);

    [DllImport("kernel32.dll")]
    private static extern nint GlobalFree(nint memory);

    internal static SystemProxyEvidence? Read(int expectedPort)
    {
        if (!WinHttpGetIEProxyConfigForCurrentUser(out var config)) return null;
        try
        {
            var automatic = config.AutoDetect != 0 || (config.Pac != 0 && Marshal.ReadInt16(config.Pac) != 0);
            return SystemProxyEvidence.Inspect(expectedPort, Marshal.PtrToStringUni(config.Proxy), automatic)
                with { Bypass = ReadBypass(config.Bypass) };
        }
        finally
        {
            if (config.Pac != 0) GlobalFree(config.Pac);
            if (config.Proxy != 0) GlobalFree(config.Proxy);
            if (config.Bypass != 0) GlobalFree(config.Bypass);
        }
    }
    // The API owns a NUL-terminated UTF-16 string, freed in Read's finally.
    // Limit copying before allocation; never keep the actual list in evidence.
    internal static ManualProxyBypass ReadBypass(nint pointer)
    {
        if (pointer == 0) return ManualProxyBypass.None;
        for (int count = 0; count <= SystemProxyEvidence.BypassCharacterLimit; count++)
            if (Marshal.ReadInt16(pointer, count * sizeof(char)) == 0)
                return SystemProxyEvidence.InspectBypass(Marshal.PtrToStringUni(pointer, count));
        return ManualProxyBypass.Unknown;
    }
}
