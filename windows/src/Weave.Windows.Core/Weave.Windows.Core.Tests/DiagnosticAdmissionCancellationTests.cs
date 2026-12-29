using System.Collections.Concurrent;
using System.Net;

namespace Weave.Windows.Core.Tests;

public class DiagnosticAdmissionCancellationTests
{
    [Fact]
    public async Task CancellingAtSlotReleaseNeverEntersQueuedTransport()
    {
        // Keep the original guarantee for cancellation before response release:
        // all three permits were occupied; queued work must never enter HTTP
        // or publish results. Do not spin inside a cancellation registration.
        using (var caller = new CancellationTokenSource())
        using (var handler = new OrderedReleaseHandler(caller.Token))
        using (var client = new HttpClient(handler, disposeHandler: false) { Timeout = Timeout.InfiniteTimeSpan })
        {
            var progress = new Capture();
            var run = NetworkDiagnostics.RunUsingClientAsync(client, caller.Token, progress);
            AssertInitial(handler, run);
            caller.Cancel();
            handler.ReleaseAll();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run.WaitAsync(TimeSpan.FromSeconds(5)));
            Assert.True(handler.LateEntries == 0,
                $"Canceled queued request entered closed HTTP handler: {handler.LateEntries} late, {handler.Entries} total.");
            Assert.Equal(3, handler.Entries);
            Assert.Empty(progress.Results);
        }

        // Independently establish the actual race, not a probabilistic whole
        // run completion inside a blocked LIFO cancellation callback. Release
        // exactly one real held response, observe the fourth successful wait,
        // then cancel that owner before its transport guard. The first Google
        // result is deliberately allowed to publish *before* cancellation,
        // while the fourth acquired slot awaits that exact causal signal.
        using (var caller = new CancellationTokenSource())
        using (var handler = new OrderedReleaseHandler(caller.Token))
        using (var client = new HttpClient(handler, disposeHandler: false) { Timeout = Timeout.InfiniteTimeSpan })
        {
            var progress = new Capture();
            var reached = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            int acquired = 0;
            int unexpectedLaterAcquisition = 0;
            bool cancelledAtBoundary = false;
            string? actualQueuedTarget = null;
            async ValueTask BeforeCheck(string name)
            {
                var ordinal = Interlocked.Increment(ref acquired);
                if (ordinal != 4)
                {
                    // The other occupied slots can drain during Cancel while
                    // queued wait callbacks race; every later acquisition
                    // must already see cancellation, but may legitimately
                    // acquire/release the semaphore without entering HTTP.
                    if (ordinal > 4 && !caller.IsCancellationRequested)
                        Interlocked.Increment(ref unexpectedLaterAcquisition);
                    return;
                }
                actualQueuedTarget = name;
                await progress.First.Task.WaitAsync(TimeSpan.FromSeconds(5)).ConfigureAwait(false);
                caller.Cancel();
                cancelledAtBoundary = caller.IsCancellationRequested;
                reached.TrySetResult();
            }
            var run = NetworkDiagnostics.RunUsingClientAsync(client, caller.Token, progress, BeforeCheck);
            AssertInitial(handler, run);
            Assert.Equal(3, Volatile.Read(ref acquired));
            try
            {
                handler.Release(2);
                await reached.Task.WaitAsync(TimeSpan.FromSeconds(5));
            }
            finally { handler.ReleaseAll(); }
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run.WaitAsync(TimeSpan.FromSeconds(5)));
            Assert.True(cancelledAtBoundary, "Actual acquired queued owner did not observe cancellation before transport.");
            Assert.True(NetworkDiagnostics.Targets.Skip(1).Any(target => target.Name == actualQueuedTarget), "Actual acquired owner must be one of the eight queued websites.");
            Assert.True(handler.LateEntries == 0,
                $"Canceled queued request entered closed HTTP handler: {handler.LateEntries} late, {handler.Entries} total.");
            Assert.Equal(3, handler.Entries);
            Assert.True(Volatile.Read(ref acquired) is >= 4 and <= 11);
            Assert.Equal(0, Volatile.Read(ref unexpectedLaterAcquisition));
            var completedBeforeCancel = Assert.Single(progress.Results);
            Assert.Equal("Google", completedBeforeCancel.Name);
            Assert.Equal(204, completedBeforeCancel.HttpStatus);
            Assert.True(completedBeforeCancel.EndpointVerified);
        }

        // Exercise the same guard directly for each initial IP/website
        // acquisition, without depending on queued cancellation scheduling.
        foreach (var ordinal in new[] { 1, 2, 3 })
        {
            using var caller = new CancellationTokenSource();
            using var handler = new OrderedReleaseHandler(caller.Token);
            using var client = new HttpClient(handler, disposeHandler: false) { Timeout = Timeout.InfiniteTimeSpan };
            var progress = new Capture();
            int acquired = 0;
            string? cancelled = null;
            ValueTask BeforeCheck(string name)
            {
                if (Interlocked.Increment(ref acquired) == ordinal)
                {
                    cancelled = name;
                    caller.Cancel();
                }
                return ValueTask.CompletedTask;
            }
            var run = NetworkDiagnostics.RunUsingClientAsync(client, caller.Token, progress, BeforeCheck);
            handler.ReleaseAll();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run.WaitAsync(TimeSpan.FromSeconds(5)));
            Assert.True(caller.IsCancellationRequested);
            Assert.Equal(new[] { "代理出口 IPv4", "代理出口 IPv6", "Google" }[ordinal - 1], cancelled);
            Assert.Equal(ordinal, Volatile.Read(ref acquired));
            Assert.True(handler.LateEntries == 0,
                $"Canceled initial request entered closed HTTP handler: {handler.LateEntries} late.");
            Assert.Equal(ordinal - 1, handler.Entries);
            Assert.Empty(progress.Results);
        }
    }

    private static void AssertInitial(OrderedReleaseHandler handler, Task run)
    {
        Assert.Equal(3, handler.Entries);
        Assert.Equal(new[] { "api4.ipify.org", "api6.ipify.org", "www.google.com" }, handler.InitialHosts);
        Assert.False(run.IsCompleted);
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
        public TaskCompletionSource First { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public void Report(ProbeResult result)
        {
            Results.Add(result);
            First.TrySetResult();
        }
    }

    private sealed class OrderedReleaseHandler(CancellationToken caller) : HttpMessageHandler
    {
        private readonly TaskCompletionSource<HttpResponseMessage>[] _responses =
            Enumerable.Range(0, 3).Select(_ => new TaskCompletionSource<HttpResponseMessage>(TaskCreationOptions.RunContinuationsAsynchronously)).ToArray();
        private readonly string[] _initialHosts = new string[3];
        private int _entries, _late;
        public int Entries => Volatile.Read(ref _entries);
        public int LateEntries => Volatile.Read(ref _late);
        public string[] InitialHosts => _initialHosts;

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            var ordinal = Interlocked.Increment(ref _entries);
            if (caller.IsCancellationRequested)
            {
                Interlocked.Increment(ref _late);
                // Count the real closed HTTP transport seam, even if
                // HttpClient presents a token already marked canceled.
                return Task.FromCanceled<HttpResponseMessage>(caller);
            }
            if (ordinal > 3) throw new InvalidOperationException("Unexpected uncancelled fourth admission.");
            _initialHosts[ordinal - 1] = request.RequestUri!.Host;
            return _responses[ordinal - 1].Task;
        }

        public void Release(int index)
        {
            if (_initialHosts[index] is null) return;
            var response = index switch
            {
                0 => new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("{\"ip\":\"8.8.8.8\"}") },
                1 => new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("{\"ip\":\"2606:4700:4700::1111\"}") },
                2 => new HttpResponseMessage(HttpStatusCode.NoContent),
                _ => throw new ArgumentOutOfRangeException(nameof(index)),
            };
            if (!_responses[index].TrySetResult(response)) response.Dispose();
        }

        public void ReleaseAll()
        {
            for (var i = 0; i < _responses.Length; i++) Release(i);
        }
    }
}
