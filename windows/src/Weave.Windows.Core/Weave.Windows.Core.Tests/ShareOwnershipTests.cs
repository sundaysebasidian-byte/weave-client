using System.Security.Cryptography;
using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class ShareOwnershipTests
{
    [Fact]
    public void LateCreateCannotOwnARevokedGeneration()
    {
        var state = new ShareOwnership<object>();
        var (start, retired) = state.Advance();
        Assert.Null(retired);
        var (stop, stopped) = state.Advance();
        Assert.Null(stopped);
        Assert.False(state.TryOwn(start, new object()));
        Assert.True(state.IsCurrent(stop));
        Assert.Null(state.Current);
    }

    [Fact]
    public void ExactOwnerRetiresOnceAndOldCompletionCannotClearReplacement()
    {
        var state = new ShareOwnership<object>();
        var (first, _) = state.Advance();
        var old = new object();
        Assert.True(state.TryOwn(first, old));
        Assert.False(state.TryOwn(first, new object()));
        var (second, retired) = state.Advance();
        Assert.Same(old, retired);
        var replacement = new object();
        Assert.True(state.TryOwn(second, replacement));
        Assert.False(state.ReleaseIfOwned(first, old));
        Assert.True(state.IsOwner(second, replacement));
        Assert.True(state.ReleaseIfOwned(second, replacement));
        Assert.False(state.ReleaseIfOwned(second, replacement));
        Assert.Null(state.Current);
    }

    [Fact]
    public async Task LoopbackServerConcurrentDisposeDrainsAndZerosKeyExactlyOnce()
    {
        await using var server = new OneTimeLanTransferServer("127.0.0.1",
            [new("synthetic", "clipboard://fixture", "inert")]);
        await Task.WhenAll(server.DisposeAsync().AsTask(), server.DisposeAsync().AsTask());
        Assert.True(server.Completion.IsCompleted);
        Assert.All(server.Link.Key, b => Assert.Equal((byte)0, b));
    }

    [Fact]
    public async Task NaturallyCompletedLoopbackServerCanBeRetiredWithoutReplayingOrRetainingKey()
    {
        await using var server = new OneTimeLanTransferServer("127.0.0.1",
            [new("synthetic", "clipboard://fixture", "inert")]);
        var clientLink = LanTransferLink.Parse(server.Link.Encode());
        try
        {
            var items = await LanTransferClient.FetchAsync(clientLink, CancellationToken.None);
            Assert.Single(items);
            Assert.Equal("inert", items[0].Payload);
            await server.Completion.WaitAsync(TimeSpan.FromSeconds(5));
            await Task.WhenAll(server.DisposeAsync().AsTask(), server.DisposeAsync().AsTask());
            Assert.True(server.Completion.IsCompleted);
            Assert.All(server.Link.Key, b => Assert.Equal((byte)0, b));
        }
        finally { CryptographicOperations.ZeroMemory(clientLink.Key); }
    }
}