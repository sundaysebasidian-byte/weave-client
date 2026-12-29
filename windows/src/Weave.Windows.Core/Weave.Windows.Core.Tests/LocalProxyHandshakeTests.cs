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
        var clock = new ControlledHandshakeClock();
        var result = SystemProxySnapshot.CheckLocalPortAsync(new(port, true, new Dictionary<string,int>()),
            () => true, (p,t) => CoreReadinessProbe.ObserveLocalHandshakeAsync(p,t,clock), timeout.Token);
        using var peer = await listener.AcceptTcpClientAsync(timeout.Token);
        var stream = peer.GetStream();
        var hello = new byte[3];
        await stream.ReadExactlyAsync(hello, timeout.Token);
        Assert.Equal(new byte[]{5,1,0}, hello);
        await stream.WriteAsync(new byte[]{version,method}, timeout.Token);
        Assert.Equal(answers ? LocalProxyHandshake.Answered : LocalProxyHandshake.UnexpectedResponse, await result);
        clock.AssertFinished();
        Assert.Equal(0, await stream.ReadAsync(new byte[1], timeout.Token)); // no destination/address was sent
    }

    [Fact]
    public async Task ReplacedSessionSuppressesResponseAndDisconnectedSessionNeverProbes()
    {
        var endpoint = new ConnectionEndpoint(49152, false, new Dictionary<string,int>());
        bool current = true;
        var latch = new TaskCompletionSource<LocalProxyHandshake>(TaskCreationOptions.RunContinuationsAsynchronously);
        var result = SystemProxySnapshot.CheckLocalPortAsync(endpoint, () => current, (_,_) => latch.Task, default);
        current = false; latch.SetResult(LocalProxyHandshake.UnexpectedResponse);
        Assert.Equal(LocalProxyHandshake.Stale, await result);
        foreach(var absent in new ConnectionEndpoint?[]{null,endpoint,endpoint with{MixedPort=0},endpoint with{MixedPort=65536}})
            Assert.Equal(LocalProxyHandshake.Stale, await SystemProxySnapshot.CheckLocalPortAsync(absent,
                () => absent?.MixedPort != 49152, (_,_) => throw new Exception("Unexpected socket"), default));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task EstablishedConnectionWithPartialOrNoReplyIsNotAConnectFailure(bool partial)
    {
        using var guard = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var clock = new ControlledHandshakeClock();
        var check = CoreReadinessProbe.ObserveLocalHandshakeAsync(((IPEndPoint)listener.LocalEndpoint).Port, guard.Token, clock);
        using var peer = await listener.AcceptTcpClientAsync(guard.Token);
        var stream = peer.GetStream();
        var request = new byte[3];
        await stream.ReadExactlyAsync(request, guard.Token);
        Assert.Equal(new byte[] {5,1,0}, request);
        Assert.False(check.IsCompleted);
        if (partial)
        {
            await stream.WriteAsync(new byte[] {5}, guard.Token);
            peer.Client.Shutdown(SocketShutdown.Send);
        }
        else
        {
            // Genuine unanswered real socket. Expire the exact one-second
            // virtual timer only after the real complete greeting is observed.
            clock.Expire();
        }
        Assert.Equal(LocalProxyHandshake.HandshakeIncomplete, await check);
        clock.AssertFinished();
        Assert.Equal(0, await stream.ReadAsync(new byte[1], guard.Token));
    }

    [Fact]
    public async Task BoundButNotListeningIsNotAHandshakeFailure()
    {
        using var bound = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp) { ExclusiveAddressUse = true };
        bound.Bind(new IPEndPoint(IPAddress.Loopback, 0));
        using var guard = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        var result = await CoreReadinessProbe.ObserveLocalHandshakeAsync(((IPEndPoint)bound.LocalEndPoint!).Port, guard.Token);
        Assert.Equal(LocalProxyHandshake.ConnectNotEstablished, result);
    }

    [Fact]
    public async Task ClosureSuppressesEvenAnAlreadySuccessfulProbe()
    {
        using var cts = new CancellationTokenSource();
        var gate = new TaskCompletionSource<LocalProxyHandshake>(TaskCreationOptions.RunContinuationsAsynchronously);
        var result = SystemProxySnapshot.CheckLocalPortAsync(new(49152,false,new Dictionary<string,int>()),
            () => true, (_,_) => gate.Task, cts.Token);
        cts.Cancel(); gate.SetResult(LocalProxyHandshake.Answered);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => result);
    }
}


// Test-owned single one-second deadline. A separate real wall-clock guard
// on every test bounds missing transport, timer or cancellation progress.
// Never depend on thread-pool scheduling finishing a greeting in wall-clock 1s.
internal sealed class ControlledHandshakeClock : TimeProvider
{
    private HeldTimer? _timer;

    public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
    {
        Assert.Equal(TimeSpan.FromSeconds(1), dueTime);
        Assert.Equal(Timeout.InfiniteTimeSpan, period);
        var timer = new HeldTimer(callback, state);
        Assert.Null(Interlocked.CompareExchange(ref _timer, timer, null));
        return timer;
    }

    internal void Expire() => (_timer ?? throw new InvalidOperationException("No handshake timer was armed.")).Expire();

    internal void AssertFinished()
    {
        var timer = _timer ?? throw new InvalidOperationException("No handshake timer was armed.");
        Assert.True(timer.IsDisposed);
    }

    private sealed class HeldTimer(TimerCallback callback, object? state) : ITimer
    {
        private TimerCallback? _callback = callback;
        private int _disposed;
        internal bool IsDisposed => Volatile.Read(ref _disposed) != 0;
        public bool Change(TimeSpan dueTime, TimeSpan period) =>
            throw new InvalidOperationException("Unexpected repeated handshake timer admission.");
        internal void Expire()
        {
            var current = Interlocked.Exchange(ref _callback, null) ??
                throw new InvalidOperationException("Handshake timer already expired or disposed.");
            current(state);
        }
        public void Dispose()
        {
            Interlocked.Exchange(ref _disposed, 1);
            Interlocked.Exchange(ref _callback, null);
        }
        public ValueTask DisposeAsync() { Dispose(); return ValueTask.CompletedTask; }
    }
}
