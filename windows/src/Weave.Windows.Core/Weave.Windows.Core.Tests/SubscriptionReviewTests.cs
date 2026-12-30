namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionReviewTests
{
    // A copying test protector isolates transaction semantics from platform DPAPI.
    private sealed class TestProtector : ISecretProtector
    {
        public byte[] Protect(byte[] bytes) => bytes.ToArray();
        public byte[] Unprotect(byte[] bytes) => bytes.ToArray();
    }

    private static SubscriptionRecord Record(string payload) => new()
    {
        Id = "test", Name = "Test", Source = "inline://test",
        Payload = payload, ProviderYaml = payload,
    };

    [Fact]
    public async Task AsyncRemovalPersistsAndHonoursCancellation()
    {
        var folder = Path.Combine(Path.GetTempPath(), "weave-remove-" + Guid.NewGuid().ToString("N"));
        try
        {
            var path = Path.Combine(folder, "test.vault");
            var vault = new SubscriptionVault(path, new TestProtector());
            vault.Upsert(Record("original"));
            using var cancellation = new CancellationTokenSource();
            cancellation.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => vault.RemoveAsync("test", cancellation.Token));
            Assert.Single(vault.List());
            var removals = await Task.WhenAll(Enumerable.Range(0, 8).Select(_ => vault.RemoveAsync("test")));
            Assert.Single(removals, removed => removed);
            Assert.Empty(new SubscriptionVault(path, new TestProtector()).List());
            Assert.Empty(Directory.GetFiles(folder, "*.pending"));
        }
        finally { if (Directory.Exists(folder)) Directory.Delete(folder, true); }
    }

    [Fact]
    public void ReviewedReplacementCommitsOnlyTheExpectedVersion()
    {
        var folder = Path.Combine(Path.GetTempPath(), "weave-review-" + Guid.NewGuid().ToString("N"));
        try
        {
            var vault = new SubscriptionVault(Path.Combine(folder, "test.vault"), new TestProtector());
            var original = Record("original");
            var reviewed = Record("reviewed");
            vault.Upsert(original);
            vault.ReplaceReviewed(original, reviewed);
            Assert.Equal("reviewed", Assert.Single(vault.List()).Payload);
            Assert.Throws<InvalidOperationException>(() => vault.ReplaceReviewed(original, Record("stale")));
            Assert.Equal("reviewed", Assert.Single(vault.List()).Payload);
            Assert.Empty(Directory.GetFiles(folder, "*.pending"));
        }
        finally { if (Directory.Exists(folder)) Directory.Delete(folder, true); }
    }

    [Fact]
    public void ReviewCannotRestoreDeletedSubscription()
    {
        var folder = Path.Combine(Path.GetTempPath(), "weave-review-" + Guid.NewGuid().ToString("N"));
        try
        {
            var vault = new SubscriptionVault(Path.Combine(folder, "test.vault"), new TestProtector());
            var original = Record("original");
            vault.Upsert(original);
            Assert.True(vault.Remove(original.Id));
            Assert.Throws<InvalidOperationException>(() => vault.ReplaceReviewed(original, Record("replacement")));
            Assert.Empty(vault.List());
        }
        finally { if (Directory.Exists(folder)) Directory.Delete(folder, true); }
    }

    [Fact]
    public void UndoRestoresExactRecordAndIsSingleUseAndSessionLocal()
    {
        using var temp = new VaultFixture();
        var initial = Record("first"); var updated = Record("changed");
        temp.Vault.Upsert(initial); temp.Vault.ReplaceReviewed(initial, updated);
        Assert.Null(temp.Reopen().UndoableId);
        Assert.Equal("test", temp.Vault.UndoableId);
        var restored = temp.Vault.UndoReviewed(updated);
        Assert.Equal(initial.Payload, restored.Payload);
        Assert.Equal(initial.UpdatedAt, Assert.Single(temp.Reopen().List()).UpdatedAt);
        Assert.Null(temp.Vault.UndoableId);
        Assert.Throws<InvalidOperationException>(() => temp.Vault.UndoReviewed(updated));
        Assert.Single(Directory.EnumerateFiles(temp.Dir)); // no backup, plaintext or otherwise
    }

    [Fact]
    public void UndoDoesNotRevertUnrelatedImportsAndRejectsStalePreview()
    {
        using var temp = new VaultFixture();
        var initial = Record("first"); var updated = Record("changed");
        temp.Vault.Upsert(initial); temp.Vault.ReplaceReviewed(initial, updated);
        var extra = new SubscriptionRecord { Id = "other", Name = "Other", Source = "local", Payload = "x", ProviderYaml = "x" };
        temp.Vault.Merge([extra]);
        Assert.Throws<InvalidOperationException>(() => temp.Vault.UndoReviewed(initial));
        Assert.Equal("test", temp.Vault.UndoableId); // stale dialog is not a reason to discard the current snapshot
        temp.Vault.UndoReviewed(updated);
        Assert.Equal(new [] { "first", "x" }, temp.Vault.List().Select(r => r.Payload));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void UndoNeverOverwritesANewerExternalUpdateOrResurrectsRemoval(bool delete)
    {
        using var temp = new VaultFixture();
        var initial = Record("first"); var updated = Record("changed");
        temp.Vault.Upsert(initial); temp.Vault.ReplaceReviewed(initial, updated);
        if (delete) temp.Reopen().Remove("test"); else temp.Reopen().Upsert(Record("newer"));
        Assert.Throws<InvalidOperationException>(() => temp.Vault.UndoReviewed(updated));
        Assert.Null(temp.Vault.UndoableId);
        if (delete) Assert.Empty(temp.Vault.List()); else Assert.Equal("newer", Assert.Single(temp.Vault.List()).Payload);
    }

    [Fact]
    public void NewReviewedReplacementReplacesOnlyUndoSlotAndDeleteClearsIt()
    {
        using var temp = new VaultFixture();
        var a = Record("a"); var b = Record("b"); var c = Record("c");
        temp.Vault.Upsert(a); temp.Vault.ReplaceReviewed(a, b); temp.Vault.ReplaceReviewed(b, c);
        Assert.Equal("b", temp.Vault.UndoReviewed(c).Payload);
        temp.Vault.ReplaceReviewed(b, c);
        temp.Vault.Remove(c.Id);
        Assert.Null(temp.Vault.UndoableId);
    }

    [Fact]
    public void RegionHintSkipsMalformedSurrogatesAndFindsLaterValidFlag()
    {
        Assert.Equal("", NodeRegion.Code("\uD800x\udc00y", "Unknown"));
        Assert.Equal("JP", NodeRegion.Code("\uD800x🇯🇵", "Unknown"));
        Assert.Equal("US", NodeRegion.Code("🇺\uD800", "US"));
    }

    [Fact]
    public void UndoCannotBreakNewlyReferencedFixedNodeButMayRepairAlreadyMissingReference()
    {
        using var temp = new VaultFixture();
        var a = Record("a"); var b = Record("b");
        b.Nodes.Add(new() { Id = "new", Name = "Test", Protocol = "ss" });
        temp.Vault.Upsert(a); temp.Vault.ReplaceReviewed(a,b);
        Assert.Throws<InvalidOperationException>(() => temp.Vault.UndoReviewed(b, new HashSet<string> { "new" }));
        Assert.Equal("b", Assert.Single(temp.Vault.List()).Payload);
        Assert.Equal("a", temp.Vault.UndoReviewed(b, new HashSet<string> { "missing" }).Payload);
    }

    [Fact]
    public async Task NameOnlyCommitPersistsWithoutReparsingOrReplacingTheDisplayedRecord()
    {
        using var temp = new VaultFixture();
        var payload = "opaque fixture content (must not be parsed)";
        var existing = new SubscriptionRecord {
            Id = "rename", Name = "Former", Source = "https://example.invalid/x?value=opaque%2Ffixture",
            Payload = payload, ProviderYaml = payload, UpdatedAt = DateTimeOffset.FromUnixTimeSeconds(108),
            Nodes = [new() { Id = "kept-node", RawName = "Fixture", Name = "Fixture", Protocol = "ss", Index = 2 }],
            Health = .75
        };
        existing.ReportRefresh(ProfileRefreshResult.Unchanged);
        temp.Vault.Upsert(existing);
        var renamed = await temp.Vault.RenameAsync(existing, "  新名称  ");
        Assert.Equal("新名称", renamed);
        Assert.Equal("Former", existing.Name); // The writer never touches the live UI object.
        var persisted = Assert.Single(temp.Reopen().List());
        Assert.Equal(renamed, persisted.Name);
        Assert.Equal(existing.Source, persisted.Source);
        Assert.Equal(existing.Payload, persisted.Payload);
        Assert.Equal(existing.ProviderYaml, persisted.ProviderYaml);
        Assert.Equal(existing.Id, persisted.Id);
        Assert.Equal(existing.UpdatedAt, persisted.UpdatedAt);
        Assert.Equal("kept-node", Assert.Single(persisted.Nodes).Id);
        var changes = new List<string?>();
        existing.PropertyChanged += (_, args) => changes.Add(args.PropertyName);
        existing.Name = renamed!;
        Assert.Equal(new[] { nameof(SubscriptionRecord.Name), nameof(SubscriptionRecord.Monogram) }, changes);
        Assert.Equal("新", existing.Monogram);
        Assert.Equal(.75, existing.Health);
        Assert.EndsWith(L.T("已是最新"), existing.Meta); // A local rename is not a refresh result.
    }

    [Fact]
    public async Task RenameNoOpAndCancellationDoNotWriteAndSupplementaryNameIsNotTruncatedMidPair()
    {
        using var temp = new VaultFixture();
        var existing = Record("unchanged-local");
        temp.Vault.Upsert(existing);
        var before = File.ReadAllBytes(Path.Combine(temp.Dir, "profiles.bin"));
        Assert.Null(await temp.Vault.RenameAsync(existing, " Test  "));
        using var cancelled = new CancellationTokenSource();
        cancelled.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            temp.Vault.RenameAsync(existing, "New", cancelled.Token));
        Assert.Equal(before, File.ReadAllBytes(Path.Combine(temp.Dir, "profiles.bin")));
        var prefix = new string('a', 79);
        Assert.Equal(prefix, await temp.Vault.RenameAsync(existing, prefix + "🌱z"));
    }

    [Fact]
    public async Task SubsequentRenameKeepsReviewedUndoButUndoDoesNotRevertName()
    {
        using var temp = new VaultFixture();
        var initial = Record("first"); var reviewed = Record("changed");
        temp.Vault.Upsert(initial); temp.Vault.ReplaceReviewed(initial, reviewed);
        Assert.Equal("First local rename", await temp.Vault.RenameAsync(reviewed, "First local rename"));
        reviewed.Name = "First local rename";
        Assert.Equal("My stable name", await temp.Vault.RenameAsync(reviewed, "My stable name"));
        Assert.Equal("test", temp.Vault.UndoableId);
        Assert.Throws<InvalidOperationException>(() => temp.Vault.UndoReviewed(reviewed));
        reviewed.Name = "My stable name";
        var restored = temp.Vault.UndoReviewed(reviewed);
        Assert.Equal("first", restored.Payload);
        Assert.Equal("My stable name", restored.Name);
        Assert.Equal("My stable name", Assert.Single(temp.Reopen().List()).Name);
    }

    [Fact]
    public async Task StaleAndFailedRenameLeaveDurableRecordAndOriginalUndoIntact()
    {
        using var temp = new VaultFixture();
        var protector = new FailingProtector();
        var main = new SubscriptionVault(Path.Combine(temp.Dir, "separate.vault"), protector);
        var initial = Record("initial"); var reviewed = Record("new");
        main.Upsert(initial); main.ReplaceReviewed(initial, reviewed);
        await Assert.ThrowsAsync<InvalidOperationException>(() => main.RenameAsync(initial, "stale"));
        protector.Fail = true;
        await Assert.ThrowsAsync<IOException>(() => main.RenameAsync(reviewed, "never written"));
        Assert.Equal("Test", reviewed.Name);
        Assert.Equal("new", Assert.Single(main.List()).Payload);
        Assert.Equal("Test", Assert.Single(main.List()).Name);
        Assert.Equal("test", main.UndoableId);
        protector.Fail = false;
        Assert.Equal("initial", main.UndoReviewed(reviewed).Payload);
    }

    [Fact]
    public async Task CancellationDuringProtectionLeavesNameFileAndPreviousUndoUntouched()
    {
        using var temp = new VaultFixture();
        using var cancellation = new CancellationTokenSource();
        var protector = new FailingProtector();
        var path = Path.Combine(temp.Dir, "cancel-before-write.vault");
        var vault = new SubscriptionVault(path, protector);
        var original = Record("original");
        var reviewed = Record("reviewed");
        vault.Upsert(original);
        vault.ReplaceReviewed(original, reviewed);
        byte[] prior = File.ReadAllBytes(path);
        protector.BeforeReturn = cancellation.Cancel;

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            vault.RenameAsync(reviewed, "Must not be saved", cancellation.Token));

        Assert.True(cancellation.IsCancellationRequested);
        Assert.Equal(prior, File.ReadAllBytes(path));
        Assert.Equal("Test", reviewed.Name);
        var persisted = Assert.Single(new SubscriptionVault(path, new TestProtector()).List());
        Assert.Equal("Test", persisted.Name);
        Assert.Equal("reviewed", persisted.Payload);
        Assert.Equal("test", vault.UndoableId);
        Assert.Empty(Directory.GetFiles(temp.Dir, "*.pending"));
        protector.BeforeReturn = null;
        Assert.Equal("original", vault.UndoReviewed(reviewed).Payload);
    }

    [Fact]
    public void TransferExitRebindUsesStableIdAndNeverConvertsMissingPinToAuto()
    {
        var incoming = Record("new transfer payload");
        incoming.Nodes.Add(new ProxyNode { Id = "node-two", RawName = "Same label", Name = "Same label", Protocol = "ss" });
        incoming.Nodes.Add(new ProxyNode { Id = "node-one", RawName = "Same label", Name = "Same label", Protocol = "ss" });
        var retained = SubscriptionReconciliation.RebindFixedExit(incoming, "node-one");
        Assert.Same(incoming.Nodes[1], retained.Node);
        Assert.Null(retained.MissingId);
        var removed = SubscriptionReconciliation.RebindFixedExit(incoming, "previous-id");
        Assert.Null(removed.Node);
        Assert.Equal("previous-id", removed.MissingId);
        var automatic = SubscriptionReconciliation.RebindFixedExit(incoming, null);
        Assert.Null(automatic.Node);
        Assert.Null(automatic.MissingId);
    }

    [Fact]
    public async Task TransferMergeCancelledAtProtectionLeavesAllOldRecordsAndUndoIntact()
    {
        using var temp = new VaultFixture();
        using var cancellation = new CancellationTokenSource();
        var protector = new FailingProtector();
        var path = Path.Combine(temp.Dir, "cancel-transfer.vault");
        var vault = new SubscriptionVault(path, protector);
        var original = Record("before-review");
        var current = Record("reviewed");
        vault.Upsert(original);
        vault.ReplaceReviewed(original, current);
        var prior = File.ReadAllBytes(path);
        protector.BeforeReturn = cancellation.Cancel;

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Task.Run(() =>
            vault.Merge([Record("received replacement"),
                new SubscriptionRecord { Id = "incoming", Name = "local", Source = "inline://incoming",
                                         Payload = "synthetic", ProviderYaml = "synthetic" }], cancellation.Token)));

        Assert.Equal(prior, File.ReadAllBytes(path));
        Assert.Equal("reviewed", Assert.Single(new SubscriptionVault(path, new TestProtector()).List()).Payload);
        Assert.Equal("test", vault.UndoableId);
        Assert.Empty(Directory.GetFiles(temp.Dir, "*.pending"));
        protector.BeforeReturn = null;
        Assert.Equal("before-review", vault.UndoReviewed(current).Payload);
    }

    private sealed class FailingProtector : ISecretProtector
    {
        public bool Fail { get; set; }
        public Action? BeforeReturn { get; set; }
        public byte[] Protect(byte[] bytes)
        {
            if (Fail) throw new IOException("Synthetic save error.");
            var protectedBytes = bytes.ToArray();
            BeforeReturn?.Invoke();
            return protectedBytes;
        }
        public byte[] Unprotect(byte[] bytes) => bytes.ToArray();
    }

    private sealed class VaultFixture : IDisposable
    {
        internal readonly string Dir = Path.Combine(Path.GetTempPath(), "weave-undo-" + Guid.NewGuid().ToString("N"));
        internal readonly SubscriptionVault Vault;
        internal VaultFixture() => Vault = Reopen();
        internal SubscriptionVault Reopen() => new(Path.Combine(Dir, "profiles.bin"), new TestProtector());
        public void Dispose() { if (Directory.Exists(Dir)) Directory.Delete(Dir, true); }
    }
}
