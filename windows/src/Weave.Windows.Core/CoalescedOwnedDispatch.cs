namespace Weave.Windows.Core;

/// <summary>Coalesce only pending UI dispatch for the exact captured owner.
/// Distinct owners are never merged or substituted. Publication and Close
/// execute on one UI dispatcher; Request is worker-safe.</summary>
internal sealed class CoalescedOwnedDispatch<T> where T : class
{
    private sealed class Ticket(T owner) { internal T? Owner = owner; }
    private readonly object _gate = new();
    private readonly Dictionary<T, Ticket> _pending = new(ReferenceEqualityComparer.Instance);
    private Func<Action, bool>? _enqueue;
    private Action<T>? _publish;

    internal CoalescedOwnedDispatch(Func<Action,bool> enqueue, Action<T> publish) =>
        (_enqueue, _publish) = (enqueue, publish);

    internal void Request(T owner)
    {
        lock (_gate)
        {
            if (_enqueue is null || _pending.ContainsKey(owner)) return;
            AdmitLocked(owner);
        }
    }

    private void AdmitLocked(T owner)
    {
        var ticket = new Ticket(owner);
        _pending.Add(owner, ticket);
        bool accepted = false;
        try { accepted = _enqueue!(() => Drain(ticket)); }
        finally
        {
            if (!accepted) RetireLocked(ticket); // queue failure cannot poison the owner
        }
    }

    private T? RetireLocked(Ticket ticket)
    {
        if (ticket.Owner is not { } owner || !_pending.TryGetValue(owner, out var current) ||
            !ReferenceEquals(ticket, current)) return null;
        _pending.Remove(owner);
        ticket.Owner = null; // queued callback cannot retain a retired endpoint
        return owner;
    }

    private void Drain(Ticket ticket)
    {
        T? owner; Action<T>? publish;
        lock (_gate)
        {
            owner = RetireLocked(ticket);
            publish = _publish;
        }
        // Never run the real UI/model callback under the admission lock.
        // An event during publication is independently queued with its owner.
        if (owner is not null) publish?.Invoke(owner);
    }

    internal void Close()
    {
        lock (_gate)
        {
            foreach (var ticket in _pending.Values) ticket.Owner = null;
            _pending.Clear();
            _enqueue = null;
            _publish = null;
        }
    }
}
