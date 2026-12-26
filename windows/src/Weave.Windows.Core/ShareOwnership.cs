namespace Weave.Windows.Core;

/// <summary>Dispatcher-owned publication identity. An advance revokes the previous owner before awaiting disposal.</summary>
internal sealed class ShareOwnership<T> where T : class
{
    private ulong _revision;
    internal T? Current { get; private set; }

    internal (ulong Revision, T? Retired) Advance()
    {
        _revision = unchecked(_revision + 1);
        var previous = Current;
        Current = null;
        return (_revision, previous);
    }

    internal bool IsCurrent(ulong revision) => revision == _revision;
    internal bool IsOwner(ulong revision, T owner) => IsCurrent(revision) && ReferenceEquals(Current, owner);

    internal bool TryOwn(ulong revision, T owner)
    {
        if (!IsCurrent(revision) || Current is not null) return false;
        Current = owner;
        return true;
    }

    internal bool ReleaseIfOwned(ulong revision, T owner)
    {
        if (!IsOwner(revision, owner)) return false;
        Current = null;
        return true;
    }
}