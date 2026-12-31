using System.Text.Json;
using System.Security.Cryptography;

namespace Weave.Windows.Core;

public interface ISecretProtector
{
    byte[] Protect(byte[] plaintext);

    byte[] Unprotect(byte[] ciphertext);
}

public sealed class SubscriptionVault
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web)
    {
        WriteIndented = false,
    };

    private readonly string _path;
    private readonly ISecretProtector _protector;
    private readonly object _gate = new();

    // One most-recent reviewed replacement per source, bounded across sources.
    // No persistent second vault and no additional plaintext secrets. The newest
    // sole slot may exceed the shared budget (the legacy single-slot behavior).
    internal const int MaxUndoSources = 8, UndoBudgetBytes = 16 * 1024 * 1024;
    private sealed record UndoSlot(string Id, byte[] Previous, byte[] CurrentDigest, string? RenamedDisplayName);
    private readonly List<UndoSlot> _undo = [];
    public string? UndoableId { get { lock (_gate) return _undo.Count == 0 ? null : _undo[^1].Id; } }
    public IReadOnlyList<string> UndoableIds { get { lock (_gate) return _undo.AsEnumerable().Reverse().Select(row => row.Id).ToArray(); } }

    public SubscriptionVault(string path, ISecretProtector protector)
    {
        _path = path;
        _protector = protector;
    }

    public IReadOnlyList<SubscriptionRecord> List()
    {
        lock (_gate)
        {
            return ListUnsafe();
        }
    }

    // Retry only: compare the exact already offered profile against the
    // current durable snapshot under the existing read lock. No write, undo,
    // or auto reload. A later external write is still checked at commit.
    internal bool MatchesCurrent(SubscriptionRecord expected, CancellationToken token)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            var records = ListUnsafe();
            token.ThrowIfCancellationRequested();
            return records.Any(record => SameProfile(record, expected));
        }
    }

    public void Upsert(SubscriptionRecord record)
    {
        lock (_gate)
        {
            var records = ListUnsafe();
            var index = records.FindIndex(item => item.Id.Equals(record.Id, StringComparison.Ordinal));
            if (index >= 0)
            {
                records[index] = record;
            }
            else
            {
                records.Add(record);
            }

            SaveUnsafe(records);
            ForgetUndo(record.Id);
        }
    }


    // The whole comparison/add decision is under the existing vault lock.
    // No legacy record, undo slot or same-name item is ever replaced here.
    internal ClipboardAddCommit AddAnonymousClipboard(SubscriptionRecord parsed, CancellationToken token)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            if (parsed.Source != AnonymousClipboardImport.ManualSource)
                throw new InvalidDataException(L.T("无法识别匿名本地订阅"));
            var records = ListUnsafe();
            var matches = records.Where(record => AnonymousClipboardImport.SameLocalContents(record, parsed)).Take(2).ToArray();
            token.ThrowIfCancellationRequested();
            if (matches.Length > 1)
                throw new InvalidOperationException(L.T("已有多份相同的本地订阅，请在订阅页选择现有记录。未重复导入。"));
            if (matches.Length == 1) return new(matches[0], false);
            var added = AnonymousClipboardImport.WithFreshIdentity(parsed, Guid.NewGuid(),
                AnonymousClipboardImport.NextDisplayName(parsed.Name, records));
            if (records.Any(record => record.Id == added.Id || record.Source == added.Source))
                throw new InvalidOperationException(L.T("无法为本地订阅创建独立标识，请重试。"));
            records.Add(added);
            token.ThrowIfCancellationRequested();
            SaveUnsafe(records); // a started atomic write is acknowledged even if canceled
            return new(added, true);
        }
    }

    // Snapshot and commit share the same add-only comparison. Commit always rereads
    // the current vault and can only shrink the exact list the user previewed.
    internal IReadOnlyList<ArchivedProvider> SelectArchiveAdds(IReadOnlyList<ArchivedProvider> entries, bool commit, CancellationToken token)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            var records = ListUnsafe();
            var ids = records.Select(r => r.Id).ToHashSet(StringComparer.Ordinal);
            var contents = records.Select(r => r.ProviderYaml).ToHashSet(StringComparer.Ordinal);
            var added = new List<ArchivedProvider>();
            foreach (var candidate in entries)
            {
                token.ThrowIfCancellationRequested();
                if (candidate.IsIn(contents) || !ids.Add(candidate.Parsed.Id)) continue;
                contents.Add(candidate.OriginalYaml);
                contents.Add(candidate.Parsed.ProviderYaml);
                added.Add(candidate);
            }
            if (commit && added.Count > 0)
            {
                records.AddRange(added.Select(item => item.Parsed));
                token.ThrowIfCancellationRequested();
                SaveUnsafe(records);
                foreach (var item in added) ForgetUndo(item.Parsed.Id);
            }
            return added;
        }
    }

    public void Merge(IReadOnlyList<SubscriptionRecord> incoming) => Merge(incoming, CancellationToken.None);

    internal void Merge(IReadOnlyList<SubscriptionRecord> incoming, CancellationToken token)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            if (incoming.Count == 0) return;
            var records = ListUnsafe();
            var indices = new Dictionary<string, int>(StringComparer.Ordinal);
            for (var i = 0; i < records.Count; i++) indices.TryAdd(records[i].Id, i);
            foreach (var record in incoming)
            {
                if (indices.TryGetValue(record.Id, out var index)) records[index] = record;
                else { indices.Add(record.Id, records.Count); records.Add(record); }
            }
            token.ThrowIfCancellationRequested();
            SaveUnsafe(records);
            foreach (var record in incoming) ForgetUndo(record.Id);
        }
    }

    // Once the transaction acquires the lock, let the atomic write finish despite cancellation.
    public Task<bool> RemoveAsync(string id, CancellationToken cancellationToken = default) => Task.Run(() =>
    {
        lock (_gate)
        {
            cancellationToken.ThrowIfCancellationRequested();
            return Remove(id);
        }
    }, cancellationToken);

    public bool Remove(string id)
    {
        lock (_gate)
        {
            var records = ListUnsafe();
            var removed = records.RemoveAll(item => item.Id.Equals(id, StringComparison.Ordinal)) > 0;
            if (removed)
            {
                SaveUnsafe(records);
                ForgetUndo(id);
            }

            return removed;
        }
    }

    // One exact reviewed batch, one read and one atomic encrypted write. The
    // ID-only legacy Remove API is unchanged for its existing callers.
    internal Task<IReadOnlyList<SubscriptionRecord>> RemoveReviewedBatchAsync(
        IReadOnlyList<SubscriptionRecord> subjects, CancellationToken token)
    {
        var expected = subjects.ToArray();
        return Task.Run<IReadOnlyList<SubscriptionRecord>>(() =>
        {
            lock (_gate)
            {
                token.ThrowIfCancellationRequested();
                if (expected.Length == 0 || expected.Any(record => record is null) ||
                    expected.Select(record => record.Id).Distinct(StringComparer.Ordinal).Count() != expected.Length)
                    throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
                var records = ListUnsafe();
                var current = records.ToDictionary(record => record.Id, StringComparer.Ordinal);
                foreach (var record in expected)
                {
                    token.ThrowIfCancellationRequested();
                    if (!current.TryGetValue(record.Id, out var durable) || !SameProfile(durable, record))
                        throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
                }
                var ids = expected.Select(record => record.Id).ToHashSet(StringComparer.Ordinal);
                records.RemoveAll(record => ids.Contains(record.Id));
                // Before the write, cancellation has no effect on durable data.
                // Once it starts, finish and acknowledge the entire batch.
                token.ThrowIfCancellationRequested();
                SaveUnsafe(records);
                foreach (var id in ids) ForgetUndo(id);
                return expected;
            }
        }, token);
    }

    internal void AddDirectImport(SubscriptionRecord incoming, CancellationToken token)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            var records = ListUnsafe();
            token.ThrowIfCancellationRequested();
            if (DirectProfileImport.Existing(records, incoming) is not null || records.Any(row => row.Id == incoming.Id))
                throw new InvalidOperationException(L.T(DirectProfileImport.ConflictMessage));
            records.Add(incoming);
            token.ThrowIfCancellationRequested();
            SaveUnsafe(records); // never overwrite or consume an unrelated undo slot
        }
    }

    internal void RequireDirectImportCurrent(SubscriptionRecord expected, CancellationToken token)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            var records = ListUnsafe();
            token.ThrowIfCancellationRequested();
            var current = DirectProfileImport.Existing(records, expected);
            if (current is null || !SameProfile(current, expected))
                throw new InvalidOperationException(L.T(DirectProfileImport.ConflictMessage));
        }
    }

    internal bool RenameDisplayName(SubscriptionRecord expected, string expectedName, string name, CancellationToken token)
    {
        if (!ProfileDisplayRename.CanRename(expected))
            throw new InvalidOperationException(L.T(ProfileDisplayRename.LegacyIdentity));
        if (!ProfileDisplayRename.TryNormalize(name, out var normalized))
            throw new InvalidOperationException(L.T(ProfileDisplayRename.InvalidName));
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            var records = ListUnsafe();
            token.ThrowIfCancellationRequested();
            var index = records.FindIndex(row => row.Id == expected.Id);
            if (expected.Name != expectedName || index < 0 || !SameProfile(records[index], expected))
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            var durable = records[index];
            if (durable.Name == normalized) return false;

            // Only rebind the undo digest for the exact same content operation.
            // Keep its encrypted previous configuration; the ordinary undo path
            // remains unchanged for every other profile and before any rename.
            var slotIndex = _undo.FindIndex(row => row.Id == expected.Id);
            var undoBefore = slotIndex >= 0 ? _undo[slotIndex] : null;
            bool rebindUndo = undoBefore is not null;
            if (undoBefore is { } current &&
                !CryptographicOperations.FixedTimeEquals(Fingerprint(durable), current.CurrentDigest))
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));

            durable.Name = normalized;
            var renamedDigest = rebindUndo ? Fingerprint(durable) : null;
            try
            {
                token.ThrowIfCancellationRequested();
                SaveUnsafe(records);
            }
            catch
            {
                if (renamedDigest is not null) CryptographicOperations.ZeroMemory(renamedDigest);
                throw;
            }
            if (renamedDigest is not null && undoBefore is { } prior)
            {
                CryptographicOperations.ZeroMemory(prior.CurrentDigest);
                _undo[slotIndex] = prior with { CurrentDigest = renamedDigest, RenamedDisplayName = normalized };
            }
            // Started atomic save is acknowledged even if the token is now canceled.
            return true;
        }
    }

    public void ReplaceReviewed(SubscriptionRecord expected, SubscriptionRecord replacement) =>
        ReplaceReviewedCore(expected, replacement, directImport: false, CancellationToken.None);

    internal void ReplaceImportedReviewed(SubscriptionRecord expected, SubscriptionRecord replacement, CancellationToken token) =>
        ReplaceReviewedCore(expected, replacement, directImport: true, token);

    private void ReplaceReviewedCore(SubscriptionRecord expected, SubscriptionRecord replacement, bool directImport, CancellationToken token)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            var records = ListUnsafe();
            token.ThrowIfCancellationRequested();
            var index = records.FindIndex(record => record.Id == expected.Id);
            if (replacement.Id != expected.Id || index < 0 || !SameProfile(records[index], expected))
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            if (directImport && (!DirectProfileImport.SameIdentity(expected, replacement) ||
                !ReferenceEquals(DirectProfileImport.Existing(records, replacement), records[index])))
                throw new InvalidOperationException(L.T(DirectProfileImport.ConflictMessage));
            var previousBytes = JsonSerializer.SerializeToUtf8Bytes(records[index], JsonOptions);
            byte[] previous;
            try { previous = _protector.Protect(previousBytes); }
            finally { CryptographicOperations.ZeroMemory(previousBytes); }
            byte[] digest;
            try
            {
                token.ThrowIfCancellationRequested();
                digest = Fingerprint(replacement);
                records[index] = replacement;
                token.ThrowIfCancellationRequested();
                SaveUnsafe(records);
            }
            catch { CryptographicOperations.ZeroMemory(previous); throw; }
            ForgetUndo(replacement.Id);
            _undo.Add(new(replacement.Id, previous, digest, null));
            while (_undo.Count > 1 && (_undo.Count > MaxUndoSources ||
                _undo.Sum(row => (long)row.Previous.Length) > UndoBudgetBytes))
                ForgetUndo(_undo[0].Id);
        }
    }

    public SubscriptionRecord UndoReviewed(SubscriptionRecord expected, IReadOnlySet<string>? referencedNodeIds = null,
        CancellationToken token = default)
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            if (_undo.SingleOrDefault(row => row.Id == expected.Id) is not { } undo)
                throw new InvalidOperationException(L.T("本次运行没有可撤销的订阅更新"));
            var records = ListUnsafe();
            token.ThrowIfCancellationRequested();
            var index = records.FindIndex(record => record.Id == expected.Id);
            if (index < 0 || !CryptographicOperations.FixedTimeEquals(Fingerprint(records[index]), undo.CurrentDigest))
            {
                ForgetUndo(undo.Id);
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            }
            if (!SameProfile(records[index], expected))
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            var plain = _protector.Unprotect(undo.Previous);
            SubscriptionRecord previous;
            try { previous = JsonSerializer.Deserialize<SubscriptionRecord>(plain, JsonOptions)
                      ?? throw new InvalidDataException(L.T("无法恢复订阅")); }
            finally { CryptographicOperations.ZeroMemory(plain); }
            // A later display-only rename lives independently of the content
            // update's encrypted snapshot. Undo restores the old configuration,
            // but preserves the display name explicitly chosen after that update.
            if (undo.RenamedDisplayName is { } renamed) previous.Name = renamed;
            token.ThrowIfCancellationRequested();
            if (referencedNodeIds is { Count: > 0 })
            {
                var restored = previous.Nodes.Select(n => n.Id).ToHashSet(StringComparer.Ordinal);
                if (records[index].Nodes.Any(n => referencedNodeIds.Contains(n.Id) && !restored.Contains(n.Id)))
                    throw new InvalidOperationException(L.T("请先调整引用新节点的默认出口、应用规则或代理链，再撤销更新"));
            }
            records[index] = previous;
            token.ThrowIfCancellationRequested();
            // An acknowledged atomic save must reach publication even if the
            // caller cancels while it is writing. Never cancel after this line.
            SaveUnsafe(records);
            ForgetUndo(undo.Id);
            return previous;
        }
    }

    internal static bool SameProfile(SubscriptionRecord a, SubscriptionRecord b) =>
        a.Id == b.Id && a.UpdatedAt.EqualsExact(b.UpdatedAt) && a.Name == b.Name &&
        a.Source == b.Source && a.Payload == b.Payload && a.ProviderYaml == b.ProviderYaml && ProfileRefresh.SameOptions(a, b) &&
        a.Nodes.Select(n => (n.Id, n.RawName, n.Name, n.Protocol, n.Index))
            .SequenceEqual(b.Nodes.Select(n => (n.Id, n.RawName, n.Name, n.Protocol, n.Index)));

    private static byte[] Fingerprint(SubscriptionRecord record)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(record, JsonOptions);
        try { return SHA256.HashData(bytes); }
        finally { CryptographicOperations.ZeroMemory(bytes); }
    }

    private void ForgetUndo(string id)
    {
        var index = _undo.FindIndex(row => row.Id == id);
        if (index < 0) return;
        var undo = _undo[index];
        CryptographicOperations.ZeroMemory(undo.Previous);
        CryptographicOperations.ZeroMemory(undo.CurrentDigest);
        _undo.RemoveAt(index);
    }

    private List<SubscriptionRecord> ListUnsafe()
    {
        byte[] encrypted;
        try { encrypted = File.ReadAllBytes(_path); }
        catch (FileNotFoundException) { return new(); }
        catch (DirectoryNotFoundException) { return new(); }
        var json = _protector.Unprotect(encrypted);
        try
        {
            var records = JsonSerializer.Deserialize<List<SubscriptionRecord>>(json, JsonOptions)
                ?? throw new JsonException("The saved subscription list is null.");
            var ids = new HashSet<string>(StringComparer.Ordinal);
            foreach (var record in records)
            {
                if (record is null || string.IsNullOrWhiteSpace(record.Id) || !ids.Add(record.Id) ||
                    record.Name is null || record.Source is null || record.Payload is null || record.ProviderYaml is null ||
                    record.Nodes is null || record.Nodes.Any(node => node is null || string.IsNullOrWhiteSpace(node.Id)))
                    throw new JsonException("The saved subscription list is incomplete or contains duplicate profile IDs.");
            }
            return records;
        }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(json); }
    }

    private void SaveUnsafe(List<SubscriptionRecord> records)
    {
        var parent = Path.GetDirectoryName(_path);
        if (!string.IsNullOrWhiteSpace(parent))
        {
            Directory.CreateDirectory(parent);
        }

        var json = JsonSerializer.SerializeToUtf8Bytes(records, JsonOptions);
        byte[] encrypted;
        try { encrypted = _protector.Protect(json); }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(json); }
        AtomicFile.WriteAllBytes(_path, encrypted);
    }
}
