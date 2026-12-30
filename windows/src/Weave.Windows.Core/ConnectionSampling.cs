namespace Weave.Windows.Core;

public sealed record ConnectionSample(bool Ready, long Down, long Up, EngineTrafficTotals? Totals = null);

/// <summary>Await RunAsync for errors/shutdown. Events run on a worker; marshal UI updates explicitly.</summary>
public sealed class ConnectionSampling
{
    private readonly Func<CancellationToken, Task<bool>> _checkReady;
    private readonly Func<CancellationToken, Task<TrafficRateFrame>> _readTraffic;
    private int _running;

    public ConnectionSampling(Func<CancellationToken, Task<bool>> checkReady,
        Func<CancellationToken, Task<(long Down, long Up)>> readTraffic)
        : this(checkReady, async token =>
        {
            var rate = await readTraffic(token).ConfigureAwait(false);
            return new TrafficRateFrame(rate.Down, rate.Up);
        }) { }

    private ConnectionSampling(Func<CancellationToken, Task<bool>> checkReady,
        Func<CancellationToken, Task<TrafficRateFrame>> readTraffic)
        => (_checkReady, _readTraffic) = (checkReady, readTraffic);

    public static ConnectionSampling WithTrafficFrames(Func<CancellationToken, Task<bool>> checkReady,
        Func<CancellationToken, Task<TrafficRateFrame>> readTraffic) => new(checkReady, readTraffic);
    public event EventHandler<ConnectionSample>? Updated;

    public async Task RunAsync(CancellationToken token, TimeSpan? interval = null)
    {
        var period = interval ?? TimeSpan.FromSeconds(2);
        if (period < TimeSpan.FromMilliseconds(100)) throw new ArgumentOutOfRangeException(nameof(interval));
        if (Interlocked.Exchange(ref _running, 1) != 0) throw new InvalidOperationException("Sampling is already running.");
        try
        {
            await Task.Run(async () =>
            {
                while (true)
                {
                    token.ThrowIfCancellationRequested();
                    var ready = await _checkReady(token).ConfigureAwait(false);
                    var traffic = ready ? await _readTraffic(token).ConfigureAwait(false) : default;
                    token.ThrowIfCancellationRequested();
                    Updated?.Invoke(this, new(ready, traffic.Down, traffic.Up, traffic.Totals));
                    await Task.Delay(period, token).ConfigureAwait(false);
                }
            }, token).ConfigureAwait(false);
        }
        finally { Volatile.Write(ref _running, 0); }
    }

    /// <summary>
    /// Probes every node, a few at a time. <paramref name="report"/> fires on a worker thread as each node finishes,
    /// so the UI can fill rows in live instead of waiting for the whole batch.
    /// </summary>
    public static async Task<IReadOnlyDictionary<string, int?>> ProbeNodesAsync(
        IEnumerable<string> nodeNames, Func<string, CancellationToken, Task<int?>> probe,
        CancellationToken token, int maxConcurrency = 3, Action<string, int?>? report = null)
    {
        if (maxConcurrency is < 1 or > 16) throw new ArgumentOutOfRangeException(nameof(maxConcurrency));
        var results = new System.Collections.Concurrent.ConcurrentDictionary<string, int?>(StringComparer.Ordinal);
        await Parallel.ForEachAsync(nodeNames.Distinct(StringComparer.Ordinal),
            new ParallelOptions { MaxDegreeOfParallelism = maxConcurrency, CancellationToken = token },
            async (name, cancellation) =>
            {
                cancellation.ThrowIfCancellationRequested();
                var delay = await probe(name, cancellation).ConfigureAwait(false);
                cancellation.ThrowIfCancellationRequested();
                results[name] = delay;
                report?.Invoke(name, delay);
            }).ConfigureAwait(false);
        return results;
    }
}
