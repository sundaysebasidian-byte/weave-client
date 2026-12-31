using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>
/// <c>scheme://user@host:port/path?query#label</c>, read the way clients write it. <see cref="Uri"/> refuses raw
/// spaces, underscores in host names and Hysteria port ranges, all of which occur in working subscriptions.
/// </summary>
internal sealed partial class ShareLink
{
    internal required string Scheme { get; init; }
    /// <summary>Everything between <c>://</c> and the label.</summary>
    internal required string Body { get; init; }
    /// <summary>Still percent-encoded: only a literal colon separates user from password.</summary>
    internal string? UserInfo { get; private init; }
    internal string Host { get; private init; } = "";
    internal string? PortText { get; private init; }
    internal string RawQuery { get; private init; } = "";
    internal string Label { get; private init; } = "";
    /// <summary>Keys are lower case, since generators disagree about <c>serviceName</c> or <c>allowInsecure</c>.</summary>
    internal Fields Query { get; private init; } = ImportValues.NoFields;

    internal int? Port => ImportValues.AsInt(PortText) is { } port and >= 1 and <= 65535 ? port : null;
    internal string Name => Label.NullIfBlank() ?? L.F($"{Scheme} 节点");
    internal string User => ImportValues.PercentDecode(UserInfo ?? "");

    /// <summary>User and password; a single Base64 value holding both is also common.</summary>
    internal (string User, string? Password) Login()
    {
        var raw = UserInfo ?? "";
        if (raw.Contains(':')) return (ImportValues.PercentDecode(raw.Before(':')), ImportValues.PercentDecode(raw.After(':')));
        if (ImportValues.DecodeBase64(raw) is { } decoded && decoded.Contains(':') && !decoded.Any(char.IsControl))
            return (decoded.Before(':'), decoded.After(':'));
        return (ImportValues.PercentDecode(raw), null);
    }

    [GeneratedRegex("^[A-Za-z][A-Za-z0-9+.-]*$")]
    private static partial Regex SchemePattern();

    internal static string? SchemeOf(string line)
    {
        var end = line.IndexOf("://", StringComparison.Ordinal);
        return end is >= 1 and <= 32 && SchemePattern().IsMatch(line[..end]) ? line[..end].ToLowerInvariant() : null;
    }

    internal static ShareLink? Parse(string line)
    {
        if (SchemeOf(line) is not { } scheme) return null;
        var rest = line[(scheme.Length + 3)..];
        var body = rest.Before('#');
        var beforeQuery = body.Before('?');
        // Unescaped Base64 user names may contain a slash, and paths may contain an @.
        var slash = beforeQuery.IndexOf('/');
        var at = slash < 0 ? -1 : beforeQuery.LastIndexOf('@', slash);
        if (at < 0) at = beforeQuery.LastIndexOf('@');
        var (host, port) = SplitAuthority(beforeQuery[(at + 1)..].Before('/'));
        var rawQuery = body.After('?');
        return new()
        {
            Scheme = scheme, Body = body, UserInfo = at < 0 ? null : beforeQuery[..at], Host = host, PortText = port,
            RawQuery = rawQuery, Label = ImportValues.PercentDecode(rest.After('#')),
            // Links copied from a web page can still contain HTML entities.
            Query = ReadQuery(rawQuery, value => ImportValues.PercentDecode(value, form: true)),
        };
    }

    internal static Dictionary<string, object?> ReadQuery(string raw, Func<string, string> decode)
    {
        var result = new Dictionary<string, object?>(StringComparer.Ordinal);
        foreach (var pair in raw.Split('&'))
        {
            if (pair.IndexOf('=') < 1) continue;
            var key = ImportValues.PercentDecode(pair.Before('='), form: true).ToLowerInvariant();
            result[key.StartsWith("amp;", StringComparison.Ordinal) ? key[4..] : key] = decode(pair.After('='));
        }
        return result;
    }

    internal static (string Host, string? Port) SplitAuthority(string authority)
    {
        if (authority.StartsWith('['))
        {
            var end = authority.IndexOf(']');
            // Dropping another suffix would silently substitute the protocol's default port.
            if (end < 0 || end + 1 < authority.Length && authority[end + 1] != ':') return ("", null);
            return (authority[1..end], end + 1 < authority.Length ? authority[(end + 2)..] : null);
        }
        var colon = authority.LastIndexOf(':');
        return colon < 0 ? (ImportValues.PercentDecode(authority), null)
            : (ImportValues.PercentDecode(authority[..colon]), authority[(colon + 1)..]);
    }
}
