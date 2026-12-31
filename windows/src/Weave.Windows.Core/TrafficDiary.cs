using System.Globalization;
using System.Text.Json;

namespace Weave.Windows.Core;

/// <summary>Bytes per local day, from the counters of each session. No addresses, apps or nodes.</summary>
internal sealed class TrafficDiary
{
    internal readonly record struct Amount(long Down, long Up)
    {
        internal long Total => Add(Down, Up);
    }

    internal const int MaxDays = 366, MaxFileBytes = 65536;
    internal static readonly int[] RetentionChoices = [7, 30, 90, MaxDays, 0];
    private readonly SortedDictionary<DateOnly, Amount> _days = [];
    internal int RetentionDays { get; private set; } = MaxDays;
    private bool _baselineNext;

    private static long Add(long a, long b) => b > long.MaxValue - a ? long.MaxValue : a + b;
    internal static bool ValidRetention(int days) => RetentionChoices.Contains(days);
    internal static int ParseRetention(string? value) => int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out var days) &&
        ValidRetention(days) ? days : MaxDays;

    // This option is explicit local policy. Day count is calendar-based for
    // shortened retention; existing default retains the last 366 daily rows.
    internal bool ConfigureRetention(int days, DateOnly today)
    {
        if (!ValidRetention(days)) throw new ArgumentOutOfRangeException(nameof(days));
        if (RetentionDays == 0 && days != 0) _baselineNext = true;
        RetentionDays = days;
        return Prune(today);
    }

    internal bool Prune(DateOnly today)
    {
        var before = _days.Count;
        if (RetentionDays == 0) _days.Clear();
        else
        {
            if (RetentionDays < MaxDays)
            {
                var cutoff = DateOnly.FromDayNumber(Math.Max(0, today.DayNumber - RetentionDays + 1));
                foreach (var day in _days.Keys.TakeWhile(day => day < cutoff).ToArray()) _days.Remove(day);
            }
            while (_days.Count > RetentionDays) _days.Remove(_days.First().Key);
        }
        return before != _days.Count;
    }
    private object? _session;
    private EngineTrafficTotals _seen = new(0, 0);

    internal bool IsEmpty => _days.Count == 0;
    internal IEnumerable<KeyValuePair<DateOnly, Amount>> NewestFirst => _days.Reverse();

    internal Amount Since(DateOnly first)
    {
        long down = 0, up = 0;
        foreach (var day in _days.Where(day => day.Key >= first))
        { down = Add(down, day.Value.Down); up = Add(up, day.Value.Up); }
        return new(down, up);
    }

    /// <summary>True when something was added.</summary>
    internal bool Observe(object session, EngineTrafficTotals totals, DateOnly today)
    {
        if (totals is not { Download: >= 0, Upload: >= 0 }) return false;
        var pruned = Prune(today);
        // First enabled observation after opting out is a baseline, not
        // historical traffic which the user explicitly chose not to record.
        if (_baselineNext || RetentionDays == 0)
        { _baselineNext = false; _session = session; _seen = totals; return pruned; }
        // A new core counts from zero. Counters that fall belong to a core that restarted by itself.
        if (!ReferenceEquals(session, _session) || totals.Download < _seen.Download || totals.Upload < _seen.Upload) _seen = new(0, 0);
        _session = session;
        var (down, up) = (totals.Download - _seen.Download, totals.Upload - _seen.Upload);
        _seen = totals;
        if (down <= 0 && up <= 0) return pruned;
        var day = _days.GetValueOrDefault(today);
        _days[today] = new(Add(day.Down, down), Add(day.Up, up));
        Prune(today);
        return true;
    }

    internal void Clear() { _days.Clear(); _baselineNext = true; }

    internal string Csv()
    {
        var lines = new List<string> { "date,download_bytes,upload_bytes" };
        foreach (var (date, amount) in NewestFirst)
            lines.Add(date.ToString("O", CultureInfo.InvariantCulture) + "," +
                amount.Down.ToString(CultureInfo.InvariantCulture) + "," + amount.Up.ToString(CultureInfo.InvariantCulture));
        return string.Join("\r\n", lines) + "\r\n";
    }

    internal byte[] Write() => JsonSerializer.SerializeToUtf8Bytes(_days.ToDictionary(day => day.Key.ToString("O", CultureInfo.InvariantCulture), day => new[] { day.Value.Down, day.Value.Up }));

    /// <summary>A file that cannot be read leaves the diary empty: the figures are a convenience.</summary>
    internal void Read(byte[] file)
    {
        _days.Clear();
        if (file.Length > MaxFileBytes) return;
        try
        {
            foreach (var (day, value) in JsonSerializer.Deserialize<Dictionary<string, long[]>>(file) ?? [])
                if (DateOnly.TryParseExact(day, "O", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date) && value is [>= 0 and var down, >= 0 and var up])
                    _days[date] = new(down, up);
            while (_days.Count > MaxDays) _days.Remove(_days.First().Key);
        }
        catch (JsonException) { }
    }
}
