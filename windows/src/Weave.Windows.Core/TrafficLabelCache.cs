namespace Weave.Windows.Core;

/// <summary>Presentation-only cache of invariant formatted counters; never caches freshness or current-session ownership.</summary>
internal sealed class TrafficLabelCache
{
    private Counter _down, _up, _total;
    private bool _exactInitialized;
    private EngineTrafficTotals? _exactInput;
    private string? _exactText;

    internal (string Value, string Unit) Down(long? value) => Rate(ref _down, value);
    internal (string Value, string Unit) Up(long? value) => Rate(ref _up, value);
    internal (string Value, string Unit) Total(long? value)
    {
        if (!_total.Initialized || _total.Input != value)
            _total = new(true, value, value is long bytes ? RateFormat.Total(bytes) : ("—", ""));
        return _total.Text;
    }

    internal string? Exact(EngineTrafficTotals? value)
    {
        if (!_exactInitialized || _exactInput != value)
        {
            _exactText = RateFormat.ExactTotalBytes(value);
            _exactInput = value;
            _exactInitialized = true;
        }
        return _exactText;
    }

    private static (string Value, string Unit) Rate(ref Counter cache, long? value)
    {
        if (!cache.Initialized || cache.Input != value)
            cache = new(true, value, value is long bytes ? RateFormat.Parts(bytes) : ("—", ""));
        return cache.Text;
    }

    private readonly record struct Counter(bool Initialized, long? Input, (string Value, string Unit) Text);
}
