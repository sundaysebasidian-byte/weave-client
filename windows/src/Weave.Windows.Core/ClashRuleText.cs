using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>Turns the rules of a Clash configuration, whole or copied, into rules that Weave edits.</summary>
internal sealed record ClashRuleText(string Text, int Kept, int Skipped)
{
    private const int MaxRules = 2000;

    /// <summary>Null when the text holds nothing to convert.</summary>
    internal static ClashRuleText? Convert(string text)
    {
        var groups = new Dictionary<string, string>(StringComparer.Ordinal);
        var lines = Document(text, groups) ?? text.Split('\n', '\r').Select(line => line.Trim());
        var kept = new List<string>();
        var (skipped, foreign) = (0, false);
        foreach (var raw in lines)
        {
            var line = raw.StartsWith('-') ? raw[1..].Trim() : raw;
            foreign |= line.Length != raw.Length;
            line = line.Trim('"', '\'');
            if (line.Length == 0 || line[0] == '#' || line == "rules:") continue;
            var fields = line.Split(',', StringSplitOptions.TrimEntries);
            // Weave has its own default exit.
            if (fields[0].ToUpperInvariant() is "MATCH" or "FINAL") { foreign = true; continue; }
            var policy = fields.Length > 2 ? Policy(fields[2], groups) : "";
            foreign |= fields.Length > 2 && policy != fields[2];
            var candidate = string.Join(",", fields.Take(2).Append(policy).Concat(fields.Skip(3)));
            try
            {
                var rule = DomainRoute.Parse(candidate).Single();
                var next = $"{rule.Kind},{rule.Value},{rule.Target}";
                if (!kept.Contains(next, StringComparer.Ordinal)) { if (kept.Count < MaxRules) kept.Add(next); else skipped++; }
            }
            catch (Exception error) when (error is InvalidDataException or InvalidOperationException) { skipped++; foreign = true; }
        }
        return foreign && kept.Count > 0 ? new(string.Join('\n', kept), kept.Count, skipped) : null;
    }

    private static IEnumerable<string>? Document(string text, Dictionary<string, string> groups)
    {
        if (!text.Contains("rules:", StringComparison.Ordinal)) return null;
        YamlMappingNode root;
        try { root = ClashPayloadParser.Read(text); }
        catch (InvalidDataException) { return null; }
        if (ClashPayloadParser.Find(root, "rules") is not YamlSequenceNode rules) return null;
        // What a group does by default is its first member.
        if (ClashPayloadParser.Find(root, "proxy-groups") is YamlSequenceNode list)
            foreach (var group in list.Children.OfType<YamlMappingNode>())
                if (ClashPayloadParser.Scalar(group, "name") is { } name && ClashPayloadParser.Find(group, "proxies") is YamlSequenceNode { Children: [YamlScalarNode { Value: { } first }, ..] })
                    groups[name] = first;
        return rules.Children.OfType<YamlScalarNode>().Select(rule => rule.Value ?? "").ToArray();
    }

    private static string Policy(string name, Dictionary<string, string> groups)
    {
        for (var step = 0; step < 8 && groups.TryGetValue(name, out var first); step++) name = first;
        return name.ToUpperInvariant() switch { "DIRECT" => "DIRECT", "REJECT" or "REJECT-DROP" or "REJECT-TINYGIF" => "REJECT", _ => "PROXY" };
    }
}
