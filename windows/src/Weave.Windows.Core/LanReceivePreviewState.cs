namespace Weave.Windows.Core;

// UI-owned, ephemeral identities only. Never retain an invitation link or
// code, infer consent from a same-valued payload, or launch network work.
internal sealed class LanReceivePreviewState
{
    internal sealed class FetchTicket { }
    internal sealed class Offer
    {
        internal Offer(IReadOnlyList<TransferSubscription> items) => Items = items;
        internal IReadOnlyList<TransferSubscription> Items { get; }
    }

    private FetchTicket? _fetch;
    internal Offer? Current { get; private set; }
    private bool _codeClearRequired;

    internal static bool CanSubmit(string link, string code) =>
        !string.IsNullOrWhiteSpace(link) && link.Length <= 2048 &&
        code.Length == 6 && code.All(c => c is >= '0' and <= '9');

    internal bool Owns(object owner) => owner is not null && (ReferenceEquals(_fetch, owner) || ReferenceEquals(Current, owner));

    internal bool Retire()
    {
        var hadOwner = _fetch is not null || Current is not null;
        _fetch = null;
        Current = null;
        return hadOwner;
    }

    // Called synchronously on the actual control's TextChanging event.
    // Defer UI mutations to TextChanged, but retire consent immediately.
    internal bool LinkChanged()
    {
        _codeClearRequired = true;
        return Retire();
    }

    internal bool CodeChanged() => Retire();

    internal bool TakeCodeClear()
    {
        var required = _codeClearRequired;
        _codeClearRequired = false;
        return required;
    }

    internal FetchTicket Begin()
    {
        if (_codeClearRequired) throw new InvalidOperationException(L.T("请填写发送设备显示的六位核对码"));
        Retire();
        return _fetch = new FetchTicket();
    }

    internal Offer? TryPublish(FetchTicket ticket, IReadOnlyList<TransferSubscription> received, CancellationToken token)
    {
        if (ticket is null || !ReferenceEquals(_fetch, ticket)) return null;
        token.ThrowIfCancellationRequested();
        var rows = received.ToArray();
        if (rows.Length is < 1 or > 64 || rows.Any(row => row is null) ||
            rows.Distinct(ReferenceEqualityComparer.Instance).Count() != rows.Length)
            throw new InvalidDataException(L.T("订阅数量无效"));
        _fetch = null;
        return Current = new Offer(Array.AsReadOnly(rows));
    }

    internal bool TrySelect(Offer offer, IEnumerable<TransferSubscription> selected, out TransferSubscription[] approved)
    {
        approved = [];
        if (offer is null || !ReferenceEquals(Current, offer)) return false;
        var rows = selected.ToArray();
        if (rows.Length == 0 || rows.Length > offer.Items.Count ||
            rows.Distinct(ReferenceEqualityComparer.Instance).Count() != rows.Length ||
            rows.Any(row => !offer.Items.Any(current => ReferenceEquals(current, row)))) return false;
        approved = rows;
        return true;
    }

    internal bool RetireOwner(object owner)
    {
        if (!Owns(owner)) return false;
        return Retire();
    }
}
