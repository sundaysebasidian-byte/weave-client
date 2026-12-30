using System.Collections.ObjectModel;

namespace Weave.Windows.Core.Tests;

public sealed class DurableRouteDeleteTests
{
    private static WindowsAppRoute Row(string process, RouteTarget target, string display = "hidden-name")
        => new() { ProcessName=process, DisplayName=display, Target=target };

    [Fact]
    public async Task ExactDeletionRecoversSelectedLegacyDuplicateWithoutDeletingFirstNameMatch()
    {
        var first=Row("same.exe",RouteTarget.Direct());
        var selected=Row("SAME.EXE",RouteTarget.Block());
        var rows=new ObservableCollection<WindowsAppRoute>{first,selected};
        int writes=0;
        var edits=new DurableRouteEdits(rows,next=>{writes++;Assert.Same(first,Assert.Single(next));return Task.CompletedTask;});
        Assert.True(await edits.RemoveExactAsync(selected));
        Assert.Equal(1,writes);Assert.Same(first,Assert.Single(rows));
        Assert.False(await edits.RemoveExactAsync(selected));Assert.Equal(1,writes);
        Assert.Same(first,Assert.Single(rows));
    }

    [Fact]
    public async Task ExactDeletionWaitingBehindReplacementCannotDeleteNewSameNameRow()
    {
        var original=Row("same.exe",RouteTarget.Direct());
        var replacement=Row("SAME.EXE",RouteTarget.Block());
        var rows=new ObservableCollection<WindowsAppRoute>{original};
        var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int writes=0;
        var edits=new DurableRouteEdits(rows,async next=>{writes++;Assert.Same(replacement,Assert.Single(next));entered.TrySetResult();await release.Task;});
        var replacing=edits.SetAsync(replacement);
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        var deleting=edits.RemoveExactAsync(original);
        Assert.False(deleting.IsCompleted);
        release.TrySetResult();
        Assert.True(await replacing);Assert.False(await deleting);
        Assert.Equal(1,writes);Assert.Same(replacement,Assert.Single(rows));
    }

    [Fact]
    public async Task ExactDeletionRefusesRepeatedSameObjectWithoutWriting()
    {
        var repeated=Row("same.exe",RouteTarget.Direct());
        var rows=new ObservableCollection<WindowsAppRoute>{repeated,repeated};
        var edits=new DurableRouteEdits(rows,_=>throw new InvalidOperationException("unexpected write"));
        Assert.False(await edits.RemoveExactAsync(repeated));
        Assert.Equal(2,rows.Count);
    }

}
