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

    // Only the most recent reviewed replacement can be undone. Never persist a second
    // vault or keep the replaced profile's keys in plaintext between operations.
    private (string Id, byte[] Previous, byte[] CurrentDigest, bool KeepCurrentName)? _undo;
    public string? UndoableId { get { lock (_gate) return _undo?.Id; } }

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

    public void Merge(IReadOnlyList<SubscriptionRecord> incoming, CancellationToken token = default)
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
            SaveUnsafe(records, token);
            if (_undo is { } undo && incoming.Any(record => record.Id == undo.Id)) ForgetUndo(undo.Id);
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

    public Task<string?> RenameAsync(SubscriptionRecord expected, string name, CancellationToken token = default) => Task.Run<string?>(() =>
    {
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            var records = ListUnsafe();
            var record = records.FirstOrDefault(item => item.Id == expected.Id);
            if (record is null || !SameProfile(record, expected))
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            if (string.Equals(record.Name, name, StringComparison.Ordinal)) return null;
            var renamed = name.Trim();
            if (renamed.Length == 0) renamed = L.T("未命名订阅");
            // Android caps the local name at 80 UTF-16 units without cutting a valid pair.
            const int limit = 80;
            if (renamed.Length > limit)
            {
                var end = char.IsSurrogatePair(renamed, limit - 1) ? limit - 1 : limit;
                renamed = renamed[..end].TrimEnd();
            }
            if (string.Equals(record.Name, renamed, StringComparison.Ordinal)) return null;

            // This object was just read from the vault; the displayed object is
            // unchanged unless the atomically flushed replacement succeeds.
            var undo = _undo;
            var retainUndo = undo is { } checkpoint && checkpoint.Id == record.Id &&
                CryptographicOperations.FixedTimeEquals(Fingerprint(record), checkpoint.CurrentDigest);
            record.Name = renamed;
            var newDigest = retainUndo ? Fingerprint(record) : null;
            token.ThrowIfCancellationRequested();
            SaveUnsafe(records, token);
            if (undo is { } pending && pending.Id == record.Id)
            {
                if (newDigest is not null) _undo = (pending.Id, pending.Previous, newDigest, true);
                else ForgetUndo(record.Id);
            }
            return renamed;
        }
    }, token);

    public void ReplaceReviewed(SubscriptionRecord expected, SubscriptionRecord replacement)
    {
        lock (_gate)
        {
            var records = ListUnsafe();
            var index = records.FindIndex(record => record.Id == expected.Id);
            if (replacement.Id != expected.Id || index < 0 || !SameProfile(records[index], expected))
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            var previousBytes = JsonSerializer.SerializeToUtf8Bytes(records[index], JsonOptions);
            byte[] previous;
            try { previous = _protector.Protect(previousBytes); }
            finally { CryptographicOperations.ZeroMemory(previousBytes); }
            var digest = Fingerprint(replacement);
            records[index] = replacement;
            try { SaveUnsafe(records); }
            catch { CryptographicOperations.ZeroMemory(previous); throw; }
            if (_undo is { } prior) ForgetUndo(prior.Id);
            _undo = (replacement.Id, previous, digest, false);
        }
    }

    public SubscriptionRecord UndoReviewed(SubscriptionRecord expected, IReadOnlySet<string>? referencedNodeIds = null)
    {
        lock (_gate)
        {
            if (_undo is not { } undo || undo.Id != expected.Id)
                throw new InvalidOperationException(L.T("本次运行没有可撤销的订阅更新"));
            var records = ListUnsafe();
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
            if (referencedNodeIds is { Count: > 0 })
            {
                var restored = previous.Nodes.Select(n => n.Id).ToHashSet(StringComparer.Ordinal);
                if (records[index].Nodes.Any(n => referencedNodeIds.Contains(n.Id) && !restored.Contains(n.Id)))
                    throw new InvalidOperationException(L.T("请先调整引用新节点的应用规则或代理链，再撤销更新"));
            }
            // Undo only the reviewed node/config replacement, not a later explicit rename.
            if (undo.KeepCurrentName) previous.Name = records[index].Name;
            records[index] = previous;
            SaveUnsafe(records);
            ForgetUndo(undo.Id);
            return previous;
        }
    }

    private static bool SameProfile(SubscriptionRecord a, SubscriptionRecord b) =>
        a.Id == b.Id && a.UpdatedAt.EqualsExact(b.UpdatedAt) && a.Name == b.Name &&
        a.Source == b.Source && a.Payload == b.Payload && a.ProviderYaml == b.ProviderYaml &&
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
        if (_undo is not { } undo || undo.Id != id) return;
        CryptographicOperations.ZeroMemory(undo.Previous);
        _undo = null;
    }

    private List<SubscriptionRecord> ListUnsafe()
    {
        if (!File.Exists(_path))
        {
            return new List<SubscriptionRecord>();
        }

        var encrypted = File.ReadAllBytes(_path);
        var json = _protector.Unprotect(encrypted);
        try { return JsonSerializer.Deserialize<List<SubscriptionRecord>>(json, JsonOptions) ?? new List<SubscriptionRecord>(); }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(json); }
    }

    private void SaveUnsafe(List<SubscriptionRecord> records, CancellationToken token = default)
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
        // Check after potentially slow protection. Once admitted, finish the
        // atomic write even if cancellation arrives and report the commit.
        token.ThrowIfCancellationRequested();
        AtomicFile.WriteAllBytes(_path, encrypted);
    }
}
