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

    [Theory]
    [InlineData("prior-replaced", 1)]
    [InlineData("prior-deleted", 1)]
    [InlineData("prior-unrelated", 1)]
    [InlineData("prior-failed", 1)]
    [InlineData("profile-replaced", 1)]
    [InlineData("profile-removed", 1)]
    [InlineData("profile-duplicate", 0)]
    [InlineData("node-replaced", 1)]
    [InlineData("node-removed", 1)]
    [InlineData("readiness-lost", 1)]
    [InlineData("direct-no-profile", 2)]
    [InlineData("block-no-profile", 3)]
    public async Task ReviewedEditRevalidatesExactCommittedRuleAndTargetAtGate(string change, int mode)
    {
        var original = Rule("target.exe", mode == 2);
        var other = Rule("other.exe"); var rows = new ObservableCollection<WindowsAppRoute> { original, other };
        ProxyNode Node() => new() { Id = "node", Name = "test", Protocol = "socks5" };
        SubscriptionRecord Subscription() => new() { Id = "sub", Name = "test", Source = "", Payload = "", ProviderYaml = "", Nodes = [Node()] };
        var profile = Subscription(); var node = profile.Nodes[0];
        var profiles = new List<SubscriptionRecord> { profile };
        if (mode is 2 or 3) profiles.Clear();
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var writes = new List<WindowsAppRoute[]>();
        var events = new List<NotifyCollectionChangedAction>();
        rows.CollectionChanged += (_, args) => events.Add(args.Action);
        var ready = true;
        var edits = new DurableRouteEdits(rows, async next =>
        {
            writes.Add(next.ToArray());
            if (writes.Count != 1) return;
            entered.SetResult();
            await release.Task;
            if (change == "prior-failed") throw new IOException("fixture");
        }, () => { if (!ready) throw new InvalidOperationException("fixture unavailable"); });
        var first = change switch
        {
            "prior-replaced" => edits.SetAsync(Rule("TARGET.exe", true)),
            "prior-deleted" => edits.RemoveAsync("TARGET.exe"),
            "prior-failed" => edits.SetAsync(Rule("TARGET.exe", true)),
            _ => edits.SetAsync(Rule("unrelated.exe"))
        };
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.True(SavedRouteEditor.TryReplacement(original, rows, mode, profile, node, profiles, out var consented));
        Assert.NotNull(consented);
        var reviewed = edits.ReplaceExactAsync(original, current =>
            SavedRouteEditor.TryReplacement(original, current, mode, profile, node, profiles, out var candidate)
                ? ProcessRuleCompiler.NormalizeForSave(candidate, profiles) : null);
        Assert.False(reviewed.IsCompleted);
        Assert.Single(writes);
        switch (change)
        {
            case "profile-replaced": profiles[0] = Subscription(); break;
            case "profile-removed": profiles.Clear(); break;
            case "profile-duplicate": profiles.Add(Subscription()); break;
            case "node-replaced": profile.Nodes[0] = Node(); break;
            case "node-removed": profile.Nodes.Clear(); break;
            case "readiness-lost": ready = false; break;
        }
        release.SetResult();
        if (change == "prior-failed") await Assert.ThrowsAsync<IOException>(() => first);
        else Assert.True(await first);
        if (change == "readiness-lost")
            await Assert.ThrowsAsync<InvalidOperationException>(() => reviewed);
        else if (change is "prior-unrelated" or "prior-failed" or "direct-no-profile" or "block-no-profile")
        {
            Assert.True(await reviewed);
            Assert.Equal(2, writes.Count);
            Assert.Equal(consented!.Target.Kind, rows[0].Target.Kind);
            Assert.Equal(consented.Target.SubscriptionId, rows[0].Target.SubscriptionId);
            Assert.Equal(consented.Target.NodeId, rows[0].Target.NodeId);
            Assert.Equal(original.ProcessName, rows[0].ProcessName);
            Assert.Same(other, rows[1]);
            return;
        }
        else Assert.False(await reviewed);
        Assert.Single(writes);
        Assert.Single(events);
        if (change == "prior-replaced") Assert.Equal(RouteKind.Block, rows[0].Target.Kind);
        else if (change == "prior-deleted") Assert.DoesNotContain(rows, item => string.Equals(item.ProcessName, original.ProcessName, StringComparison.OrdinalIgnoreCase));
        else Assert.Same(original, rows[0]);
    }

    [Theory]
    [InlineData("duplicate-name")]
    [InlineData("missing-reference")]
    [InlineData("changed-name")]
    [InlineData("no-replacement")]
    public async Task ExactReviewedEditRejectsInvalidWriterInput(string problem)
    {
        var original = Rule("target.exe");
        var rows = new ObservableCollection<WindowsAppRoute> { original };
        if (problem == "duplicate-name") rows.Add(Rule("TARGET.EXE"));
        if (problem == "missing-reference") rows[0] = Rule("target.exe");
        var prior = rows.ToArray();
        var edits = new DurableRouteEdits(rows, _ => throw new InvalidOperationException("unexpected write"));
        Assert.False(await edits.ReplaceExactAsync(original, _ => problem switch
        { "no-replacement" => null, "changed-name" => Rule("other.exe", true), _ => Rule("target.exe", true) }));
        Assert.Equal(prior, rows.ToArray());
    }
}
