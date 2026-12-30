using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;

namespace Weave.Windows.Core;

/// <summary>Proves forwarding through the core to this session's loopback responder.</summary>
internal sealed class CoreReadinessProbe : IAsyncDisposable
{
    private readonly TcpListener _listener;
    private readonly byte[] _key = RandomNumberGenerator.GetBytes(32);
    private readonly CancellationTokenSource _stopping = new();
    private readonly Task _serving;

    public CoreReadinessProbe(int targetPort)
    {
        if (targetPort is < 1 or > 65535) throw new InvalidDataException("Missing session readiness endpoint.");
        _listener = new(IPAddress.Loopback, targetPort) { ExclusiveAddressUse = true };
        try { _listener.Start(); }
        catch
        {
            _listener.Stop();
            CryptographicOperations.ZeroMemory(_key);
            _stopping.Dispose();
            throw;
        }
        _serving = ServeAsync();
    }

    public async Task<bool> IsForwardingAsync(int listenPort, CancellationToken token)
    {
        if (_serving.IsCompleted) throw new IOException("The session readiness responder stopped.");
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(1));
        using var connection = new TcpClient { NoDelay = true };
        try
        {
            await connection.ConnectAsync(IPAddress.Loopback, listenPort, deadline.Token).ConfigureAwait(false);
            var challenge = RandomNumberGenerator.GetBytes(32);
            var response = new byte[32];
            var stream = connection.GetStream();
            await stream.WriteAsync(challenge, deadline.Token).ConfigureAwait(false);
            await stream.ReadExactlyAsync(response, deadline.Token).ConfigureAwait(false);
            return CryptographicOperations.FixedTimeEquals(response, HMACSHA256.HashData(_key, challenge));
        }
        catch (Exception error) when (error is IOException or SocketException or OperationCanceledException)
        {
            token.ThrowIfCancellationRequested();
            return false;
        }
    }

    // The fixed forwarding tunnel has its own listener. Even with a responsive
    // controller it cannot prove the local proxy port used by Windows is accepting.
    internal static async Task<bool> IsMixedProxyListeningAsync(int port, CancellationToken token) =>
        await ObserveLocalHandshakeAsync(port, token).ConfigureAwait(false) == LocalProxyHandshake.Answered;

    // Deterministic test clock for the identical bounded anonymous greeting.
    // The ordinary runtime overload above keeps its real one-second deadline.
    internal static async Task<bool> IsMixedProxyListeningAsync(int port, CancellationToken token, TimeProvider timeProvider) =>
        await ObserveLocalHandshakeAsync(port, token, timeProvider).ConfigureAwait(false) == LocalProxyHandshake.Answered;

    // Distinguish the observed local phases without guessing which process answered,
    // what happened beyond the listener, or whether either public IP family works.
    internal static async Task<LocalProxyHandshake> ObserveLocalHandshakeAsync(int port, CancellationToken token)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(1));
        return await ObserveLocalHandshakeCoreAsync(port, token, deadline.Token).ConfigureAwait(false);
    }

    // Test seam only: the timer still has the same one-second budget. Tests
    // control the clock while exercising the real socket/protocol and caller
    // cancellation. Do not substitute this overload for the runtime path.
    internal static async Task<LocalProxyHandshake> ObserveLocalHandshakeAsync(int port, CancellationToken token, TimeProvider timeProvider)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(1), timeProvider);
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token, timeout.Token);
        return await ObserveLocalHandshakeCoreAsync(port, token, deadline.Token).ConfigureAwait(false);
    }

    private static async Task<LocalProxyHandshake> ObserveLocalHandshakeCoreAsync(int port, CancellationToken token, CancellationToken deadlineToken)
    {
        using var connection = new TcpClient(AddressFamily.InterNetwork) { NoDelay = true };
        bool connected = false;
        try
        {
            await connection.ConnectAsync(IPAddress.Loopback, port, deadlineToken).ConfigureAwait(false);
            connected = true;
            var stream = connection.GetStream();
            await stream.WriteAsync(new byte[] { 5, 1, 0 }, deadlineToken).ConfigureAwait(false);
            var response = new byte[2];
            await stream.ReadExactlyAsync(response, deadlineToken).ConfigureAwait(false);
            return response[0] == 5 && response[1] == 0 ? LocalProxyHandshake.Answered : LocalProxyHandshake.UnexpectedResponse;
        }
        catch (Exception ex) when (ex is SocketException or IOException or OperationCanceledException)
        {
            token.ThrowIfCancellationRequested();
            return connected ? LocalProxyHandshake.HandshakeIncomplete : LocalProxyHandshake.ConnectNotEstablished;
        }
    }

    private async Task ServeAsync()
    {
        try
        {
            while (!_stopping.IsCancellationRequested)
            {
                using var connection = await _listener.AcceptTcpClientAsync(_stopping.Token).ConfigureAwait(false);
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(_stopping.Token);
                deadline.CancelAfter(TimeSpan.FromSeconds(1));
                try
                {
                    var stream = connection.GetStream();
                    var challenge = new byte[32];
                    await stream.ReadExactlyAsync(challenge, deadline.Token).ConfigureAwait(false);
                    await stream.WriteAsync(HMACSHA256.HashData(_key, challenge), deadline.Token).ConfigureAwait(false);
                }
                catch (Exception error) when (error is IOException or SocketException or OperationCanceledException) { }
            }
        }
        catch (Exception error) when (_stopping.IsCancellationRequested && error is OperationCanceledException or SocketException or ObjectDisposedException) { }
    }

    public async ValueTask DisposeAsync()
    {
        _stopping.Cancel();
        _listener.Stop();
        await _serving.ConfigureAwait(false);
        CryptographicOperations.ZeroMemory(_key);
        _stopping.Dispose();
    }
}
