using System.Collections.ObjectModel;
using System.Collections.Specialized;

namespace Weave.Windows.Core.Tests;

public sealed class DurableRouteEditsTests
{
    static WindowsAppRoute Rule(string name, bool block = false) => new()
    { ProcessName = name, DisplayName = name, Target = block ? RouteTarget.Block() : RouteTarget.Direct() };

    [Theory]
    [InlineData("add")]
    [InlineData("replace")]
    [InlineData("delete")]
    public async Task AFailedSnapshotIsNeverPublishedAndRetryWorks(string operation)
    {
        var original = Rule("first.exe"); var other = Rule("other.exe"); var changed = Rule("FIRST.exe", true);
        var rows = new ObservableCollection<WindowsAppRoute> { original, other };
        var writes = new List<WindowsAppRoute[]>(); int changes = 0;
        rows.CollectionChanged += (_, _) => changes++;
        var edits = new DurableRouteEdits(rows, candidate =>
        {
            writes.Add(candidate.ToArray());
            Assert.Equal(new[] { original, other }, rows.ToArray());
            return writes.Count == 1 ? Task.FromException(new IOException("fixture")) : Task.CompletedTask;
        });
        Task<bool> Action() => operation switch
        { "add" => edits.SetAsync(Rule("new.exe")), "replace" => edits.SetAsync(changed), _ => edits.RemoveAsync("fIrSt.exe") };
        await Assert.ThrowsAsync<IOException>(Action);
        Assert.Equal(0, changes);
        Assert.Equal(new[] { original, other }, rows.ToArray());
        Assert.True(await Action());
        Assert.Equal(1, changes);
        Assert.Equal(writes[1], rows.ToArray());
        Assert.Equal(operation == "add" ? 3 : operation == "replace" ? 2 : 1, rows.Count);
        Assert.Contains(other, rows);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task QueuedChangesStartFromCommittedStateAndDrainWaits(bool failFirst)
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var original = Rule("keep.exe");
        var rows = new ObservableCollection<WindowsAppRoute> { original }; var seen = new List<string[]>();
        var events = new List<NotifyCollectionChangedAction>();
        rows.CollectionChanged += (_, e) => events.Add(e.Action);
        var edits = new DurableRouteEdits(rows, async candidate =>
        {
            seen.Add(candidate.Select(x => x.ProcessName).ToArray());
            if (seen.Count != 1) return;
            entered.SetResult(); await release.Task;
            if (failFirst) throw new IOException("fixture");
        });
        var first = edits.SetAsync(Rule("one.exe"));
        await entered.Task;
        var second = edits.SetAsync(Rule("two.exe"));
        var drained = edits.DrainAsync();
        Assert.Single(seen); Assert.Single(rows); Assert.False(second.IsCompleted); Assert.False(drained.IsCompleted);
        release.SetResult();
        if (failFirst) await Assert.ThrowsAsync<IOException>(() => first);
        else Assert.True(await first);
        Assert.True(await second); await drained;
        var expected = failFirst ? new[] { "keep.exe", "two.exe" } : new[] { "keep.exe", "one.exe", "two.exe" };
        Assert.Equal(expected, seen[1]); Assert.Equal(expected, rows.Select(x => x.ProcessName));
        Assert.All(events, x => Assert.Equal(NotifyCollectionChangedAction.Add, x));
        Assert.Equal(failFirst ? 1 : 2, events.Count);
    }

    [Fact] public async Task MissingDeleteDoesNotWriteOrPublish()
    {
        var rows = new ObservableCollection<WindowsAppRoute> { Rule("keep.exe") };
        var edits = new DurableRouteEdits(rows, _ => throw new InvalidOperationException("unexpected write"));
        Assert.False(await edits.RemoveAsync("missing.exe")); Assert.Single(rows);
    }
}
