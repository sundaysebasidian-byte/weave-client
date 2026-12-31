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
    public void IndependentlyReviewedSourcesCanBeRestoredInEitherOrder()
    {
        using var temp = new VaultFixture();
        SubscriptionRecord Other(string value) => new() { Id = "other", Name = "Other", Source = "local-other",
            Payload = value, ProviderYaml = value };
        var a = Record("a"); var a2 = Record("a2"); var b = Other("b"); var b2 = Other("b2");
        temp.Vault.Merge([a,b]); temp.Vault.ReplaceReviewed(a,a2); temp.Vault.ReplaceReviewed(b,b2);
        Assert.Equal(new[] { "other", "test" }, temp.Vault.UndoableIds);
        Assert.Empty(temp.Reopen().UndoableIds); // no second durable vault or plaintext history
        Assert.Equal("a", temp.Vault.UndoReviewed(a2).Payload);
        Assert.Equal(new[] { "other" }, temp.Vault.UndoableIds);
        Assert.Equal("b", temp.Vault.UndoReviewed(b2).Payload);
        Assert.Empty(temp.Vault.UndoableIds);
        Assert.Single(Directory.EnumerateFiles(temp.Dir));
    }

    [Fact]
    public void PerSourceHistoryIsBoundedAndUnrelatedMergeRetiresOnlyTouchedSource()
    {
        using var temp = new VaultFixture();
        SubscriptionRecord Source(int i, string value) => new() {
            Id = "source"+i, Name = "Source "+i, Source = "local-"+i, Payload=value, ProviderYaml=value };
        for (int i=0; i<SubscriptionVault.MaxUndoSources+2; i++)
        {
            var old=Source(i,"old"); var next=Source(i,"new");
            temp.Vault.Upsert(old); temp.Vault.ReplaceReviewed(old,next);
        }
        Assert.Equal(SubscriptionVault.MaxUndoSources, temp.Vault.UndoableIds.Count);
        Assert.DoesNotContain("source0",temp.Vault.UndoableIds);
        Assert.DoesNotContain("source1",temp.Vault.UndoableIds);
        temp.Vault.Merge([Source(3,"external"),Source(5,"external")]);
        Assert.DoesNotContain("source3",temp.Vault.UndoableIds);
        Assert.DoesNotContain("source5",temp.Vault.UndoableIds);
        Assert.Contains("source4",temp.Vault.UndoableIds);
        var current = temp.Vault.List().Single(r=>r.Id=="source4");
        Assert.Equal("old", temp.Vault.UndoReviewed(current).Payload);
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

    [Theory]
    [InlineData("null")]
    [InlineData("{")]
    [InlineData("{}")]
    [InlineData("[null]")]
    [InlineData("[{}]")]
    public void UnreadableExistingListNeverBecomesAnEmptyWritableVault(string document)
    {
        using var temp = new VaultFixture();
        Directory.CreateDirectory(temp.Dir);
        var path = Path.Combine(temp.Dir, "profiles.bin");
        var original = new TestProtector().Protect(System.Text.Encoding.UTF8.GetBytes(document));
        File.WriteAllBytes(path, original);
        Assert.Throws<System.Text.Json.JsonException>(() => temp.Vault.List());
        Assert.Throws<System.Text.Json.JsonException>(() => temp.Vault.Upsert(Record("new")));
        Assert.Throws<System.Text.Json.JsonException>(() => temp.Vault.Merge([Record("merged")]));
        Assert.Throws<System.Text.Json.JsonException>(() => temp.Vault.Remove("test"));
        Assert.Throws<System.Text.Json.JsonException>(() => temp.Vault.ReplaceReviewed(Record("a"),Record("b")));
        Assert.Equal(original, File.ReadAllBytes(path));
    }

    [Fact]
    public void AbsentListIsEmptyButExistingDirectoryAtListPathIsNotAnEmptyList()
    {
        using var temp = new VaultFixture();
        Assert.Empty(temp.Vault.List());
        Directory.CreateDirectory(Path.Combine(temp.Dir, "profiles.bin"));
        Assert.ThrowsAny<UnauthorizedAccessException>(() => temp.Vault.List());
        Assert.ThrowsAny<UnauthorizedAccessException>(() => temp.Vault.Upsert(Record("new")));
        Assert.True(Directory.Exists(Path.Combine(temp.Dir, "profiles.bin")));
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
