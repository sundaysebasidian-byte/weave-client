namespace Weave.Windows.Core.Tests;

public sealed class DirectProfileImportTests
{
    private const string A = "https://synthetic.invalid/a", B = "https://synthetic.invalid/b";
    private static SubscriptionRecord Record(string id, string source, string name = "Fixture", string body = "before") => new()
    {
        Id = id, Source = source, Name = name, Payload = body, ProviderYaml = body,
        UpdatedAt = DateTimeOffset.UnixEpoch,
        Nodes = [new ProxyNode { Id = "node", Name = "Fixture", RawName = "Fixture", Protocol = "http" }],
    };

    private sealed class TestProtector : ISecretProtector
    {
        internal int Reads, Writes;
        internal Action<int>? ReadHook, WriteHook;
        public byte[] Protect(byte[] plain) { WriteHook?.Invoke(++Writes); return plain.Select(x => (byte)(x ^ 0x5c)).ToArray(); }
        public byte[] Unprotect(byte[] cipher) { ReadHook?.Invoke(++Reads); return cipher.Select(x => (byte)(x ^ 0x5c)).ToArray(); }
    }

    private sealed class Fixture : IDisposable
    {
        private readonly string root = Path.Combine(Path.GetTempPath(), "weave-direct-import-" + Guid.NewGuid().ToString("N"));
        private string PathName => Path.Combine(root, "fixture.bin");
        internal readonly TestProtector Protector = new();
        internal SubscriptionVault Vault { get; }
        internal Fixture() => Vault = new(PathName, Protector);
        internal byte[] Bytes() => File.ReadAllBytes(PathName);
        public void Dispose() { if (Directory.Exists(root)) Directory.Delete(root, true); }
    }

    [Fact]
    public void SourceIsAuthoritativeOverHistoricalIdAndName()
    {
        var incoming = Record("old-hash", A, "New name");
        var moved = Record("old-hash", B);
        var existing = Record("new-id", A);
        Assert.Same(existing, DirectProfileImport.Existing([moved, existing], incoming));
        Assert.Null(DirectProfileImport.Existing([moved], incoming));
        var independent = DirectProfileImport.IndependentIdentity(incoming, [moved]);
        Assert.NotEqual(moved.Id, independent.Id);
        Assert.True(Guid.TryParseExact(independent.Id, "N", out _));
        Assert.Equal(incoming.Source, independent.Source);
        Assert.Equal(incoming.Payload, independent.Payload);
        Assert.Same(incoming, DirectProfileImport.IndependentIdentity(incoming, []));
    }

    [Theory]
    [InlineData("https://synthetic.invalid/sub", "A", "B", true)]
    [InlineData("file-fixture.yaml", "A", "B", true)]
    [InlineData("clipboard://manual", "A", "B", false)]
    [InlineData("clipboard://manual", "A", "A", true)]
    public void OnlyNamedManualIdentityIsNameScoped(string source, string first, string second, bool matches)
    {
        Assert.Equal(matches, DirectProfileImport.SameIdentity(Record("a", source, first), Record("b", source, second)));
    }

    [Fact]
    public void AmbiguousSourceOrDuplicateCurrentIdRefusesMatch()
    {
        var a = Record("a", A);
        Assert.Throws<InvalidOperationException>(() => DirectProfileImport.Existing([a, Record("b", A)], a));
        Assert.Throws<InvalidOperationException>(() => DirectProfileImport.Existing([a, Record("a", B)], a));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void AtomicAddRejectsDurableSourceOrIdCollision(bool source)
    {
        using var f = new Fixture();
        var old = Record("old", A);
        f.Vault.Upsert(old);
        var prior = f.Bytes();
        var candidate = source ? Record("new", A) : Record("old", B);
        Assert.Throws<InvalidOperationException>(() => f.Vault.AddDirectImport(candidate, default));
        Assert.Equal(prior, f.Bytes());
        Assert.True(SubscriptionVault.SameProfile(old, Assert.Single(f.Vault.List())));
    }

    [Fact]
    public void ReimportRequiresUniqueCurrentDurableSource()
    {
        using var f = new Fixture();
        var old = Record("old", A);
        f.Vault.Upsert(old);
        f.Vault.RequireDirectImportCurrent(old, default);
        f.Vault.Upsert(Record("other", A));
        var prior = f.Bytes();
        Assert.Throws<InvalidOperationException>(() => f.Vault.RequireDirectImportCurrent(old, default));
        Assert.Throws<InvalidOperationException>(() => f.Vault.ReplaceImportedReviewed(old, Record("old", A, body: "new"), default));
        Assert.Equal(prior, f.Bytes());
        Assert.Null(f.Vault.UndoableId);
    }

    [Fact]
    public void ReviewedImportCannotChangeSourceOrConsumeUndoOnFailure()
    {
        using var f = new Fixture();
        var old = Record("old", A);
        f.Vault.Upsert(old);
        var edited = Record("old", A, body: "edited");
        f.Vault.ReplaceReviewed(old, edited);
        var prior = f.Bytes();
        Assert.Throws<InvalidOperationException>(() => f.Vault.ReplaceImportedReviewed(edited, Record("old", B, body: "new"), default));
        Assert.Equal(prior, f.Bytes());
        Assert.Equal(old.Id, f.Vault.UndoableId);
        Assert.Equal(old.Payload, f.Vault.UndoReviewed(edited).Payload);
    }

    [Fact]
    public void CancelSnapshotProtectionLeavesExistingBytesAndUndo()
    {
        using var f = new Fixture();
        var old = Record("old", A);
        f.Vault.Upsert(old);
        var current = Record("old", A, body: "current");
        f.Vault.ReplaceReviewed(old, current);
        var previous = f.Bytes();
        using var c = new CancellationTokenSource();
        f.Protector.WriteHook = _ => c.Cancel();
        Assert.ThrowsAny<OperationCanceledException>(() => f.Vault.ReplaceImportedReviewed(current, Record("old", A, body: "next"), c.Token));
        Assert.Equal(previous, f.Bytes());
        Assert.Equal(old.Id, f.Vault.UndoableId);
        f.Protector.WriteHook = null;
        Assert.Equal(old.Payload, f.Vault.UndoReviewed(current).Payload);
    }

    [Fact]
    public void CancelAfterSaveStartsRetainsUpdatedAckAndExactUndo()
    {
        using var f = new Fixture();
        var old = Record("old", A);
        f.Vault.Upsert(old);
        var next = Record("old", A, body: "next");
        using var c = new CancellationTokenSource();
        int actualWrite = f.Protector.Writes + 2; // snapshot protection, then durable save
        f.Protector.WriteHook = count => { if (count == actualWrite) c.Cancel(); };
        f.Vault.ReplaceImportedReviewed(old, next, c.Token);
        Assert.True(c.IsCancellationRequested);
        Assert.Equal(next.Payload, Assert.Single(f.Vault.List()).Payload);
        Assert.Equal(old.Id, f.Vault.UndoableId);
        f.Protector.WriteHook = null;
        Assert.Equal(old.Payload, f.Vault.UndoReviewed(next).Payload);
    }

    [Fact]
    public void AddCancellationDuringReadAndAfterActualSaveBoundary()
    {
        using var f = new Fixture();
        var old = Record("old", A);
        f.Vault.Upsert(old);
        var previous = f.Bytes();
        var next = Record("new", B);
        using var before = new CancellationTokenSource();
        f.Protector.ReadHook = _ => before.Cancel();
        Assert.ThrowsAny<OperationCanceledException>(() => f.Vault.AddDirectImport(next, before.Token));
        Assert.Equal(previous, f.Bytes());
        f.Protector.ReadHook = null;
        using var late = new CancellationTokenSource();
        f.Protector.WriteHook = _ => late.Cancel();
        f.Vault.AddDirectImport(next, late.Token);
        Assert.True(late.IsCancellationRequested);
        Assert.Equal(new[] { A, B }, f.Vault.List().Select(row => row.Source));
    }
}
