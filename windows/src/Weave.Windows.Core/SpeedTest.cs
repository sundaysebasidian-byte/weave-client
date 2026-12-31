using System.Diagnostics;
using System.Net;

namespace Weave.Windows.Core;

/// <summary>Bits per second, or null while a stage has nothing to say yet or did not work.</summary>
internal readonly record struct SpeedTestReading(double? Download, double? Upload);

/// <summary>How fast the current exit moves data to and from Cloudflare. Bounded in time and in bytes.</summary>
internal static class SpeedTest
{
    internal const int MaxDownload = 50_000_000, MaxUpload = 20_000_000;
    private static readonly TimeSpan StageTime = TimeSpan.FromSeconds(8), WarmUp = TimeSpan.FromSeconds(1);

    internal static async Task<SpeedTestReading> RunAsync(ConnectionEndpoint endpoint, IProgress<SpeedTestReading> progress, CancellationToken token)
    {
        using var handler = new SocketsHttpHandler
        {
            Proxy = new WebProxy($"http://127.0.0.1:{endpoint.MixedPort}"), UseProxy = true,
            AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(8),
        };
        using var client = new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
        return await RunAsync(client, progress, TimeProvider.System, token).ConfigureAwait(false);
    }

    internal static async Task<SpeedTestReading> RunAsync(HttpClient client, IProgress<SpeedTestReading> progress, TimeProvider time, CancellationToken token)
    {
        var reading = new SpeedTestReading();
        reading = reading with { Download = await StageAsync(false, value => progress.Report(reading with { Download = value })).ConfigureAwait(false) };
        progress.Report(reading);
        return reading with { Upload = await StageAsync(true, value => progress.Report(reading with { Upload = value })).ConfigureAwait(false) };

        async Task<double?> StageAsync(bool upload, Action<double> report)
        {
            using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
            // Connecting may take a while; the measuring itself stops earlier.
            limit.CancelAfter(StageTime + TimeSpan.FromSeconds(8));
            var meter = new Meter(time, report);
            try
            {
                if (!upload)
                {
                    using var response = await client.GetAsync($"https://speed.cloudflare.com/__down?bytes={MaxDownload}", HttpCompletionOption.ResponseHeadersRead, limit.Token).ConfigureAwait(false);
                    if (response.StatusCode != HttpStatusCode.OK) return null;
                    await using var body = await response.Content.ReadAsStreamAsync(limit.Token).ConfigureAwait(false);
                    var buffer = new byte[64 * 1024];
                    int count;
                    while (!meter.Done && (count = await body.ReadAsync(buffer, limit.Token).ConfigureAwait(false)) > 0) meter.Add(count);
                }
                else
                {
                    using var content = new Upload(meter);
                    using var response = await client.PostAsync("https://speed.cloudflare.com/__up", content, limit.Token).ConfigureAwait(false);
                    if (!response.IsSuccessStatusCode) return null;
                }
            }
            // What was measured until then still counts, unless the user stopped the test.
            catch (Exception error) when (error is HttpRequestException or IOException or OperationCanceledException && !token.IsCancellationRequested) { }
            return meter.Rate;
        }
    }

    /// <summary>Leaves out the first second, in which a connection only finds its speed.</summary>
    private sealed class Meter(TimeProvider time, Action<double> report)
    {
        private long _start, _bytes, _counted, _from, _reported;

        internal bool Done => _start != 0 && time.GetElapsedTime(_start) >= StageTime;
        internal double? Rate { get; private set; }

        internal void Add(int count)
        {
            var now = time.GetTimestamp();
            if (_start == 0) { _start = _from = _reported = now; return; }
            _bytes += count;
            if (time.GetElapsedTime(_start, now) is var all && all < WarmUp)
            {
                // A small or fast transfer may end before the warm-up does.
                if (all.TotalMilliseconds >= 100) Rate = _bytes * 8 / all.TotalSeconds;
                return;
            }
            if (_from == _start) { _from = now; _counted = 0; return; }
            _counted += count;
            if (time.GetElapsedTime(_from, now) is not { TotalMilliseconds: >= 200 } span) return;
            Rate = _counted * 8 / span.TotalSeconds;
            if (time.GetElapsedTime(_reported, now).TotalMilliseconds < 250) return;
            _reported = now;
            report(Rate.Value);
        }
    }

    private sealed class Upload(Meter meter) : HttpContent
    {
        protected override async Task SerializeToStreamAsync(Stream stream, TransportContext? context, CancellationToken token)
        {
            var block = new byte[64 * 1024];
            // Random, so that nothing on the way can compress it.
            Random.Shared.NextBytes(block);
            for (var sent = 0; sent < MaxUpload && !meter.Done; sent += block.Length)
            {
                await stream.WriteAsync(block, token).ConfigureAwait(false);
                meter.Add(block.Length);
            }
        }

        protected override Task SerializeToStreamAsync(Stream stream, TransportContext? context) => SerializeToStreamAsync(stream, context, CancellationToken.None);

        // Sent in chunks, because the test may end early.
        protected override bool TryComputeLength(out long length) { length = 0; return false; }
    }
}
