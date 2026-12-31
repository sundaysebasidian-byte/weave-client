using System.Security.Cryptography;
using System.Text.Json;

namespace Weave.Windows.Core;

// Explicitly opt-in, HTTPS only, while the desktop app is running. A due check fetches a candidate.
// It replaces the profile only if the user allowed that and nothing in use would go missing.
internal readonly record struct SubscriptionCheckOptions(int Hours, bool UnmeteredOnly, bool ApplySafe = false)
{
    internal static SubscriptionCheckOptions Off => new(0, true);
    internal static readonly int[] Choices = [0, 6, 12, 24, 72, 168];
    internal bool Enabled => Hours > 0 && IsValid;
    internal bool IsValid => Choices.Contains(Hours);
    internal TimeSpan Interval => TimeSpan.FromHours(Hours);
}

internal enum SubscriptionCheckNetwork { Unknown, Metered, Unmetered }
internal enum ScheduledCheckOutcome { Unchanged, ReviewReady, Failed, Cancelled, TooLarge, Stale }

internal sealed class SubscriptionCheckSettingsStore(string path, ISecretProtector protector)
{
    private const int MaxFileBytes = 16 * 1024;

    internal SubscriptionCheckOptions Read()
    {
        byte[] encrypted;
        try
        {
            using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read);
            if (stream.Length is <= 0 or > MaxFileBytes) throw new InvalidDataException("Invalid schedule settings length.");
            encrypted = new byte[checked((int)stream.Length)];
            stream.ReadExactly(encrypted);
            if (stream.ReadByte() != -1) throw new InvalidDataException("Schedule settings changed while reading.");
        }
        catch (FileNotFoundException) { return SubscriptionCheckOptions.Off; }
        catch (DirectoryNotFoundException) { return SubscriptionCheckOptions.Off; }

        var plaintext = protector.Unprotect(encrypted);
        try
        {
            if (plaintext.Length is <= 0 or > MaxFileBytes) throw new InvalidDataException("Invalid schedule settings.");
            using var doc = JsonDocument.Parse(plaintext);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object) throw new InvalidDataException("Invalid schedule settings.");
            var fields = root.EnumerateObject().ToArray();
            // Schema 1 promised that every change waits for a review, so it keeps that promise.
            var applySafe = false;
            if (!root.TryGetProperty("schema", out var schema) || schema.ValueKind != JsonValueKind.Number || !schema.TryGetInt32(out var version) || version is not (1 or 2) ||
                fields.Length != version + 2 || fields.Select(x => x.Name).Distinct(StringComparer.Ordinal).Count() != fields.Length ||
                !root.TryGetProperty("hours", out var hours) || hours.ValueKind != JsonValueKind.Number || !hours.TryGetInt32(out var interval) ||
                !root.TryGetProperty("unmeteredOnly", out var cost) ||
                cost.ValueKind is not (JsonValueKind.True or JsonValueKind.False))
                throw new InvalidDataException("Invalid schedule settings.");
            if (version == 2)
                applySafe = root.TryGetProperty("applySafe", out var apply) && apply.ValueKind is JsonValueKind.True or JsonValueKind.False
                    ? apply.GetBoolean() : throw new InvalidDataException("Invalid schedule settings.");
            var options = new SubscriptionCheckOptions(interval, cost.GetBoolean(), applySafe);
            return options.IsValid ? options : throw new InvalidDataException("Invalid schedule interval.");
        }
        finally { CryptographicOperations.ZeroMemory(plaintext); }
    }

    internal void Write(SubscriptionCheckOptions value)
    {
        if (!value.IsValid) throw new ArgumentOutOfRangeException(nameof(value));
        var plaintext = JsonSerializer.SerializeToUtf8Bytes(new { schema = 2, hours = value.Hours, unmeteredOnly = value.UnmeteredOnly, applySafe = value.ApplySafe });
        try
        {
            var encrypted = protector.Protect(plaintext);
            if (encrypted.Length is <= 0 or > MaxFileBytes) throw new InvalidDataException("Invalid protected schedule settings.");
            AtomicFile.WriteAllBytes(path, encrypted);
        }
        finally { CryptographicOperations.ZeroMemory(plaintext); }
    }
}

// Capture an exact current durable subject, including mutable display name.
// Holding the same Id after reimport or restore never authorizes old data.
internal sealed record ScheduleSubject(SubscriptionRecord Record, string Id, string Name, string Source,
    string Payload, string ProviderYaml, ProxyNode[] Nodes, SubscriptionOptions? Options = null)
{
    internal static ScheduleSubject Capture(SubscriptionRecord record) =>
        new(record, record.Id, record.Name, record.Source, record.Payload, record.ProviderYaml, record.Nodes.ToArray(), record.Options);

    internal TimeSpan Interval(SubscriptionCheckOptions options) => Options?.CheckHours is { } hours ? TimeSpan.FromHours(hours) : options.Interval;

    internal bool Matches(SubscriptionRecord record) => ReferenceEquals(Record, record) &&
        record.Id == Id && record.Name == Name && record.Source == Source &&
        record.Payload == Payload && record.ProviderYaml == ProviderYaml && record.Options == Options &&
        Nodes.SequenceEqual(record.Nodes, ReferenceEqualityComparer.Instance);
}

internal sealed record ScheduledCheckTicket(ScheduleSubject Subject, long Generation);
internal sealed record PreparedSubscriptionReview(ScheduledCheckTicket Ticket, ScheduleSubject Candidate, DateTimeOffset CheckedAt)
{
    internal long RetainedCharacters => (long)Candidate.Payload.Length + Candidate.ProviderYaml.Length + Candidate.Source.Length +
        Candidate.Name.Length + Candidate.Nodes.Sum(n => (long)n.Name.Length + n.RawName.Length + n.Id.Length + n.Protocol.Length);
}

// Dispatcher-owned state; the caller supplies monotonic elapsed time. No
// timers, I/O or UI in this policy. New opt-in/restart waits a full interval.
// At most one fetch and four candidates (with a strict combined memory cap).
internal sealed class ScheduledSubscriptionReviews
{
    internal const int MaxPending = 4;
    private const long MaxRetainedCharacters = 4L * 1024 * 1024;
    private sealed class Slot(ScheduleSubject subject, TimeSpan due)
    {
        internal ScheduleSubject Subject { get; } = subject;
        internal TimeSpan Due { get; set; } = due;
    }
    private readonly List<Slot> _slots = [];
    private readonly List<PreparedSubscriptionReview> _pending = [];
    private ScheduledCheckTicket? _running;
    private PreparedSubscriptionReview? _reviewing;
    private long _generation;

    internal SubscriptionCheckOptions Options { get; private set; } = SubscriptionCheckOptions.Off;
    internal int PendingCount => _pending.Count;
    internal bool Running => _running is not null || _reviewing is not null;
    internal DateTimeOffset? OldestReviewAt => _pending.Count == 0 ? null : _pending[0].CheckedAt;
    internal DateTimeOffset? LastCheckedAt { get; private set; }
    internal ScheduledCheckOutcome? LastOutcome { get; private set; }
    internal static bool NetworkAllowed(SubscriptionCheckOptions options, SubscriptionCheckNetwork network) =>
        options.Enabled && (network == SubscriptionCheckNetwork.Unmetered ||
                           !options.UnmeteredOnly && network == SubscriptionCheckNetwork.Metered);

    internal void Configure(SubscriptionCheckOptions options, IEnumerable<SubscriptionRecord> records, TimeSpan now)
    {
        ArgumentOutOfRangeException.ThrowIfNegative(now.Ticks);
        if (!options.IsValid) throw new ArgumentOutOfRangeException(nameof(options));
        _generation++;
        Options = options;
        _running = null; _reviewing = null;
        _pending.Clear(); _slots.Clear();
        LastCheckedAt = null; LastOutcome = null;
        Synchronize(records, now);
    }

    internal void Synchronize(IEnumerable<SubscriptionRecord> records, TimeSpan now)
    {
        if (!Options.Enabled) return;
        var remote = records.GroupBy(r => r.Id, StringComparer.Ordinal)
            .Where(group => !string.IsNullOrWhiteSpace(group.Key) && group.Count() == 1)
            .Select(group => group.Single()).Where(ProfileRefresh.CanRefresh).ToArray();

        _slots.RemoveAll(slot => !remote.Any(slot.Subject.Matches));
        _pending.RemoveAll(pending => !_slots.Any(slot => ReferenceEquals(slot.Subject, pending.Ticket.Subject)));
        foreach (var record in remote)
            if (!_slots.Any(slot => slot.Subject.Matches(record)))
                Add(ScheduleSubject.Capture(record));
        void Add(ScheduleSubject subject) => _slots.Add(new(subject, now + subject.Interval(Options)));
        // An in-flight reimport/rename is stale; retain its exclusive lease
        // until this exact continuation settles, but never publish its result.
    }

    internal TimeSpan Delay(TimeSpan now)
    {
        if (!Options.Enabled) return Timeout.InfiniteTimeSpan;
        if (_pending.Count >= MaxPending) return Timeout.InfiniteTimeSpan;
        if (Running) return TimeSpan.FromMinutes(5);
        var due = _slots.Where(slot => !_pending.Any(p => ReferenceEquals(p.Ticket.Subject, slot.Subject)))
            .Select(slot => slot.Due).ToArray();
        if (due.Length == 0) return Timeout.InfiniteTimeSpan;
        var earliest = due.Min();
        return earliest <= now ? TimeSpan.Zero : earliest - now;
    }

    internal ScheduledCheckTicket? TryBegin(TimeSpan now, bool idle, SubscriptionCheckNetwork network)
    {
        if (!idle || !NetworkAllowed(Options, network) || Running || _pending.Count >= MaxPending) return null;
        var slot = _slots.FirstOrDefault(x => x.Due <= now && !_pending.Any(p => ReferenceEquals(p.Ticket.Subject, x.Subject)));
        if (slot is null || !slot.Subject.Matches(slot.Subject.Record)) return null;
        return _running = new(slot.Subject, _generation);
    }

    // Exact cancellation, stale responses and invalid/oversize candidates do
    // not become committed updates. A completed/cancelled attempt advances its
    // due time only for this same record, never a same-ID replacement.
    internal bool Complete(ScheduledCheckTicket ticket, ScheduledCheckOutcome result, SubscriptionRecord? candidate,
        TimeSpan now, DateTimeOffset observedUtc)
    {
        if (!ReferenceEquals(_running, ticket) || ticket.Generation != _generation) return false;
        _running = null;
        var slot = _slots.FirstOrDefault(s => ReferenceEquals(s.Subject, ticket.Subject));
        if (slot is null || !slot.Subject.Matches(ticket.Subject.Record)) return false;
        slot.Due = now + slot.Subject.Interval(Options);
        if (result == ScheduledCheckOutcome.ReviewReady)
        {
            if (candidate is null || candidate.Source != slot.Subject.Source || candidate.Name != slot.Subject.Name)
                result = ScheduledCheckOutcome.Stale;
            else
            {
                var prepared = new PreparedSubscriptionReview(ticket, ScheduleSubject.Capture(candidate), observedUtc);
                if (_pending.Count >= MaxPending || prepared.RetainedCharacters > MaxRetainedCharacters -
                    _pending.Sum(p => p.RetainedCharacters))
                    result = ScheduledCheckOutcome.TooLarge;
                else _pending.Add(prepared);
            }
        }
        if (result is not (ScheduledCheckOutcome.Cancelled or ScheduledCheckOutcome.Stale))
        { LastCheckedAt = observedUtc; LastOutcome = result; }
        return true;
    }

    internal PreparedSubscriptionReview? TakeNextReview(IEnumerable<SubscriptionRecord> records, TimeSpan now)
    {
        Synchronize(records, now);
        if (Running) return null;
        while (_pending.Count != 0)
        {
            var head = _pending[0];
            _pending.RemoveAt(0);
            if (head.Ticket.Generation == _generation && head.Ticket.Subject.Matches(head.Ticket.Subject.Record) &&
                head.Candidate.Matches(head.Candidate.Record))
                return _reviewing = head;
        }
        return null;
    }

    /// <summary>The candidate that this very check brought back, ahead of older ones that wait for a person.</summary>
    internal PreparedSubscriptionReview? TakeFresh(ScheduledCheckTicket ticket)
    {
        if (Running || _pending.FindIndex(item => ReferenceEquals(item.Ticket, ticket)) is not (>= 0 and var index)) return null;
        _reviewing = _pending[index];
        _pending.RemoveAt(index);
        return _reviewing;
    }

    internal void KeepForReview(PreparedSubscriptionReview prepared)
    {
        if (!Owns(prepared)) return;
        _reviewing = null;
        _pending.Add(prepared);
    }

    internal void FinishReview(PreparedSubscriptionReview prepared)
    {
        if (ReferenceEquals(_reviewing, prepared)) _reviewing = null;
    }

    internal bool Owns(PreparedSubscriptionReview prepared) => ReferenceEquals(_reviewing, prepared) && Options.Enabled && prepared.Ticket.Generation == _generation &&
        _slots.Any(s => ReferenceEquals(s.Subject, prepared.Ticket.Subject)) &&
        prepared.Ticket.Subject.Matches(prepared.Ticket.Subject.Record) && prepared.Candidate.Matches(prepared.Candidate.Record);
}
