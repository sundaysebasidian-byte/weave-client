namespace Weave.Windows.Core;

// Local config evidence, not a request, browser policy inspection or proof of routing.
// "Weave" denotes a literal match to the address written by WindowsSystemProxy.Enable,
// not a DNS or routing assertion: e.g. localhost and a zero-padded port may be equivalent.
// Never retain raw proxy/PAC/bypass strings in this result.
internal enum LocalProxyHandshake { Stale, ConnectNotEstablished, HandshakeIncomplete, UnexpectedResponse, Answered }
internal enum ManualWebProxy { Unknown, None, Weave, Other, HttpOnlyWeave, HttpsOnlyWeave }
internal enum ManualProxyBypass { Unknown, None, ExactWeave, Other, StandaloneWildcard }

// The manual web-proxy setting is installed in both connection modes. Its ownership
// and the kernel TUN route are separate observations, not substitutes for one another.
internal sealed record SystemProxySnapshot(bool Current, bool UsesTun, SystemProxyEvidence? Evidence)
{
    internal static async Task<LocalProxyHandshake> CheckLocalPortAsync(ConnectionEndpoint? endpoint, Func<bool> stillCurrent,
        Func<int, CancellationToken, Task<LocalProxyHandshake>> probe, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (endpoint is not { MixedPort: >= 1 and <= 65535 } || !stillCurrent()) return LocalProxyHandshake.Stale;
        var outcome = await probe(endpoint.MixedPort, token);
        token.ThrowIfCancellationRequested();
        return !stillCurrent() ? LocalProxyHandshake.Stale : outcome;
    }

    internal static async Task<SystemProxySnapshot> ReadAsync(ConnectionEndpoint? endpoint, Func<bool> stillCurrent,
        Func<int, Task<SystemProxyEvidence?>> read)
    {
        if (endpoint is null || !stillCurrent()) return new(false, false, null);
        var evidence = await read(endpoint.MixedPort);
        return stillCurrent() ? new(true, endpoint.RequiresTun, evidence) : new(false, false, null);
    }
}
// The manual proxy settings may change on the same endpoint and port after a
// network revision. A once-retired panel cannot be reactivated by a later
// equal-value endpoint, even if its caller still holds an old callback.
internal sealed class SystemProxyPanelLease(ConnectionEndpoint endpoint, long revision)
{
    private readonly DiagnosticEvidenceIdentity _identity = new(endpoint, revision);
    private int _retired;
    internal bool IsRetired => Volatile.Read(ref _retired) != 0;
    internal void Retire() => Interlocked.Exchange(ref _retired, 1);

    internal bool CanUse(Func<long> readRevision, Func<ConnectionEndpoint?> readEndpoint, Func<bool> eligible)
    {
        if (IsRetired) return false;
        if (endpoint.MixedPort is < 1 or > 65535 ||
            DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, _identity, readRevision, readEndpoint, eligible))
        {
            Retire();
            return false;
        }
        return !IsRetired;
    }
}

internal sealed record SystemProxyEvidence(ManualWebProxy Manual, bool Automatic,
    ManualProxyBypass Bypass = ManualProxyBypass.Unknown)
{
    // Shared with the writer, for a literal comparison only. No bypass policy
    // is evaluated or modified by the snapshot.
    internal const string OwnedBypass = "<local>;localhost;127.*;10.*;192.168.*";
    internal const int BypassCharacterLimit = 8192;

    internal static ManualProxyBypass InspectBypass(string? bypass)
    {
        if (bypass is null) return ManualProxyBypass.None;
        if (bypass.Length > BypassCharacterLimit || bypass.Any(char.IsControl)) return ManualProxyBypass.Unknown;
        if (string.IsNullOrWhiteSpace(bypass)) return ManualProxyBypass.None;
        if (string.Equals(bypass, OwnedBypass, StringComparison.Ordinal)) return ManualProxyBypass.ExactWeave;
        // Only describe a literal standalone wildcard. Neither this nor a
        // literal default match proves how a browser handles any destination.
        return bypass.Split([';', ' '], StringSplitOptions.RemoveEmptyEntries).Any(part => part == "*")
            ? ManualProxyBypass.StandaloneWildcard : ManualProxyBypass.Other;
    }

    internal string BypassMessage => L.T(Bypass switch
    {
        ManualProxyBypass.None => "Windows 未返回手动代理绕过列表；实际浏览器路径仍需核验。",
        ManualProxyBypass.ExactWeave => "手动代理绕过列表文本与 Weave 默认值完全一致；尚未核验浏览器实际路径。",
        ManualProxyBypass.StandaloneWildcard => "手动代理绕过列表含单独的 * 通配符，可能导致广泛绕过代理。请检查 Windows 代理例外设置。",
        ManualProxyBypass.Other => "手动代理绕过列表文本不同于 Weave 默认值；若网页异常，请检查 Windows 代理例外设置。",
        _ => "无法核对 Windows 手动代理绕过列表；实际浏览器路径未知。",
    });


    internal static SystemProxyEvidence Inspect(int expectedPort, string? manualProxy, bool automatic)
    {
        if (expectedPort is < 1 or > 65535) return new(ManualWebProxy.Unknown, automatic);
        if (string.IsNullOrWhiteSpace(manualProxy)) return new(ManualWebProxy.None, automatic);
        if (manualProxy.Length > 8192) return new(ManualWebProxy.Unknown, automatic);
        var expected = "127.0.0.1:" + expectedPort.ToString(System.Globalization.CultureInfo.InvariantCulture);
        var raw = manualProxy.Trim();
        // Only assert an endpoint for unambiguous single-authority settings. Leave URI lists,
        // fallback chains, credentials and other schemes unknown, without DNS or PAC resolution.
        static bool Simple(string authority)
        {
            int split=authority.LastIndexOf(':');
            if (split < 1 || split == authority.Length-1) return false;
            var host = authority[..split];
            if (host.Any(c => !char.IsAsciiLetterOrDigit(c) && c is not '.' and not '-')) return false;
            return authority[(split+1)..].All(char.IsAsciiDigit) &&
                int.TryParse(authority.AsSpan(split+1), out var port) && port is >= 1 and <= 65535;
        }
        ManualWebProxy Endpoint(string x) => !Simple(x) ? ManualWebProxy.Unknown :
            x.Equals(expected, StringComparison.Ordinal) ? ManualWebProxy.Weave : ManualWebProxy.Other;
        if (!raw.Contains('=')) return new(Endpoint(raw), automatic);
        var map = new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
        foreach (var token in raw.Split(';', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries))
        {
            var eq=token.IndexOf('=');
            if(eq<1 || eq!=token.LastIndexOf('=') || !map.TryAdd(token[..eq].Trim(), token[(eq+1)..].Trim()))
                return new(ManualWebProxy.Unknown, automatic);
        }
        if (map.Count != 2 || !map.TryGetValue("http",out var http) || !map.TryGetValue("https",out var https))
            return new(ManualWebProxy.Unknown, automatic);
        var a=Endpoint(http); var b=Endpoint(https);
        return new((a, b) switch
        {
            (ManualWebProxy.Weave, ManualWebProxy.Weave) => ManualWebProxy.Weave,
            (ManualWebProxy.Weave, ManualWebProxy.Other) => ManualWebProxy.HttpOnlyWeave,
            (ManualWebProxy.Other, ManualWebProxy.Weave) => ManualWebProxy.HttpsOnlyWeave,
            (ManualWebProxy.Other, ManualWebProxy.Other) => ManualWebProxy.Other,
            _ => ManualWebProxy.Unknown
        }, automatic);
    }
}
