using System.Text.Json;

namespace Weave.Windows.Core;

// A sample of lifetime counters on currently open rows, never a ledger of completed flows.
public sealed record ActiveAppBytes(string? Name, int Connections, long Download, long Upload)
{
    // A measured zero-byte group has a real zero share only when the observed total is positive.
    internal double? ObservedSharePercent(decimal total) => total <= 0 ? null :
        (double)(((decimal)Download + Upload) * 100 / total);

    // Search the label that the user can see, never the process path, host or controller row.
    public bool MatchesInspectorFilter(string query, string unidentifiedLabel) =>
        (Name ?? unidentifiedLabel).Contains(query.Trim(), StringComparison.OrdinalIgnoreCase);
}
public sealed record ActiveAppTraffic(ActiveAppBytes[] ProxyApps, int Direct, int Unclassified)
{
    // Keep this derived value out of the broker payload. At most 100 validated groups
    // contribute; their byte counts can sum above Int64 even when each group fits.
    internal (decimal Down, decimal Up) ObservedBytes()
    {
        decimal down = 0, up = 0;
        foreach (var app in ProxyApps) { down += app.Download; up += app.Upload; }
        return (down, up);
    }

    internal bool IsValid(int visible) =>
        ProxyApps is { Length: <= MihomoController.ConnectionRows } && Direct >= 0 && Unclassified >= 0 &&
        ProxyApps.All(x => x is { Connections: > 0, Download: >= 0, Upload: >= 0 } &&
            (x.Name is null || IsSafeName(x.Name))) &&
        ProxyApps.Select(x => x.Name).Distinct(StringComparer.OrdinalIgnoreCase).Count() == ProxyApps.Length &&
        (long)Direct + Unclassified + ProxyApps.Sum(x => (long)x.Connections) == visible;

    // Never derive an app name from processPath; even malformed or spoofed values must
    // not expose a directory, URI, control/bidi character or arbitrary controller text.
    internal static bool IsSafeName(string? value) => value is { Length: > 4 and <= 96 }
        && value.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)
        && !char.IsWhiteSpace(value[0]) && value.All(c => char.IsLetterOrDigit(c) || c is ' ' or '.' or '-' or '_' or '(' or ')');
}

internal enum ObservedRouteDraftState { Unavailable, AlreadySaved, ConfirmReplacement, Ready }

internal static class ObservedRouteDraft
{
    internal static ObservedRouteDraftState Assess(string? observed, string currentDraft, IEnumerable<WindowsAppRoute> routes)
    {
        if (!ActiveAppTraffic.IsSafeName(observed)) return ObservedRouteDraftState.Unavailable;
        return AssessValidatedName(observed!, currentDraft, routes);
    }

    internal static ObservedRouteDraftState AssessValidatedName(string observed, string currentDraft, IEnumerable<WindowsAppRoute> routes)
    {
        if (routes.Any(r => string.Equals(r.ProcessName, observed, StringComparison.OrdinalIgnoreCase)))
            return ObservedRouteDraftState.AlreadySaved;
        return string.IsNullOrWhiteSpace(currentDraft) || string.Equals(currentDraft.Trim(), observed, StringComparison.OrdinalIgnoreCase)
            ? ObservedRouteDraftState.Ready : ObservedRouteDraftState.ConfirmReplacement;
    }
}

internal sealed class ActiveAppSample(IReadOnlySet<string> sessionProxyLeaves)
{
    private readonly Dictionary<string, (string? Name, int Connections, long Download, long Upload)> _proxy = new(StringComparer.OrdinalIgnoreCase);
    private int _direct, _unknown;
    private bool _overflow;
    internal void Add(JsonElement row, JsonElement meta, long? down, long? up)
    {
        // Mihomo v1.19.30 constant.Chain.Last() = chain[0], the concrete outbound,
        // not the group display name. Only trust actual provider/chain leaves from this session.
        var leaf = row.TryGetProperty("chains", out var chain) && chain.ValueKind == JsonValueKind.Array &&
            chain.GetArrayLength() > 0 && chain[0].ValueKind == JsonValueKind.String ? chain[0].GetString() : null;
        if (leaf == "DIRECT") { ++_direct; return; }
        if (leaf is null || !sessionProxyLeaves.Contains(leaf) || down is null || up is null) { ++_unknown; return; }
        var process = meta.TryGetProperty("process", out var p) && p.ValueKind == JsonValueKind.String ? p.GetString() : null;
        string key = ActiveAppTraffic.IsSafeName(process) ? process! : "";
        if (!_proxy.TryGetValue(key, out var old)) old = (key.Length == 0 ? null : key, 0, 0, 0);
        if (old.Download > long.MaxValue - down.Value || old.Upload > long.MaxValue - up.Value) { _overflow = true; return; }
        // Retain the first observed safe display casing; allocation of the
        // public immutable record belongs to the final bounded snapshot.
        _proxy[key] = (old.Name, old.Connections + 1, old.Download + down.Value, old.Upload + up.Value);
    }
    internal ActiveAppTraffic? Finish()
    {
        if (_overflow) return null;
        var rows = new ActiveAppBytes[_proxy.Count];
        int i = 0;
        foreach (var app in _proxy.Values)
            rows[i++] = new(app.Name, app.Connections, app.Download, app.Upload);
        // Group keys are unique OrdinalIgnoreCase (one null group at most).
        // Thus total then name strictly orders distinct groups; no stable
        // tie rule changes. Sort this one final owned array in place.
        Array.Sort(rows, static (a, b) =>
        {
            int byBytes = ((decimal)b.Download + b.Upload).CompareTo((decimal)a.Download + a.Upload);
            return byBytes != 0 ? byBytes : StringComparer.OrdinalIgnoreCase.Compare(a.Name, b.Name);
        });
        return new(rows, _direct, _unknown);
    }
}
