using System.Collections.Concurrent;
using System.Net;
using System.Security.Cryptography;
using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class SignedConnectivityFallbackTests
{
    // Ephemeral test identity, never an enrolled production private key.
    private readonly byte[] key;
    private readonly byte[] wire;
    public SignedConnectivityFallbackTests()
    {
        using var rsa = RSA.Create(2048);
        key = rsa.ExportSubjectPublicKeyInfo();
        var prefix = Encoding.ASCII.GetBytes("WEAVE-WINDOWS-UPDATE/1\nstable\nwin-x64\n0.5.11\n1\n" + new string('a', 64) + "\n");
        var signature = rsa.SignData(prefix, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        wire = [.. prefix, .. Encoding.ASCII.GetBytes(Convert.ToBase64String(signature) + "\n")];
    }

    [Fact]
    public async Task AFast204DoesNotSendAdditionalOfficialFeedRequest()
    {
        var proxy = new Fixture(204, 200, wire);
        using var client = new HttpClient(proxy);
        var state = await ConnectionHealth.CheckPathsAsync(client, false, NoWindows, CancellationToken.None, key);
        Assert.Equal(ConnectionHealthState.Reachable, state);
        Assert.Equal(2, proxy.Calls.Count);
        Assert.DoesNotContain(WindowsUpdate.Feed.AbsoluteUri, proxy.Calls);
    }

    [Fact]
    public async Task IndependentSignedOfficialHttpsConfirmsASelectiveProxy()
    {
        var proxy = new Fixture(502, 200, wire);
        using var client = new HttpClient(proxy);
        var state = await ConnectionHealth.CheckPathsAsync(client, false, NoWindows, CancellationToken.None, key);
        Assert.Equal(ConnectionHealthState.Reachable, state);
        Assert.Equal(1, proxy.Calls.Count(url => url == WindowsUpdate.Feed.AbsoluteUri));
        Assert.Equal(3, proxy.Calls.Count);
    }

    [Theory]
    [InlineData(200, "html")]
    [InlineData(200, "bad-signature")]
    [InlineData(200, "oversize")]
    [InlineData(302, "valid")]
    [InlineData(403, "valid")]
    [InlineData(204, "valid")]
    [InlineData(200, "wrong-key")]
    public async Task InvalidOrUnverifiedResponsesNeverConfirm(int status, string body)
    {
        byte[] payload = body switch
        {
            "html" => "<html>Sign in for Internet</html>"u8.ToArray(),
            "oversize" => new byte[WindowsUpdate.MaxFeedBytes + 1],
            "bad-signature" => Tamper(wire),
            _ => wire,
        };
        using var different = RSA.Create(2048);
        var expectedKey = body == "wrong-key" ? different.ExportSubjectPublicKeyInfo() : key;
        var proxy = new Fixture(502, status, payload);
        using var client = new HttpClient(proxy);
        // A failed explicit listener check must not create a Windows-route
        // client, even if TUN was requested.
        var state = await ConnectionHealth.CheckPathsAsync(client, true, NoWindows, CancellationToken.None, expectedKey);
        Assert.Equal(ConnectionHealthState.ProxyUnconfirmed, state);
        Assert.Equal(1, proxy.Calls.Count(url => url == WindowsUpdate.Feed.AbsoluteUri));
        Assert.Equal(3, proxy.Calls.Count);
        Assert.DoesNotContain("https://example.invalid/portal", proxy.Calls);
    }

    [Theory]
    [InlineData(200, ConnectionHealthState.Reachable)]
    [InlineData(403, ConnectionHealthState.TunUnconfirmed)]
    public async Task TunMustProveBothPathsIndependently(int windowsFeedStatus, ConnectionHealthState expected)
    {
        var proxy = new Fixture(502, 200, wire);
        var windows = new Fixture(502, windowsFeedStatus, wire);
        using var client = new HttpClient(proxy);
        var created = 0;
        var state = await ConnectionHealth.CheckPathsAsync(client, true, () => { created++; return new HttpClient(windows); },
            CancellationToken.None, key);
        Assert.Equal(expected, state);
        Assert.Equal(1, created);
        Assert.Equal(1, proxy.Calls.Count(x => x == WindowsUpdate.Feed.AbsoluteUri));
        Assert.Equal(1, windows.Calls.Count(x => x == WindowsUpdate.Feed.AbsoluteUri));
    }

    [Fact]
    public async Task CancellingAnOwnedAttemptDoesNotPublishFallbackSuccessOrStartLaterRequest()
    {
        var proxy = new Fixture(502, 200, wire);
        using var client = new HttpClient(proxy);
        using var cancel = new CancellationTokenSource();
        cancel.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            ConnectionHealth.CheckPathsAsync(client, false, NoWindows, cancel.Token, key));
        Assert.Empty(proxy.Calls);
    }

    [Fact]
    public async Task MissingPublicKeyRetainsOnlyOriginalProbesWithoutClaimingNewEvidence()
    {
        var proxy = new Fixture(502, 200, wire);
        using var client = new HttpClient(proxy);
        Assert.Equal(ConnectionHealthState.ProxyUnconfirmed,
            await ConnectionHealth.CheckPathsAsync(client, true, NoWindows, CancellationToken.None));
        Assert.Equal(2, proxy.Calls.Count);
        Assert.DoesNotContain(WindowsUpdate.Feed.AbsoluteUri, proxy.Calls);
    }

    [Fact]
    public async Task CancellationAfterActualFallbackRequestCannotReportSuccess()
    {
        using var handler = new BlockingFeed();
        using var client = new HttpClient(handler);
        using var cancel = new CancellationTokenSource();
        var result = ConnectionHealth.CheckPathsAsync(client, true, NoWindows, cancel.Token, key);
        await handler.Started.Task.WaitAsync(TimeSpan.FromSeconds(3));
        cancel.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(async () => { _ = await result; });
        Assert.Equal(1, handler.FeedRequests);
    }

    [Fact]
    public async Task OversizedUnknownLengthFeedReadsAtMostOneByteBeyondTheBound()
    {
        using var body = new UnknownLengthStream(WindowsUpdate.MaxFeedBytes * 8);
        using var handler = new StreamingFeed(body);
        using var client = new HttpClient(handler);
        Assert.Equal(ConnectionHealthState.ProxyUnconfirmed,
            await ConnectionHealth.CheckPathsAsync(client, false, NoWindows, CancellationToken.None, key));
        Assert.Equal(WindowsUpdate.MaxFeedBytes + 1, body.BytesRead);
    }

    private sealed class BlockingFeed : HttpMessageHandler
    {
        internal TaskCompletionSource Started { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal int FeedRequests;
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            if (request.RequestUri != WindowsUpdate.Feed) return new HttpResponseMessage(HttpStatusCode.BadGateway);
            Interlocked.Increment(ref FeedRequests);
            Started.SetResult();
            await Task.Delay(Timeout.InfiniteTimeSpan, token);
            throw new InvalidOperationException("Cancelled feed cannot complete");
        }
    }
    private sealed class StreamingFeed(UnknownLengthStream body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            if (request.RequestUri != WindowsUpdate.Feed)
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadGateway));
            var response = new HttpResponseMessage(HttpStatusCode.OK) { Content = new StreamContent(body) };
            Assert.Null(response.Content.Headers.ContentLength);
            return Task.FromResult(response);
        }
    }
    private sealed class UnknownLengthStream(int length) : Stream
    {
        internal int BytesRead { get; private set; }
        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override void Flush() => throw new NotSupportedException();
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
        public override int Read(byte[] buffer, int offset, int count)
        {
            var n = Math.Min(count, length - BytesRead);
            Array.Clear(buffer, offset, n);
            BytesRead += n;
            return n;
        }
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var n = Math.Min(buffer.Length, length - BytesRead);
            buffer.Span[..n].Clear();
            BytesRead += n;
            return ValueTask.FromResult(n);
        }
    }

    private static byte[] Tamper(byte[] value)
    {
        var copy = value.ToArray();
        var at = Encoding.ASCII.GetString(copy).IndexOf(new string('a', 64), StringComparison.Ordinal);
        copy[at] = (byte)'b';
        return copy;
    }
    private static HttpClient NoWindows() => throw new InvalidOperationException("No unproxied fallback allowed");
    private sealed class Fixture(int legacyStatus, int feedStatus, byte[] payload) : HttpMessageHandler
    {
        internal ConcurrentQueue<string> Calls { get; } = new();
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            var url = request.RequestUri!.AbsoluteUri;
            Calls.Enqueue(url);
            Assert.Equal("GET", request.Method.Method);
            Assert.Null(request.Headers.Authorization);
            Assert.False(request.Headers.Contains("Cookie"));
            if (request.RequestUri == WindowsUpdate.Feed)
            {
                var message = new HttpResponseMessage((HttpStatusCode)feedStatus) { Content = new ByteArrayContent(payload) };
                if (feedStatus == 302) message.Headers.Location = new Uri("https://example.invalid/portal");
                return Task.FromResult(message);
            }
            Assert.Contains(url, new[] { "https://www.google.com/generate_204", "https://www.youtube.com/generate_204" });
            return Task.FromResult(new HttpResponseMessage((HttpStatusCode)legacyStatus));
        }
    }
}
