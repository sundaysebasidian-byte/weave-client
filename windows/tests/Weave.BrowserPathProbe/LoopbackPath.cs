using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using System.Text;

internal sealed class LoopbackPath : IAsyncDisposable
{
    private readonly IPAddress _address;
    private readonly TcpListener _origin;
    private readonly TcpListener _relay = new(IPAddress.Loopback, 0);
    private readonly CancellationTokenSource _lifetime = new();
    private readonly ConcurrentBag<Task> _connections = new();
    private readonly Task[] _accept;
    private ObservationPhase? _phase;
    private readonly Func<ObservationPhase, CancellationToken, Task>? _beforeRelayDecision;
    public int ProxyPort => ((IPEndPoint)_relay.LocalEndpoint).Port;
    private int OriginPort => ((IPEndPoint)_origin.LocalEndpoint).Port;
    private string Authority => _address.AddressFamily == AddressFamily.InterNetworkV6 ? $"[::1]:{OriginPort}" : $"127.0.0.1:{OriginPort}";

    public LoopbackPath(IPAddress address, Func<ObservationPhase, CancellationToken, Task>? beforeRelayDecision = null)
    {
        _address = address;
        _beforeRelayDecision = beforeRelayDecision;
        _origin = new TcpListener(address, 0);
        if (address.AddressFamily == AddressFamily.InterNetworkV6) _origin.Server.DualMode = false;
        try { _origin.Start(); _relay.Start(); }
        catch { _origin.Stop(); _relay.Stop(); _lifetime.Dispose(); throw; }
        _accept = [AcceptAsync(_origin, OriginAsync), AcceptAsync(_relay, RelayAsync)];
    }

    public string ProbeUrl(string nonce) => $"http://{Authority}/probe/{nonce}";
    public ObservationPhase Begin(string nonce, bool reject)
    {
        var phase = new ObservationPhase(nonce, reject);
        Volatile.Write(ref _phase, phase);
        return phase;
    }

    // Both the immutable decision and the counters belong to one nonce. Late peers holding
    // an old phase can never increment a later phase's evidence, even across an await.
    internal sealed class ObservationPhase(string nonce, bool reject)
    {
        public string Nonce { get; } = nonce;
        public bool Reject { get; } = reject;
        private int _forwarded, _rejected, _served;
        public void RecordForwarded() => Interlocked.Increment(ref _forwarded);
        public void RecordRejected() => Interlocked.Increment(ref _rejected);
        public void RecordServed() => Interlocked.Increment(ref _served);
        public (int Forwarded, int Rejected, int Served) Counts =>
            (Volatile.Read(ref _forwarded), Volatile.Read(ref _rejected), Volatile.Read(ref _served));
    }

    private async Task AcceptAsync(TcpListener server, Func<TcpClient, CancellationToken, Task> handle)
    {
        while (!_lifetime.IsCancellationRequested)
        {
            var client = await server.AcceptTcpClientAsync(_lifetime.Token);
            _connections.Add(HandleAsync(client, handle));
        }
    }

    private async Task HandleAsync(TcpClient client, Func<TcpClient, CancellationToken, Task> handle)
    {
        using (client)
        using (var limit = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token))
        {
            limit.CancelAfter(TimeSpan.FromSeconds(9));
            try { await handle(client, limit.Token); }
            catch (Exception e) when (e is IOException or OperationCanceledException or SocketException) { }
        }
    }

    private async Task OriginAsync(TcpClient client, CancellationToken token)
    {
        if (!Equals(((IPEndPoint)client.Client.LocalEndPoint!).Address, _address)) throw new InvalidDataException("Wrong address family.");
        string request = await ReadHeaderAsync(client.GetStream(), token);
        var phase = Volatile.Read(ref _phase);
        if (phase is null || !IsNonceRequest(request, phase.Nonce)) { await ReplyAsync(client.GetStream(), "404 Not Found", "", token); return; }
        phase.RecordServed();
        var nonce = phase.Nonce;
        // Browser JavaScript, not the literal source, must produce the final nonce marker.
        await ReplyAsync(client.GetStream(), "200 OK", $"<!doctype html><html><body data-nonce='{nonce}'><div id='result'></div>" +
            "<script>document.getElementById('result').textContent=['rendered',document.body.dataset.nonce].join(':')</script></body></html>", token);
    }

    private async Task RelayAsync(TcpClient client, CancellationToken token)
    {
        var down = client.GetStream();
        string connect = await ReadHeaderAsync(down, token);
        if (!connect.StartsWith($"CONNECT {Authority} HTTP/1.", StringComparison.Ordinal))
        { await ReplyAsync(down, "403 Forbidden", "", token); return; }
        await down.WriteAsync("HTTP/1.1 200 Connection established\r\n\r\n"u8.ToArray(), token);
        // We serve a single local HTTP GET. Check the nonce INSIDE the tunnel; a favicon or speculative CONNECT is not evidence.
        string request = await ReadHeaderAsync(down, token);
        var phase = Volatile.Read(ref _phase);
        if (phase is null || !IsNonceRequest(request, phase.Nonce))
        { await ReplyAsync(down, "404 Not Found", "", token); return; }
        if (_beforeRelayDecision is not null) await _beforeRelayDecision(phase, token);
        if (phase.Reject)
        {
            phase.RecordRejected();
            await ReplyAsync(down, "503 Service Unavailable", "<!doctype html><title>Fixture unavailable</title>", token);
            return;
        }
        using var upstream = new TcpClient(_address.AddressFamily);
        await upstream.ConnectAsync(_address, OriginPort, token); // Never forward to any address supplied by the client.
        var up = upstream.GetStream();
        phase.RecordForwarded();
        await up.WriteAsync(Encoding.ASCII.GetBytes(request), token);
        await up.CopyToAsync(down, token);
    }

    // Deliberately interleave a previously matched real HTTP request with a new phase.
    // Test BOTH directions; with independent mutable flags/counters either would misattribute the old request.
    internal static async Task VerifyLatePeerAsync(bool oldRejected, CancellationToken token)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(8));
        var ct = timeout.Token;
        var captured = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var resume = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var previousNonce = Guid.NewGuid().ToString("N");
        await using var path = new LoopbackPath(IPAddress.Loopback, async (p, t) =>
        {
            if (p.Nonce != previousNonce) return;
            captured.TrySetResult(); await resume.Task.WaitAsync(t);
        });
        var old = path.Begin(previousNonce, oldRejected);
        var pending = RequestAsync(old.Nonce);
        try
        {
            await captured.Task.WaitAsync(ct);
            var current = path.Begin(Guid.NewGuid().ToString("N"), !oldRejected);
            resume.TrySetResult();
            string late = await pending.WaitAsync(ct);
            // An old positive request may reach the origin after the handover; its stale nonce
            // must then be refused there (404), never counted as a new positive or a new negative.
            var priorCounts = oldRejected ? (0, 1, 0) : (1, 0, 0);
            if (!late.StartsWith(oldRejected ? "HTTP/1.1 503 " : "HTTP/1.1 404 ", StringComparison.Ordinal) ||
                old.Counts != priorCounts || current.Counts != (0, 0, 0))
                throw new InvalidDataException("Late request contaminated a different phase.");
            string fresh = await RequestAsync(current.Nonce);
            var expected = current.Reject ? (0, 1, 0) : (1, 0, 1);
            if (!fresh.StartsWith(current.Reject ? "HTTP/1.1 503 " : "HTTP/1.1 200 ", StringComparison.Ordinal) ||
                current.Counts != expected || old.Counts != priorCounts)
                throw new InvalidDataException("Current-phase control did not have isolated, exact evidence.");
        }
        finally { resume.TrySetResult(); }
        async Task<string> RequestAsync(string nonce)
        {
            using var client = new TcpClient(AddressFamily.InterNetwork);
            await client.ConnectAsync(IPAddress.Loopback, path.ProxyPort, ct);
            var stream = client.GetStream();
            await stream.WriteAsync(Encoding.ASCII.GetBytes($"CONNECT {path.Authority} HTTP/1.1\r\nHost: {path.Authority}\r\n\r\n"), ct);
            if (!(await ReadHeaderAsync(stream, ct)).StartsWith("HTTP/1.1 200 ", StringComparison.Ordinal))
                throw new InvalidDataException("Local control tunnel did not open.");
            await stream.WriteAsync(Encoding.ASCII.GetBytes($"GET /probe/{nonce} HTTP/1.1\r\nHost: {path.Authority}\r\nConnection: close\r\n\r\n"), ct);
            return await ReadHeaderAsync(stream, ct);
        }
    }

    private static bool IsNonceRequest(string header, string nonce) =>
        header.StartsWith($"GET /probe/{nonce} HTTP/1.", StringComparison.Ordinal);

    private static async Task<string> ReadHeaderAsync(NetworkStream stream, CancellationToken token)
    {
        var buf = new byte[8192];
        for (int i = 0; i < buf.Length; ++i)
        {
            await stream.ReadExactlyAsync(buf.AsMemory(i, 1), token);
            if (i >= 3 && buf[i-3] == 13 && buf[i-2] == 10 && buf[i-1] == 13 && buf[i] == 10)
                return Encoding.ASCII.GetString(buf, 0, i+1);
        }
        throw new InvalidDataException("Fixture header exceeded 8 KiB.");
    }

    private static async Task ReplyAsync(NetworkStream stream, string status, string body, CancellationToken token)
    {
        var data = Encoding.UTF8.GetBytes(body);
        await stream.WriteAsync(Encoding.ASCII.GetBytes($"HTTP/1.1 {status}\r\nContent-Type: text/html; charset=utf-8\r\n" +
            $"Content-Length: {data.Length}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"), token);
        await stream.WriteAsync(data, token);
    }

    public async ValueTask DisposeAsync()
    {
        await _lifetime.CancelAsync();
        _origin.Stop(); _relay.Stop();
        try { await Task.WhenAll(_accept).WaitAsync(TimeSpan.FromSeconds(3)); }
        catch (Exception e) when (e is OperationCanceledException or SocketException or ObjectDisposedException) { }
        try { await Task.WhenAll(_connections.ToArray()).WaitAsync(TimeSpan.FromSeconds(3)); }
        finally { _lifetime.Dispose(); }
    }
}
