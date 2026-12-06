namespace Weave.Windows.Core;

public sealed record ProxyRegistryBackup(int? Enabled, string? Server, string? Bypass, string OwnedServer);

public static class ProxyRegistryRecovery
{
    // Restore our ownership sentinel (server) last. A failure halfway leaves enough
    // evidence to retry; untouched values and independently edited settings win.
    public static void Apply(ProxyRegistryBackup original, int? enabled, string? server, string? bypass,
        string ownedBypass, Action<int?> restoreEnabled, Action<string?> restoreBypass, Action<string?> restoreServer)
    {
        if (!string.Equals(server, original.OwnedServer, StringComparison.Ordinal)) return;
        if (enabled == 1) restoreEnabled(original.Enabled);
        if (bypass == ownedBypass) restoreBypass(original.Bypass);
        restoreServer(original.Server);
    }
}
