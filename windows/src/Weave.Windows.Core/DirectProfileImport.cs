namespace Weave.Windows.Core;

internal enum ProfileImportDisposition { Added, Updated, Unchanged, Declined }
internal readonly record struct ProfileImportReceipt(SubscriptionRecord Record,
    ProfileImportDisposition Disposition, ArchivePresentation Presentation = ArchivePresentation.Published);

// An import names a source, not an arbitrary row with a matching historical
// hash. An edited profile may retain the ID of its old URL. Named manual
// clipboard profiles are the one deliberately name-scoped source.
internal static class DirectProfileImport
{
    internal const string ConflictMessage = "无法唯一核对同源订阅，或本地订阅已变化。本次未保存，请重新打开 Weave 核对。";
    internal const string ReviewRequiredMessage = "已有同源订阅。内容变化必须先预览并确认替换。";

    internal static bool SameIdentity(SubscriptionRecord a, SubscriptionRecord b) =>
        string.Equals(a.Source, b.Source, StringComparison.Ordinal) &&
        (b.Source != AnonymousClipboardImport.ManualSource || string.Equals(a.Name, b.Name, StringComparison.Ordinal));

    internal static SubscriptionRecord? Existing(IReadOnlyList<SubscriptionRecord> library, SubscriptionRecord incoming)
    {
        var matches = library.Where(row => SameIdentity(row, incoming)).Take(2).ToArray();
        if (matches.Length == 0) return null;
        if (matches.Length != 1 || library.Count(row => row.Id == matches[0].Id) != 1)
            throw new InvalidOperationException(L.T(ConflictMessage));
        return matches[0];
    }

    // If a different source owns the old deterministic hash, add an independent
    // opaque provider ID rather than updating that provider. The vault repeats
    // both checks under lock before writing.
    internal static SubscriptionRecord IndependentIdentity(SubscriptionRecord incoming, IReadOnlyList<SubscriptionRecord> library)
    {
        if (!library.Any(row => row.Id == incoming.Id)) return incoming;
        for (int attempt = 0; attempt < 8; attempt++)
        {
            var id = Guid.NewGuid().ToString("N");
            if (library.Any(row => row.Id == id)) continue;
            var independent = new SubscriptionRecord
            {
                Id = id, Name = incoming.Name, Source = incoming.Source, Payload = incoming.Payload,
                ProviderYaml = incoming.ProviderYaml, Nodes = incoming.Nodes.ToList(), UpdatedAt = incoming.UpdatedAt, Skipped = incoming.Skipped, Options = incoming.Options,
            };
            independent.AcceptProviderUsageFrom(incoming);
            return independent;
        }
        throw new InvalidOperationException(L.T(ConflictMessage));
    }
}
