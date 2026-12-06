using System.Net;
using System.Collections.Concurrent;

namespace Weave.Windows.Core.Tests;

public class NetworkDiagnosticsTests
{
    [Theory]
    [InlineData("8.8.8.8", false, true)]
    [InlineData("2606:4700:4700::1111", true, true)]
    [InlineData("127.0.0.1", false, false)]
    [InlineData("10.0.0.2", false, false)]
    [InlineData("192.0.2.10", false, false)]
    [InlineData("100.64.0.1", false, false)]
    [InlineData("::1", true, false)]
    [InlineData("fd00::1", true, false)]
    [InlineData("2001:db8::1", true, false)]
    [InlineData("8.8.8.8", true, false)]
    [InlineData("0x08080808", false, false)]
    [InlineData("8.8.2056", false, false)]
    [InlineData("192.88.99.17", false, false)]
    [InlineData("2002:0808:0808::1", true, false)]
    [InlineData("3fff:ffff::1", true, true)]
    [InlineData("3fff:00ff::1", true, false)]
    [InlineData("64:ff9b::808:808", true, false)]
    [InlineData("2606:4700:4700::1111%0", true, false)]
    public void ExitEvidenceRejectsWrongFamiliesAndPlaceholders(string value, bool ipv6, bool expected)
        => Assert.Equal(expected, NetworkDiagnostics.IsExpectedExitAddress(value, ipv6));

    [Fact]
    public async Task DualStackResultsArriveIndependentlyAndRedirectsAreNotVerified()
    {
        using var client = new HttpClient(new Fixture());
        var progress = new Capture();
        var results = await NetworkDiagnostics.RunUsingClientAsync(client, CancellationToken.None, progress);
        Assert.Equal(11, results.Count);
        Assert.Equal(11, progress.Results.Count);
        Assert.Equal("8.8.8.8", results[0].Result);
        Assert.Equal("2606:4700:4700::1111", results[1].Result);
        Assert.All(results.Where(result => result.HttpStatus.HasValue), result => Assert.False(result.EndpointVerified));
    }

    [Fact]
    public async Task CancellationDoesNotPublishSuccessfulRows()
    {
        using var token = new CancellationTokenSource();
        token.Cancel();
        var progress = new Capture();
        using var client = new HttpClient(new Fixture());
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => NetworkDiagnostics.RunUsingClientAsync(client, token.Token, progress));
        Assert.Empty(progress.Results);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task OversizedExitResponseCannotSuppressSiblingOrReadBeyondBound(bool declaredLength)
    {
        var source = new GeneratedBody();
        using var client = new HttpClient(new ExitFixture(source, declaredLength));
        var results = await NetworkDiagnostics.RunUsingClientAsync(client, CancellationToken.None);
        Assert.Equal(ProbeFailure.InvalidResponse, results[0].Failure);
        Assert.Equal("2606:4700:4700::1111", results[1].Result);
        Assert.Equal(declaredLength ? 0 : 4097, source.ReadBytes);
        Assert.Equal(11, results.Count);
    }

    private sealed class ExitFixture(GeneratedBody body, bool declaredLength) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            if (request.RequestUri!.Host.StartsWith("api4."))
            {
                var content = new StreamContent(body);
                if (declaredLength) content.Headers.ContentLength = 100_000;
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = content });
            }
            if (request.RequestUri.Host.StartsWith("api6."))
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) {
                    Content = new StringContent("{\"ip\":\"2606:4700:4700::1111\"}") });
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.Forbidden));
        }
    }

    private sealed class GeneratedBody : Stream
    {
        public int ReadBytes { get; private set; }
        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override int Read(byte[] buffer, int offset, int count) => Take(buffer.AsSpan(offset,count));
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default) =>
            ValueTask.FromResult(Take(buffer.Span));
        private int Take(Span<byte> buffer)
        {
            var length = Math.Min(buffer.Length, 500);
            buffer[..length].Fill((byte)' ');
            ReadBytes += length;
            return length;
        }
        public override void Flush() => throw new NotSupportedException();
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    }

    private sealed class Capture : IProgress<ProbeResult>
    {
        public ConcurrentBag<ProbeResult> Results { get; } = new();
        public void Report(ProbeResult result) => Results.Add(result);
    }
    private sealed class Fixture : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            var host = request.RequestUri!.Host;
            return Task.FromResult(host.Contains("ipify")
                ? new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("{\"ip\":\"" + (host.StartsWith("api6") ? "2606:4700:4700::1111" : "8.8.8.8") + "\"}") }
                : new HttpResponseMessage(HttpStatusCode.Found));
        }
    }
}
