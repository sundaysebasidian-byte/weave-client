using Microsoft.Win32;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>Weave's entry in the current user's list of apps that start after signing in.</summary>
internal static class SignInStartEntry
{
    private const string Run = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string Switches = @"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run";
    private const string Name = "Weave";

    internal static bool Enabled
    {
        get
        {
            using var run = Registry.CurrentUser.OpenSubKey(Run);
            using var switches = Registry.CurrentUser.OpenSubKey(Switches);
            return SignInStart.Executable(run?.GetValue(Name) as string) is not null && SignInStart.Approved(switches?.GetValue(Name) as byte[]);
        }
    }

    internal static void Set(bool enabled)
    {
        using var run = Registry.CurrentUser.CreateSubKey(Run);
        if (enabled) run.SetValue(Name, SignInStart.Command(Environment.ProcessPath!));
        else run.DeleteValue(Name, throwOnMissingValue: false);
        using var switches = Registry.CurrentUser.OpenSubKey(Switches, writable: true);
        switches?.DeleteValue(Name, throwOnMissingValue: false);
    }

    internal static void Refresh()
    {
        using var run = Registry.CurrentUser.OpenSubKey(Run, writable: true);
        if (Environment.ProcessPath is { } path && SignInStart.Outdated(run?.GetValue(Name) as string, path, File.Exists))
            run!.SetValue(Name, SignInStart.Command(path));
    }
}
