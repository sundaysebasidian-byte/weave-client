using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core;

/// <summary>The last quota that each provider reported, so that it is still there after Weave was closed.</summary>
internal sealed class ProviderUsageStore(string path, ISecretProtector protector)
{
    private const int MaxFileBytes = 1024 * 1024;

    // A subscription keeps its id when its address is edited, but a quota belongs to the address that reported it.
    private static string Key(SubscriptionRecord record) =>
        record.Id + ":" + Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(record.Source)))[..16];

    internal void Restore(IEnumerable<SubscriptionRecord> records)
    {
        if (!File.Exists(path) || new FileInfo(path).Length > MaxFileBytes) return;
        var saved = JsonSerializer.Deserialize<Dictionary<string, ProviderUsageRead>>(protector.Unprotect(File.ReadAllBytes(path)));
        foreach (var record in records)
            if (record.ProviderUsage is null && saved?.GetValueOrDefault(Key(record)) is { Observation: not null } reading) record.AcceptProviderUsage(reading);
    }

    internal void Save(IEnumerable<SubscriptionRecord> records)
    {
        var current = records.Where(record => record.ProviderUsage?.Observation is not null)
            .DistinctBy(Key).ToDictionary(Key, record => record.ProviderUsage!);
        AtomicFile.WriteAllBytes(path, protector.Protect(JsonSerializer.SerializeToUtf8Bytes(current)));
    }
}
