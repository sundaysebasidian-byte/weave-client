using System.Security.Cryptography;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionUndoCancellationTests
{
    private sealed class Protector : ISecretProtector
    {
        internal int Reads, Writes;
        internal Action<int>? ReadHook, WriteHook;
        public byte[] Protect(byte[] plaintext)
        {
            WriteHook?.Invoke(++Writes);
            return plaintext.Select(value => (byte)(value ^ 0xa5)).ToArray();
        }

        public byte[] Unprotect(byte[] ciphertext)
        {
            ReadHook?.Invoke(++Reads);
            return ciphertext.Select(value => (byte)(value ^ 0xa5)).ToArray();
        }
    }

    private sealed class Fixture : IDisposable
    {
        private readonly string folder = Path.Combine(Path.GetTempPath(), "weave-undo-test-" + Guid.NewGuid().ToString("N"));
        internal readonly Protector Crypto = new();
        internal readonly SubscriptionRecord Before = Record("before"), After = Record("after");
        internal SubscriptionVault Vault { get; }
        private string PathName => Path.Combine(folder, "fixture.bin");
        internal Fixture()
        {
            Vault = new(PathName, Crypto);
            Vault.Upsert(Before);
            Vault.ReplaceReviewed(Before, After);
        }

        private static SubscriptionRecord Record(string payload) => new()
        {
            Id = "fixture", Name = "Fixture", Source = "synthetic", Payload = payload, ProviderYaml = payload,
            UpdatedAt = DateTimeOffset.UnixEpoch,
        };

        internal byte[] Bytes() => File.ReadAllBytes(PathName);
        public void Dispose()
        {
            if (Directory.Exists(folder)) Directory.Delete(folder, true);
        }
    }

    [Fact]
    public void PreCanceledUndoDoesNotReadOrWrite()
    {
        using var fixture = new Fixture();
        using var cancel = new CancellationTokenSource();
        var before = fixture.Bytes();
        var reads = fixture.Crypto.Reads;
        var writes = fixture.Crypto.Writes;
        cancel.Cancel();
        Assert.ThrowsAny<OperationCanceledException>(() => fixture.Vault.UndoReviewed(fixture.After, token: cancel.Token));
        Assert.Equal(reads, fixture.Crypto.Reads);
        Assert.Equal(writes, fixture.Crypto.Writes);
        Assert.Equal(before, fixture.Bytes());
        Assert.Equal(fixture.After.Id, fixture.Vault.UndoableId);
    }

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    public void CancelDuringDurableOrUndoSnapshotReadPreservesUndoSlot(int offset)
    {
        using var fixture = new Fixture();
        using var cancel = new CancellationTokenSource();
        var before = fixture.Bytes();
        var writes = fixture.Crypto.Writes;
        var cancelRead = fixture.Crypto.Reads + offset;
        fixture.Crypto.ReadHook = count => { if (count == cancelRead) cancel.Cancel(); };
        Assert.ThrowsAny<OperationCanceledException>(() => fixture.Vault.UndoReviewed(fixture.After, token: cancel.Token));
        Assert.Equal(writes, fixture.Crypto.Writes);
        Assert.Equal(before, fixture.Bytes());
        Assert.Equal(fixture.After.Id, fixture.Vault.UndoableId);
        fixture.Crypto.ReadHook = null;
        Assert.Equal(fixture.Before.Payload, fixture.Vault.UndoReviewed(fixture.After).Payload);
        Assert.Null(fixture.Vault.UndoableId);
    }

    [Fact]
    public void CancelAfterAtomicWriteBeginsPreservesCommittedRestore()
    {
        using var fixture = new Fixture();
        using var cancel = new CancellationTokenSource();
        fixture.Crypto.WriteHook = _ => cancel.Cancel();
        var result = fixture.Vault.UndoReviewed(fixture.After, token: cancel.Token);
        Assert.True(cancel.IsCancellationRequested);
        Assert.Equal(fixture.Before.Payload, result.Payload);
        Assert.Equal(fixture.Before.Payload, Assert.Single(fixture.Vault.List()).Payload);
        Assert.Null(fixture.Vault.UndoableId);
    }

    [Fact]
    public void FailedProtectDoesNotConsumeUndoOrChangeDurableBytes()
    {
        using var fixture = new Fixture();
        var before = fixture.Bytes();
        fixture.Crypto.WriteHook = _ => throw new CryptographicException("synthetic");
        Assert.Throws<CryptographicException>(() => fixture.Vault.UndoReviewed(fixture.After));
        Assert.Equal(before, fixture.Bytes());
        Assert.Equal(fixture.After.Id, fixture.Vault.UndoableId);
        fixture.Crypto.WriteHook = null;
        Assert.Equal(fixture.Before.Payload, fixture.Vault.UndoReviewed(fixture.After).Payload);
    }
}
