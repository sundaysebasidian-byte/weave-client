using Weave.Windows.Core;
using Microsoft.Win32;
using System.Runtime.InteropServices;
using System.Text.Json;

namespace Weave.Windows;

internal sealed class WindowsSystemProxy
{
    private const string RegistryPath = @"Software\Microsoft\Windows\CurrentVersion\Internet Settings";
    private readonly string _backupPath;
    private readonly object _gate = new();
    private const string OwnedBypass = "<local>;localhost;127.*;10.*;192.168.*";
    public WindowsSystemProxy(string directory) => _backupPath = Path.Combine(directory, "system-proxy-backup.bin");
    public void Enable(int port)
    {
        lock (_gate)
        {
        Recover();
        using var key = Registry.CurrentUser.OpenSubKey(RegistryPath, writable: true) ?? throw new IOException(L.T("无法读取本账户的系统代理设置"));
        if (!string.IsNullOrWhiteSpace(key.GetValue("AutoConfigURL") as string))
            throw new InvalidOperationException(L.T("W-P01：Windows 自动代理脚本可能覆盖浏览器出口。请先在 Windows 代理设置中关闭脚本后重连；Weave 未修改该脚本。"));
        var server = "127.0.0.1:" + port.ToString(System.Globalization.CultureInfo.InvariantCulture);
        // Before the new backup or any new registry write, prove all three
        // original fields are standard, raw, losslessly restorable values.
        var old = ProxyRegistryRecovery.CaptureForEnable(ReadSnapshot(key), server);
        Directory.CreateDirectory(Path.GetDirectoryName(_backupPath)!);
        var plain = JsonSerializer.SerializeToUtf8Bytes(old);
        try { AtomicFile.WriteAllBytes(_backupPath, new WindowsDpapiProtector().Protect(plain)); }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(plain); }
        try
        {
            key.SetValue("ProxyServer", server, RegistryValueKind.String); key.SetValue("ProxyOverride", OwnedBypass, RegistryValueKind.String);
            key.SetValue("ProxyEnable", 1, RegistryValueKind.DWord);
            if (!Notify()) throw new IOException(L.T("W-P02：Windows 未确认系统代理变更，请检查本账户的代理策略。"));
        }
        catch { Recover(); throw; }
        }
    }
    public void Recover()
    {
        lock (_gate)
        {
        if (!File.Exists(_backupPath)) return;
        var plain = new WindowsDpapiProtector().Unprotect(File.ReadAllBytes(_backupPath));
        ProxyRegistryBackup backup;
        try { backup = ProxyRegistryRecovery.ParseBackup(plain); }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(plain); }
        using var key = Registry.CurrentUser.OpenSubKey(RegistryPath, writable: true) ?? throw new IOException(L.T("无法恢复系统代理"));
        // If another client/user changed it, leave their new configuration untouched.
        ProxyRegistryRecovery.ApplyCurrent(backup, () => ReadSnapshot(key), OwnedBypass,
            value => { if (value is int flag) key.SetValue("ProxyEnable", flag, RegistryValueKind.DWord); else key.DeleteValue("ProxyEnable", false); },
            value => Restore(key, "ProxyOverride", value), value => Restore(key, "ProxyServer", value));
        // Keep the encrypted recovery record until Windows confirms the refresh. If a
        // previous attempt restored the values but notification failed, retry notification
        // without overwriting a later owner's settings.
        if (!Notify()) throw new IOException(L.T("系统代理恢复通知失败，恢复记录已保留"));
        File.Delete(_backupPath);
        }
    }
    private static ProxyRegistrySnapshot ReadSnapshot(RegistryKey key)
    {
        // A new external owner must be checked as late as possible immediately
        // before each restoration step. Read our server sentinel last.
        var enabled = ReadField("ProxyEnable");
        var bypass = ReadField("ProxyOverride");
        var server = ReadField("ProxyServer");
        return new(enabled, server, bypass);

        ProxyRegistryField ReadField(string name) => ProxyRegistryRead.Field(
            () => key.GetValueNames().Contains(name, StringComparer.OrdinalIgnoreCase),
            () => (ProxyRegistryRawKind)(int)key.GetValueKind(name),
            () => key.GetValue(name, null, RegistryValueOptions.DoNotExpandEnvironmentNames));
    }

    private static void Restore(RegistryKey key, string name, string? value)
    { if (value is null) key.DeleteValue(name, false); else key.SetValue(name, value, RegistryValueKind.String); }
    private static bool Notify()
    {
        var changed = InternetSetOption(IntPtr.Zero, 39, IntPtr.Zero, 0);
        var refreshed = InternetSetOption(IntPtr.Zero, 37, IntPtr.Zero, 0);
        return changed && refreshed;
    }
    [DllImport("wininet.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool InternetSetOption(IntPtr handle, int option, IntPtr buffer, int length);
}
