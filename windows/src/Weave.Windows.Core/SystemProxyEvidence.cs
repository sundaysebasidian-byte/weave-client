namespace Weave.Windows.Core;

// Local config evidence, not a request, browser policy inspection or proof of routing.
// Never retain raw proxy/PAC/bypass strings in this result.
internal enum ManualWebProxy { Unknown, None, Weave, Other }
internal sealed record SystemProxyEvidence(ManualWebProxy Manual, bool Automatic)
{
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
        return new(a == ManualWebProxy.Unknown || b == ManualWebProxy.Unknown ? ManualWebProxy.Unknown :
            a == ManualWebProxy.Weave && b == ManualWebProxy.Weave ? ManualWebProxy.Weave : ManualWebProxy.Other, automatic);
    }
}
