namespace Weave.Windows.Core;

/// <summary>One existing /traffic frame: one-second rates and, when fully observed, engine cumulative bytes.</summary>
public readonly record struct TrafficRateFrame(long Down, long Up, EngineTrafficTotals? Totals = null);

/// <summary>
/// Current connection's latest complete engine counter pair. Sparse rates are
/// never integrated as measured volume. Keep the last good pair only to detect a
/// reset; a missing/invalid observation is not measured zero or fresh data.
/// </summary>
internal sealed class SessionTrafficEvidence
{
    private EngineTrafficTotals? _lastGood;
    private bool _resetDetected;
    internal ConnectionEndpoint? Endpoint { get; private set; }
    internal EngineTrafficTotals? Current { get; private set; }
    // Latest observed rate pair, separate from cumulative evidence and history.
    // A failed frame is unknown; a valid zero pair is still a measured sample.
    internal (long Down, long Up)? CurrentRates { get; private set; }

    internal bool Activate(ConnectionEndpoint? endpoint)
    {
        if (ReferenceEquals(Endpoint, endpoint)) return false;
        Endpoint = endpoint;
        Current = _lastGood = null;
        CurrentRates = null;
        _resetDetected = false;
        return true;
    }

    // Suspension is not a failed frame and does not alter cumulative evidence
    // or reset detection. Only this exact endpoint can retire its latest rate.
    internal bool SuspendRates(ConnectionEndpoint endpoint)
    {
        if (Endpoint is null || !ReferenceEquals(Endpoint, endpoint)) return false;
        CurrentRates = null;
        return true;
    }

    internal bool ObserveSample(ConnectionEndpoint endpoint, ConnectionSample sample)
    {
        var validRates = sample.Ready && sample.Down >= 0 && sample.Up >= 0;
        // Observe also rejects obsolete endpoint instances before changing any evidence.
        if (!Observe(endpoint, validRates ? sample.Totals : null)) return false;
        CurrentRates = validRates ? (sample.Down, sample.Up) : null;
        return true;
    }

    internal bool Observe(ConnectionEndpoint endpoint, EngineTrafficTotals? totals)
    {
        if (Endpoint is null || !ReferenceEquals(Endpoint, endpoint)) return false;
        if (_resetDetected || totals is not { Download: >= 0, Upload: >= 0 } valid)
        {
            Current = null;
            return true;
        }

        // A decrease within the same session cannot prove cumulative bytes since
        // its start. Do not stitch counters or present a smaller session total.
        if (_lastGood is { } previous &&
            (valid.Download < previous.Download || valid.Upload < previous.Upload))
        {
            _resetDetected = true;
            Current = null;
            return true;
        }
        Current = _lastGood = valid;
        return true;
    }

    internal long? Total => Current is { } pair
        ? pair.Download > long.MaxValue - pair.Upload ? long.MaxValue : pair.Download + pair.Upload
        : null;
}
