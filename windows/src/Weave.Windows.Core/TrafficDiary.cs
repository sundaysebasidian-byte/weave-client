using System.Globalization;
using System.Text.Json;

namespace Weave.Windows.Core;

/// <summary>Bytes per local day, from the counters of each session. No addresses, apps or nodes.</summary>
internal sealed class TrafficDiary
{
    internal readonly record struct Amount(long Down, long Up)
    {
        internal long Total => Down + Up;
    }

    internal const int MaxDays = 366;
    private readonly SortedDictionary<DateOnly, Amount> _days = [];
    private object? _session;
    private EngineTrafficTotals _seen = new(0, 0);

    internal bool IsEmpty => _days.Count == 0;
    internal IEnumerable<KeyValuePair<DateOnly, Amount>> NewestFirst => _days.Reverse();

    internal Amount Since(DateOnly first)
    {
        var days = _days.Where(day => day.Key >= first).Select(day => day.Value).ToArray();
        return new(days.Sum(day => day.Down), days.Sum(day => day.Up));
    }

    /// <summary>True when something was added.</summary>
    internal bool Observe(object session, EngineTrafficTotals totals, DateOnly today)
    {
        // A new core counts from zero. Counters that fall belong to a core that restarted by itself.
        if (!ReferenceEquals(session, _session) || totals.Download < _seen.Download || totals.Upload < _seen.Upload) _seen = new(0, 0);
        _session = session;
        var (down, up) = (totals.Download - _seen.Download, totals.Upload - _seen.Upload);
        _seen = totals;
        if (down <= 0 && up <= 0) return false;
        var day = _days.GetValueOrDefault(today);
        _days[today] = new(day.Down + down, day.Up + up);
        while (_days.Count > MaxDays) _days.Remove(_days.First().Key);
        return true;
    }

    internal void Clear() => _days.Clear();

    internal byte[] Write() => JsonSerializer.SerializeToUtf8Bytes(_days.ToDictionary(day => day.Key.ToString("O", CultureInfo.InvariantCulture), day => new[] { day.Value.Down, day.Value.Up }));

    /// <summary>A file that cannot be read leaves the diary empty: the figures are a convenience.</summary>
    internal void Read(byte[] file)
    {
        _days.Clear();
        try
        {
            foreach (var (day, value) in JsonSerializer.Deserialize<Dictionary<string, long[]>>(file) ?? [])
                if (DateOnly.TryParseExact(day, "O", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date) && value is [>= 0 and var down, >= 0 and var up])
                    _days[date] = new(down, up);
        }
        catch (JsonException) { }
    }
}
