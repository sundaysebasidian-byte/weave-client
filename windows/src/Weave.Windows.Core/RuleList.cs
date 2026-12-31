using System.Net;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>
/// The rules of a list that others keep on the web: domains, networks or classical Clash rules, one per line or in a YAML payload.
/// A line of <paramref name="Entries"/> is a name as the core writes it ("+.example.com" with everything under it), a network or a keyword rule.
/// </summary>
internal sealed record RuleList(string Entries, int Count, int Skipped)
{
    internal const int MaxEntries = 400_000, MaxBytes = 16 * 1024 * 1024;
    private const string Keyword = "DOMAIN-KEYWORD,";

    /// <summary>Lines that Weave cannot use are left out and counted.</summary>
    internal static RuleList Parse(string text)
    {
        var entries = new List<string>();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        var skipped = 0;
        foreach (var raw in Payload(text) ?? text.Split('\n').AsEnumerable())
        {
            var line = raw.Trim().Trim('\'', '"', '\uFEFF');
            if (line.Length == 0 || line[0] is '#' or ';' || line.StartsWith("//", StringComparison.Ordinal)) continue;
            if (Entry(line) is not { } entry) { skipped++; continue; }
            if (seen.Add(entry)) entries.Add(entry);
            if (entries.Count > MaxEntries) throw new InvalidDataException(L.F($"规则列表超过 {MaxEntries} 条。"));
        }
        // A web page is not a list, even if a word in it looks like a name.
        if (entries.Count == 0 || skipped > entries.Count) throw new InvalidDataException(L.T("这个链接里没有能用的规则列表。"));
        return new(string.Join('\n', entries), entries.Count, skipped);
    }

    internal static bool IsValid(string entries)
    {
        var lines = entries.Split('\n');
        return lines.Length <= MaxEntries && lines.All(line => Entry(line) == line);
    }

    private static IEnumerable<string>? Payload(string text)
    {
        if (!text.Contains("payload:", StringComparison.Ordinal)) return null;
        // Published lists have one plain entry per line; reading 100,000 of them as YAML takes seconds.
        var lines = text.Split('\n').Select(line => line.Trim()).Where(line => line.Length > 0 && line[0] != '#').ToArray();
        if (lines is ["payload:", .. var rest] && rest.All(line => line.StartsWith("- ", StringComparison.Ordinal))) return rest.Select(line => line[2..].Before('#'));
        return ClashPayloadParser.Find(ClashPayloadParser.Read(text), "payload") is YamlSequenceNode list
            ? list.Children.Select(item => (item as YamlScalarNode)?.Value ?? "?") : null;
    }

    private static string? Entry(string line)
    {
        if (!line.Contains(',')) return line.Contains('/') ? Network(line) : Name(line);
        var fields = line.Split(',', StringSplitOptions.TrimEntries);
        return fields[0].ToUpperInvariant() switch
        {
            "DOMAIN" => Name(fields[1]) is { } exact && char.IsAsciiLetterOrDigit(exact[0]) ? exact : null,
            "DOMAIN-SUFFIX" => Name("+." + fields[1].TrimStart('.')),
            "DOMAIN-KEYWORD" when fields[1].Length is > 0 and <= 128 && fields[1].All(IsNameCharacter) => Keyword + fields[1].ToLowerInvariant(),
            "IP-CIDR" or "IP-CIDR6" => Network(fields[1]),
            _ => null,
        };
    }

    private static string? Network(string text) => IPNetwork.TryParse(text, out var network) ? network.ToString() : null;

    private static string? Name(string text)
    {
        var plain = text.StartsWith("+.", StringComparison.Ordinal) || text.StartsWith("*.", StringComparison.Ordinal) ? text[2..] : text.StartsWith('.') ? text[1..] : text;
        if (plain.Length is 0 or > 253 || !plain.All(IsNameCharacter) || plain.Split('.').Any(label => label.Length is 0 or > 63)) return null;
        return text.ToLowerInvariant();
    }

    private static bool IsNameCharacter(char character) => char.IsAsciiLetterOrDigit(character) || character is '.' or '-' or '_';

    /// <summary>The parts that the core reads as providers of different kinds.</summary>
    internal static IEnumerable<(string Suffix, string Behavior, string[] Entries)> Providers(string entries)
    {
        var kinds = entries.Split('\n').ToLookup(entry => entry.StartsWith(Keyword, StringComparison.Ordinal) ? 'k' : entry.Contains('/') ? 'n' : 'd');
        if (kinds.Contains('d')) yield return ("", "domain", kinds['d'].ToArray());
        if (kinds.Contains('k')) yield return ("-key", "classical", kinds['k'].ToArray());
        if (kinds.Contains('n')) yield return ("-ip", "ipcidr", kinds['n'].ToArray());
    }
}
