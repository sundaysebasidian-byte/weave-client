using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>A subscription address as sites hand it out: plain, or inside another client's one-click import link.</summary>
internal sealed partial record SubscriptionLink(string Address, string? Name)
{
    private static readonly HashSet<string> Clients = new(StringComparer.Ordinal)
    {
        "clash", "clashmeta", "clash-verge", "clashmi", "flclash", "karing", "sing-box", "hiddify", "weave", "mihomo",
        "sub", "v2rayng", "v2raytun", "shadowrocket", "stash", "surge", "happ", "sn",
    };

    [GeneratedRegex("(?<=^|/)(?:https|sub)://.+$", RegexOptions.IgnoreCase)]
    private static partial Regex Wrapped();

    // Many sites forget to encode the address, so its own parameters look like the link's.
    [GeneratedRegex(@"(?:^|&)url=(https://[^?]+\?.+)$", RegexOptions.IgnoreCase)]
    private static partial Regex Unescaped();

    /// <summary>Null for anything else, a Weave transfer invitation included. The address itself is not checked here.</summary>
    internal static SubscriptionLink? Read(string text, int depth = 0)
    {
        var value = text.Trim().TrimStart('\uFEFF').Trim();
        if (depth > 4 || value.Length > 16384 || value.Any(char.IsWhiteSpace) || ShareLink.Parse(value) is not { } link) return null;
        var label = link.Label.NullIfBlank();
        if (link.Scheme == "https") return new(value.Before('#'), label);
        if (!Clients.Contains(link.Scheme) || link.Scheme == "weave" && link.Host.Equals("lan", StringComparison.OrdinalIgnoreCase)) return null;

        var body = value[(value.IndexOf("://", StringComparison.Ordinal) + 3)..];
        if (Wrapped().Match(body) is { Success: true } inner && !body[..inner.Index].Contains('?')) return Read(inner.Value, depth + 1);
        if (Unescaped().Match(link.RawQuery) is { Success: true } raw)
        {
            var source = raw.Groups[1].Value;
            var at = source.LastIndexOf("&name=", StringComparison.Ordinal);
            return at < 0 || source.IndexOf('&', at + 1) >= 0 ? Https(source, label) : Https(source[..at], ImportValues.PercentDecode(source[(at + 6)..]));
        }
        var name = new[] { "name", "remarks", "remark" }.Select(key => ImportValues.Text(link.Query, key)).FirstOrDefault(item => item is not null) ?? label;
        if (ImportValues.Text(link.Query, "url") is { } url) return Https(url, name);
        var path = link.Body.Before('?');
        return link.Scheme == "sub"
            ? ImportValues.DecodeBase64(path) is { } address ? Https(address.Trim(), name) : null
            : Https(ImportValues.PercentDecode(path.After('/')), name);
    }

    private static SubscriptionLink? Https(string address, string? name) =>
        address.StartsWith("https://", StringComparison.OrdinalIgnoreCase) ? new(address.Before('#'), name.NullIfBlank()) : null;
}
