using System.Net;
using System.Net.Sockets;

namespace Weave.Windows.Core.Tests;

public class LocalProxyHandshakeTests
{
    [Theory]
    [InlineData(5, 0, true)]
    [InlineData(5, 2, false)]
    [InlineData(4, 0, false)]
    public async Task LocalSnapshotActionSendsOnlyAnAnonymousGreeting(byte version, byte method, bool answers)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(6));
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        var result = SystemProxySnapshot.CheckLocalPortAsync(new(port, true, new Dictionary<string,int>()),
            () => true, CoreReadinessProbe.IsMixedProxyListeningAsync, timeout.Token);
        using var peer = await listener.AcceptTcpClientAsync(timeout.Token);
        var stream = peer.GetStream();
        var hello = new byte[3];
        await stream.ReadExactlyAsync(hello, timeout.Token);
        Assert.Equal(new byte[]{5,1,0}, hello);
        await stream.WriteAsync(new byte[]{version,method}, timeout.Token);
        Assert.Equal(answers ? LocalProxyHandshake.Answered : LocalProxyHandshake.NoConfirmation, await result);
        Assert.Equal(0, await stream.ReadAsync(new byte[1], timeout.Token)); // no destination/address was sent
    }

    [Fact]
    public async Task ReplacedSessionSuppressesResponseAndDisconnectedSessionNeverProbes()
    {
        var endpoint = new ConnectionEndpoint(49152, false, new Dictionary<string,int>());
        bool current = true;
        var latch = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var result = SystemProxySnapshot.CheckLocalPortAsync(endpoint, () => current, (_,_) => latch.Task, default);
        current = false; latch.SetResult(true);
        Assert.Equal(LocalProxyHandshake.Stale, await result);
        foreach(var absent in new ConnectionEndpoint?[]{null,endpoint,endpoint with{MixedPort=0},endpoint with{MixedPort=65536}})
            Assert.Equal(LocalProxyHandshake.Stale, await SystemProxySnapshot.CheckLocalPortAsync(absent,
                () => absent?.MixedPort != 49152, (_,_) => throw new Exception("Unexpected socket"), default));
    }

    [Fact]
    public async Task ClosureSuppressesEvenAnAlreadySuccessfulProbe()
    {
        using var cts = new CancellationTokenSource();
        var gate = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var result = SystemProxySnapshot.CheckLocalPortAsync(new(49152,false,new Dictionary<string,int>()),
            () => true, (_,_) => gate.Task, cts.Token);
        cts.Cancel(); gate.SetResult(true);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => result);
    }
}
