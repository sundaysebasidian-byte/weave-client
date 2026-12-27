namespace Weave.Windows.Core;

internal readonly record struct ClipboardAddCommit(SubscriptionRecord Record, bool Added);
internal readonly record struct ClipboardImportReceipt(SubscriptionRecord Record, bool AlreadyPresent, ArchivePresentation Presentation);

// A new unnamed paste has no remote/file identity permitting replacement.
// Use an opaque ID, never a persisted digest or substring of pasted secrets.
internal static class AnonymousClipboardImport
{
    internal const string ManualSource = "clipboard://manual";
    private const string SourcePrefix = ManualSource + "/";

    internal static bool IsIndependent(string name, string source) =>
        source == ManualSource && string.IsNullOrWhiteSpace(name);

    internal static bool IsManualSource(string source)
    {
        if (source == ManualSource) return true; // legacy local clipboard record
        if (!source.StartsWith(SourcePrefix, StringComparison.Ordinal)) return false;
        var suffix = source[SourcePrefix.Length..];
        return Guid.TryParseExact(suffix, "N", out var id) && id.ToString("N") == suffix;
    }

    // Exact normalized provider bytes and node metadata, but not the user's
    // display name, previous timestamp or established stable node IDs.
    // A repeat acknowledges the saved record as-is; never silently rewrites it.
    internal static bool SameLocalContents(SubscriptionRecord current, SubscriptionRecord parsed) =>
        IsManualSource(current.Source) && current.ProviderYaml == parsed.ProviderYaml &&
        current.Nodes.Select(n => (n.RawName, n.Name, n.Protocol, n.Index))
            .SequenceEqual(parsed.Nodes.Select(n => (n.RawName, n.Name, n.Protocol, n.Index)));

    internal static string NextDisplayName(string name, IEnumerable<SubscriptionRecord> current)
    {
        var names = current.Select(record => record.Name).ToHashSet(StringComparer.OrdinalIgnoreCase);
        if (!names.Contains(name)) return name;
        // One of count+1 candidates is available. No node addresses, passwords
        // or credentials enter display names or independent source identities.
        for (int suffix = 2; ; suffix++)
        {
            var candidate = name + " " + suffix.ToString(System.Globalization.CultureInfo.InvariantCulture);
            if (!names.Contains(candidate)) return candidate;
        }
    }

    internal static SubscriptionRecord WithFreshIdentity(SubscriptionRecord parsed, Guid identity, string displayName)
    {
        var id = identity.ToString("N");
        return new SubscriptionRecord
        {
            Id = id, Source = SourcePrefix + id, Name = displayName,
            Payload = parsed.Payload, ProviderYaml = parsed.ProviderYaml,
            Nodes = parsed.Nodes.ToList(), UpdatedAt = parsed.UpdatedAt,
        };
    }
}
