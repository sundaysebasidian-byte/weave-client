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
    private volatile string? _nonce;
    private volatile bool _reject;
    private int _forwarded, _rejected, _served;
    public int ProxyPort => ((IPEndPoint)_relay.LocalEndpoint).Port;
    private int OriginPort => ((IPEndPoint)_origin.LocalEndpoint).Port;
    private string Authority => _address.AddressFamily == AddressFamily.InterNetworkV6 ? $"[::1]:{OriginPort}" : $"127.0.0.1:{OriginPort}";

    public LoopbackPath(IPAddress address)
    {
        _address = address;
        _origin = new TcpListener(address, 0);
        if (address.AddressFamily == AddressFamily.InterNetworkV6) _origin.Server.DualMode = false;
        try { _origin.Start(); _relay.Start(); }
        catch { _origin.Stop(); _relay.Stop(); _lifetime.Dispose(); throw; }
        _accept = [AcceptAsync(_origin, OriginAsync), AcceptAsync(_relay, RelayAsync)];
    }

    public string ProbeUrl(string nonce) => $"http://{Authority}/probe/{nonce}";
    public (int F, int R, int S) Begin(string nonce, bool reject)
    {
        _reject = reject;
        _nonce = nonce;
        return (Volatile.Read(ref _forwarded), Volatile.Read(ref _rejected), Volatile.Read(ref _served));
    }
    public (int Forwarded, int Rejected, int Served) Delta((int F, int R, int S) old) =>
        (Volatile.Read(ref _forwarded) - old.F, Volatile.Read(ref _rejected) - old.R, Volatile.Read(ref _served) - old.S);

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
        var nonce = _nonce;
        if (nonce is null || !IsNonceRequest(request, nonce)) { await ReplyAsync(client.GetStream(), "404 Not Found", "", token); return; }
        Interlocked.Increment(ref _served);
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
        var nonce = _nonce;
        if (nonce is null || !IsNonceRequest(request, nonce))
        { await ReplyAsync(down, "404 Not Found", "", token); return; }
        if (_reject)
        {
            Interlocked.Increment(ref _rejected);
            await ReplyAsync(down, "503 Service Unavailable", "<!doctype html><title>Fixture unavailable</title>", token);
            return;
        }
        using var upstream = new TcpClient(_address.AddressFamily);
        await upstream.ConnectAsync(_address, OriginPort, token); // Never forward to any address supplied by the client.
        var up = upstream.GetStream();
        Interlocked.Increment(ref _forwarded);
        await up.WriteAsync(Encoding.ASCII.GetBytes(request), token);
        await up.CopyToAsync(down, token);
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
