namespace Weave.Windows.Core;

internal enum ArchivePresentation
{
    Published,
    LibraryReopenRequired,
    DetailsRefreshFailed,
}

// The storage commit's result is independent of subsequent UI notification/refresh.
internal readonly record struct ArchiveImportOutcome(int CommittedAdds, ArchivePresentation Presentation)
{
    internal ArchiveImportOutcome RefreshDetails(Action refresh)
    {
        if (Presentation != ArchivePresentation.Published) return this;
        try { refresh(); return this; }
        catch (Exception) { return this with { Presentation = ArchivePresentation.DetailsRefreshFailed }; }
    }
}

// The app's selectors and collection are UI-owned. If an observer throws during
// a committed publication, even a fully mutated collection may have missed notifications.
// No in-place reload can safely certify all selectors/drafts; keep that model fail-closed.
internal sealed class ArchiveLibraryPublication
{
    internal const string ReopenMessage = "订阅列表未完整刷新。已保存的数据仍在；请退出并重新打开 Weave。重新打开前不能连接或修改订阅、分流和连接偏好，已连接的会话仍可断开。";
    private const string PendingMessage = "正在保存订阅，请稍候。";
    private const int Ready = 0, Publishing = 1, Reopen = 2;
    private int _state;
    internal bool IsUsable => Volatile.Read(ref _state) == Ready;
    internal bool RequiresReopen => Volatile.Read(ref _state) == Reopen;

    internal void RequireUsable()
    {
        var state = Volatile.Read(ref _state);
        if (state != Ready) throw Unavailable(state);
    }

    private static InvalidOperationException Unavailable(int state) =>
        new(L.T(state == Reopen ? ReopenMessage : PendingMessage));

    internal async Task<ArchiveImportOutcome> CommitAndPublishAsync<T>(
        Func<Task<IReadOnlyList<T>>> commit, Action<T> publish)
    {
        var previous = Interlocked.CompareExchange(ref _state, Publishing, Ready);
        if (previous != Ready) throw Unavailable(previous);
        IReadOnlyList<T> committed;
        try
        {
            // The vault acknowledges the exact list only after its write finishes.
            committed = await commit();
        }
        catch
        {
            // Cancellation/failure before that acknowledgement remains an error.
            Volatile.Write(ref _state, Ready);
            throw;
        }

        var count = committed.Count;
        try
        {
            foreach (var item in committed) publish(item);
        }
        catch (Exception)
        {
            // Keep the durable count, not the number of UI notifications delivered.
            // In particular, never cancel/rollback a completed vault write here.
            Volatile.Write(ref _state, Reopen);
            return new(count, ArchivePresentation.LibraryReopenRequired);
        }
        Volatile.Write(ref _state, Ready);
        return new(count, ArchivePresentation.Published);
    }
}
