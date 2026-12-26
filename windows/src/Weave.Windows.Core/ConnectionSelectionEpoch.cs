namespace Weave.Windows.Core;

// Dispatcher-owned identity of a selection context. A view excursion or edited
// query invalidates old refresh bookmarks even if the final view/query matches.
internal sealed class ConnectionSelectionEpoch
{
    private ulong _revision;
    internal readonly record struct Bookmark(ulong Revision, Guid? Id);
    internal Bookmark Capture(Guid? id) => new(_revision, id);
    internal void Invalidate() => _revision = unchecked(_revision + 1);
    internal Guid? Resolve(Bookmark? bookmark) => bookmark is { } saved && saved.Revision == _revision ? saved.Id : null;
}
