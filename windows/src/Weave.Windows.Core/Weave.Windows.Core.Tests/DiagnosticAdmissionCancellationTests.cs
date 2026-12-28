using System.Collections.Concurrent;
using System.Net;

namespace Weave.Windows.Core.Tests;

public class DiagnosticAdmissionCancellationTests
{
    [Fact]
    public async Task CancellingAtSlotReleaseNeverEntersQueuedTransport()
    {
        using var caller = new CancellationTokenSource();
        using var handler = new OrderedReleaseHandler(caller.Token);
        using var client = new HttpClient(handler, disposeHandler: false) { Timeout = Timeout.InfiniteTimeSpan };
        var progress = new Capture();
        var run = NetworkDiagnostics.RunUsingClientAsync(client, caller.Token, progress);
        // Both IP probes and the first website synchronously own all three
        // permits; the remaining eight jobs are already waiting on the gate.
        Assert.Equal(3, handler.Entries);
        Assert.Equal(new[] { "api4.ipify.org", "api6.ipify.org", "www.google.com" }, handler.InitialHosts);
        Assert.False(run.IsCompleted);

        // Registered after all waits: Cancel invokes this callback first
        // (LIFO). Caller is already canceled, but queued wait cancellation
        // callbacks cannot yet execute. Completing the owned responses frees
        // gate slots in that exact window, reproducing the hosted admission race.
        using var registration = caller.Token.Register(() => handler.ReleaseDuringCancellation(run));
        await Task.Run(caller.Cancel).WaitAsync(TimeSpan.FromSeconds(5));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run);
        Assert.True(handler.CallbackSawCancelled);
        Assert.True(handler.InterleavingReached, "Gate release/cancel interleaving did not settle before queued cancellation callbacks.");
        Assert.True(handler.LateEntries == 0,
            $"Canceled queued request entered closed HTTP handler: {handler.LateEntries} late, {handler.Entries} total.");
        Assert.Equal(3, handler.Entries);
        Assert.Empty(progress.Results);
    }

    [Fact]
    public async Task AlreadyCancelledRunEntersNeitherIpNorWebsiteTransport()
    {
        using var caller = new CancellationTokenSource();
        caller.Cancel();
        using var handler = new OrderedReleaseHandler(caller.Token);
        using var client = new HttpClient(handler, disposeHandler: false) { Timeout = Timeout.InfiniteTimeSpan };
        var progress = new Capture();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            NetworkDiagnostics.RunUsingClientAsync(client, caller.Token, progress));
        Assert.Equal(0, handler.Entries);
        Assert.Empty(progress.Results);
    }

    private sealed class Capture : IProgress<ProbeResult>
    {
        public ConcurrentBag<ProbeResult> Results { get; } = new();
        public void Report(ProbeResult result) => Results.Add(result);
    }

    private sealed class OrderedReleaseHandler(CancellationToken caller) : HttpMessageHandler
    {
        private readonly TaskCompletionSource<HttpResponseMessage>[] _responses =
            Enumerable.Range(0, 3).Select(_ => new TaskCompletionSource<HttpResponseMessage>()).ToArray();
        private readonly string[] _initialHosts = new string[3];
        private int _entries, _late;
        public int Entries => Volatile.Read(ref _entries);
        public int LateEntries => Volatile.Read(ref _late);
        public string[] InitialHosts => _initialHosts;
        public bool CallbackSawCancelled { get; private set; }
        public bool InterleavingReached { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            var ordinal = Interlocked.Increment(ref _entries);
            if (caller.IsCancellationRequested)
            {
                Interlocked.Increment(ref _late);
                // Counting at the actual transport seam is intentional, even
                // if HttpClient presents a token that is already canceled.
                return Task.FromCanceled<HttpResponseMessage>(caller);
            }
            if (ordinal > 3) throw new InvalidOperationException("Unexpected uncancelled fourth admission.");
            _initialHosts[ordinal - 1] = request.RequestUri!.Host;
            return _responses[ordinal - 1].Task;
        }

        public void ReleaseDuringCancellation(Task run)
        {
            CallbackSawCancelled = caller.IsCancellationRequested;
            _responses[0].TrySetResult(new(HttpStatusCode.OK) { Content = new StringContent("{\"ip\":\"8.8.8.8\"}") });
            _responses[1].TrySetResult(new(HttpStatusCode.OK) { Content = new StringContent("{\"ip\":\"2606:4700:4700::1111\"}") });
            _responses[2].TrySetResult(new(HttpStatusCode.NoContent));
            // Do not return (and allow cancellation registrations on queued
            // waits) until either the old bad seam is observed or the new run
            // has settled through the released slots. A bounded inability to
            // establish the interleaving is a failing test, not a pass.
            InterleavingReached = SpinWait.SpinUntil(
                () => LateEntries != 0 || run.IsCompleted, TimeSpan.FromSeconds(2));
        }
    }
}
