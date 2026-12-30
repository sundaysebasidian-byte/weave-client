namespace Weave.Windows.Core.Tests;

public sealed class InitialConfigReadTests
{
    [Fact] public async Task PendingReadCannotBeUsedByMutationOrConnectionAndIsNotRepublished()
    {
        var guard = new InitialConfigRead(); var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int reads=0, publishes=0;
        async Task Load(){
            reads++; entered.SetResult(); await release.Task; publishes++;
            Assert.False(guard.IsReady);
        }
        Assert.Throws<InvalidOperationException>(guard.RequireReady);
        var first=guard.EnsureLoadedAsync(Load); await entered.Task;
        var next=guard.EnsureLoadedAsync(()=>throw new Exception("duplicate initial publish"));
        Assert.Throws<InvalidOperationException>(guard.RequireReady);
        Assert.False(next.IsCompleted); Assert.Equal(1,reads); Assert.Equal(0,publishes);
        release.SetResult(); await Task.WhenAll(first,next);
        guard.RequireReady(); Assert.Equal(1,publishes);
        await guard.EnsureLoadedAsync(()=>throw new Exception("late reload would overwrite edits"));
    }

    [Fact] public async Task FailedReadKeepsOldDataAndSuccessfulRetryAloneUnlocksWrites()
    {
        var guard=new InitialConfigRead(); var memory=new List<string>{"untouched"};
        await Assert.ThrowsAsync<IOException>(()=>guard.EnsureLoadedAsync(()=>Task.FromException(new IOException("fixture"))));
        Assert.Throws<InvalidOperationException>(guard.RequireReady); Assert.Equal(new[]{"untouched"}, memory);
        await guard.EnsureLoadedAsync(()=>{memory.Clear();memory.Add("from disk");return Task.CompletedTask;});
        guard.RequireReady(); Assert.Equal(new[]{"from disk"},memory);
    }

    [Fact] public async Task DirectWritersCannotSaveWhilePendingOrFailedAndRetryKeepsOriginalRows()
    {
        var barrier = new InitialConfigRead();
        var original = new WindowsAppRoute { ProcessName="original.exe", DisplayName="Original", Target=RouteTarget.Block() };
        var added = new WindowsAppRoute { ProcessName="new.exe", DisplayName="New", Target=RouteTarget.Direct() };
        var rows = new System.Collections.ObjectModel.ObservableCollection<WindowsAppRoute>();
        int writes = 0;
        var edits = new DurableRouteEdits(rows, _ => { writes++; return Task.CompletedTask; }, barrier.RequireReady);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var pending = barrier.EnsureLoadedAsync(async () => { await release.Task; throw new IOException("fixture"); });
        await Assert.ThrowsAsync<InvalidOperationException>(() => edits.SetAsync(added));
        await Assert.ThrowsAsync<InvalidOperationException>(() => edits.RemoveAsync("original.exe"));
        release.SetResult(); await Assert.ThrowsAsync<IOException>(() => pending);
        await Assert.ThrowsAsync<InvalidOperationException>(() => edits.SetAsync(added));
        Assert.Empty(rows); Assert.Equal(0, writes);
        await barrier.EnsureLoadedAsync(() => { rows.Add(original); return Task.CompletedTask; });
        Assert.True(await edits.SetAsync(added));
        Assert.Equal(new[] { original, added }, rows); Assert.Equal(1, writes);
    }

    [Fact] public async Task CancelledReadCannotOpenTheBarrierAndAnIndependentRetryMaySucceed()
    {
        var guard=new InitialConfigRead();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>guard.EnsureLoadedAsync(
            ()=>Task.FromCanceled(new CancellationToken(true))));
        Assert.Throws<InvalidOperationException>(guard.RequireReady);
        await guard.EnsureLoadedAsync(()=>Task.CompletedTask);guard.RequireReady();
    }
}
