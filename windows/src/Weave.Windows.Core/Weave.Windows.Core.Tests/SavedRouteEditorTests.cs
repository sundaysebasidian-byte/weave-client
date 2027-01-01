using System.Collections.ObjectModel;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class SavedRouteEditorTests
{
    private static ProxyNode Node(string id, string label = "Same node") => new() { Id = id, Name = label, Protocol = "http" };
    private static SubscriptionRecord Profile(string id, string label, params ProxyNode[] nodes) =>
        new() { Id = id, Name = label, Source = "inline://fixture", Payload = "", ProviderYaml = "", Nodes = nodes.ToList() };
    private static WindowsAppRoute Rule(string name, RouteTarget target) =>
        new() { ProcessName = name, DisplayName = "Original display name", Target = target };

    [Fact]
    public void SwitchingServiceProfileCannotPreselectAnotherProvidersNodeWithTheSameId()
    {
        var first = Profile("a", "Same", Node("n"));
        var other = Profile("b", "Same", Node("n"));
        var target = RouteTarget.Fixed(first.Id, "n");
        Assert.Same(first.Nodes[0], SavedRouteEditor.InitialFixedNode(target, first));
        Assert.Null(SavedRouteEditor.InitialFixedNode(target, other));
        Assert.Null(SavedRouteEditor.InitialFixedNode(target, Profile("a", "Same", Node("n"), Node("n"))));
        Assert.Null(SavedRouteEditor.InitialFixedNode(RouteTarget.Automatic("a"), first));
        Assert.Null(SavedRouteEditor.InitialFixedNode(null, first));
    }

    [Fact]
    public void GroupMembersDisambiguateNamesAndExcludeAmbiguousIds()
    {
        var first = Profile("s1", "Same", Node("n1"), Node("n2"));
        var second = Profile("s2", "Same", Node("n1"), Node("bad"), Node("bad"));
        var duplicate = Profile("bad", "Other", Node("n3"));
        var labels = SavedRouteEditor.GroupNodeLabels([first, second, duplicate, duplicate]);
        Assert.Equal(2, labels.Length);
        Assert.False(labels[1].Nodes.IsValueCreated);
        Assert.Equal("[s1] Same / [n2] Same node", labels[0].Nodes.Value["n2"]);
        Assert.Equal("[s2] Same / Same node", labels[1].Nodes.Value["n1"]);
        Assert.Single(labels[1].Nodes.Value);
    }

    [Fact]
    public void CandidateSearchSkipsChosenPairsAndStopsBeforeTheNextProvider()
    {
        var labels = SavedRouteEditor.GroupNodeLabels([
            Profile("a", "A", Enumerable.Range(0, 302).Select(i => Node(i.ToString(), $"Node {i}")).ToArray()),
            Profile("b", "B", Node("0", "Node 0"), Node("bad"), Node("bad"))]);
        var excluded = new[] { NamedExitMember.Node("a", "0") };
        var first = SavedRouteEditor.GroupNodeCandidates(labels, excluded, "").Take(301).ToArray();
        Assert.Equal(301, first.Length);
        Assert.Equal(NamedExitMember.Node("a", "1"), first[0].Member);
        Assert.False(labels[1].Nodes.IsValueCreated);
        var match = Assert.Single(SavedRouteEditor.GroupNodeCandidates(labels, excluded, "nODE 0"));
        Assert.Equal(NamedExitMember.Node("b", "0"), match.Member);
        Assert.Empty(SavedRouteEditor.GroupNodeCandidates(labels, excluded, "missing"));
    }

    [Fact]
    public void AutomaticRulesRejectChangedProvidersAfterDownload()
    {
        var a = Profile("a", "A", Node("n"));
        var replacement = Profile("a", "A", Node("n"));
        var b = Profile("b", "B", Node("other"));
        var all = Profile(RouteTarget.AllSubscriptions, "All");
        var choices = SavedRouteEditor.SubscriptionChoices([a]);
        Assert.True(SavedRouteEditor.IsCurrentAutomaticChoice(all, choices, [a]));
        Assert.True(SavedRouteEditor.IsCurrentAutomaticChoice(a, choices, [a, b]));
        Assert.False(SavedRouteEditor.IsCurrentAutomaticChoice(a, choices, [replacement]));
        Assert.False(SavedRouteEditor.IsCurrentAutomaticChoice(all, choices, [replacement]));
        Assert.False(SavedRouteEditor.IsCurrentAutomaticChoice(all, choices, [a, b]));
        Assert.False(SavedRouteEditor.IsCurrentAutomaticChoice(all, choices, []));
    }

    [Fact]
    public void GroupMembersRemainDistinctWhenNamesContainTheSeparator()
    {
        var labels = SavedRouteEditor.GroupNodeLabels([
            Profile("a", "A / B", Node("n", "C")), Profile("b", "A", Node("n", "B / C"))]);
        Assert.Equal(2, labels.SelectMany(p => p.Nodes.Value.Values).Distinct(StringComparer.OrdinalIgnoreCase).Count());
    }

    [Fact]
    public void InitialFixedSelectionUsesStableIdsNotIdenticalLabelsOrFirstItems()
    {
        var wrong = Profile("s1", "Same", Node("n1"), Node("n2"));
        var right = Profile("s2", "Same", Node("n1"), Node("n2"));
        var rule = Rule("browser.exe", RouteTarget.Fixed("s2", "n2"));
        var initial = SavedRouteEditor.Initial(rule, [wrong, right]);
        Assert.Equal(1, initial.Mode); Assert.Same(right, initial.Subscription); Assert.Same(right.Nodes[1], initial.Node);
        Assert.Equal(new[] { "[s1] Same", "[s2] Same" }, SavedRouteEditor.SubscriptionChoices([wrong, right]).Select(c => c.Label));
        Assert.Equal(new[] { "[n1] Same node", "[n2] Same node" }, SavedRouteEditor.NodeChoices(right.Nodes).Select(c => c.Label));
        Assert.NotSame(wrong.Nodes[1], initial.Node);
    }

    [Theory]
    [InlineData(0, true)]
    [InlineData(1, false)]
    public void AutomaticHasNoNodeAndFixedRequiresItsOwnStableNode(int mode, bool auto)
    {
        var subscription = Profile("s", "Sub", Node("n"));
        var selected = auto ? RouteTarget.Automatic("s") : RouteTarget.Fixed("s", "n");
        var initial = SavedRouteEditor.Initial(Rule("tool.exe", selected), [subscription]);
        Assert.Equal(mode, initial.Mode); Assert.Same(subscription, initial.Subscription);
        if (auto) Assert.Null(initial.Node); else Assert.Same(subscription.Nodes[0], initial.Node);
    }

    [Theory]
    [InlineData("removed-sub", "n", false, false)]
    [InlineData("s", "removed-node", true, false)]
    [InlineData("s", "other-node", true, false)]
    [InlineData("s", "n", true, true)]
    public void UnresolvedFixedNeverFallsBack(string sub, string node, bool profilePresent, bool nodePresent)
    {
        var a = Profile("s", "Same", Node("n"));
        var b = Profile("other", "Same", Node("other-node"));
        var initial = SavedRouteEditor.Initial(Rule("app.exe", RouteTarget.Fixed(sub, node)), [a,b]);
        Assert.Equal(1, initial.Mode);
        Assert.Equal(profilePresent, initial.Subscription is not null);
        Assert.Equal(nodePresent, initial.Node is not null);
        if (profilePresent) Assert.Same(a, initial.Subscription);
        if (nodePresent) Assert.Same(a.Nodes[0], initial.Node);
        if (!nodePresent) Assert.False(SavedRouteEditor.TryTarget(initial.Mode, initial.Subscription, initial.Node, [a,b], out _));
    }

    [Fact]
    public void DuplicateStableIdsAreNeverOfferedOrResolved()
    {
        var a = Profile("same-id", "First", Node("one"));
        var b = Profile("same-id", "Second", Node("one"));
        var valid = Profile("unique", "Third", Node("duplicate"), Node("duplicate"), Node("one"));
        var choices = SavedRouteEditor.SubscriptionChoices([a,b,valid]);
        Assert.Same(valid, Assert.Single(choices).Value);
        Assert.Same(valid.Nodes[2], Assert.Single(SavedRouteEditor.NodeChoices(valid.Nodes)).Value);
        Assert.Null(SavedRouteEditor.Initial(Rule("app.exe", RouteTarget.Automatic("same-id")), [a,b]).Subscription);
        Assert.Null(SavedRouteEditor.Initial(Rule("app.exe", RouteTarget.Fixed("unique","duplicate")), [valid]).Node);
        Assert.False(SavedRouteEditor.TryTarget(0, a, null, [a,b], out _));
        Assert.False(SavedRouteEditor.TryTarget(1, valid, valid.Nodes[0], [valid], out _));
    }

    [Fact]
    public void DisplayCollisionWithDecoratedNameStillProducesUniqueCompleteIds()
    {
        var records = new[] { Profile("s1", "Same"), Profile("s2", "same"), Profile("s3", "[s1] Same"), Profile("s4", "") };
        var choices = SavedRouteEditor.SubscriptionChoices(records);
        Assert.Equal(records, choices.Select(c => c.Value));
        Assert.Equal(4, choices.Select(c => c.Label).Distinct(StringComparer.OrdinalIgnoreCase).Count());
        foreach(var choice in choices) Assert.Contains($"[{choice.Value.Id}]", choice.Label);
    }

    [Fact]
    public void StaleSubscriptionOrNodeObjectsCannotBecomeAReplacementEvenIfIdsStillMatch()
    {
        var old = Profile("s", "Original", Node("n"));
        var refreshed = Profile("s", "Refreshed", Node("n"));
        Assert.False(SavedRouteEditor.TryTarget(0, old, null, [refreshed], out _));
        Assert.False(SavedRouteEditor.TryTarget(1, refreshed, old.Nodes[0], [refreshed], out _));
        Assert.True(SavedRouteEditor.TryTarget(1, refreshed, refreshed.Nodes[0], [refreshed], out var current));
        Assert.Equal("s", current!.SubscriptionId); Assert.Equal("n", current.NodeId);
    }

    [Fact]
    public void EmptySelectedProfileMissingNodeAndWrongProfileNodeCannotBeSaved()
    {
        var empty = Profile("empty", "Empty");
        var one = Profile("one", "One", Node("n1"));
        var other = Profile("other", "Other", Node("n1"));
        Assert.False(SavedRouteEditor.TryTarget(0, empty, null, [empty,one], out _));
        Assert.False(SavedRouteEditor.TryTarget(1, one, null, [one], out _));
        Assert.False(SavedRouteEditor.TryTarget(1, one, other.Nodes[0], [one,other], out _));
        Assert.False(SavedRouteEditor.TryTarget(-1, one, one.Nodes[0], [one], out _));
    }

    [Theory]
    [InlineData(2, RouteKind.Direct)]
    [InlineData(3, RouteKind.Block)]
    public void NonProxyEditDoesNotReadSubscriptions(int mode, RouteKind expected)
    {
        static IEnumerable<SubscriptionRecord> Unavailable() { yield return Fail(); }
        static SubscriptionRecord Fail() => throw new InvalidOperationException("unnecessary enumeration");
        var rule=Rule("app.exe",RouteTarget.Fixed("old","missing"));
        Assert.True(SavedRouteEditor.TryReplacement(rule,[rule],mode,null,null,Unavailable(),out var replacement));
        Assert.Equal(expected,replacement!.Target.Kind);
        Assert.Null(replacement.Target.SubscriptionId);
        Assert.Null(replacement.Target.NodeId);
        Assert.Equal(expected, SavedRouteEditor.TryTarget(mode, null, null, Unavailable(), out var created) ? created!.Kind : (RouteKind)99);
        Assert.Equal(2, SavedRouteEditor.Initial(Rule("app.exe",RouteTarget.Direct()),Unavailable()).Mode);
        Assert.Equal(3, SavedRouteEditor.Initial(Rule("app.exe",RouteTarget.Block()),Unavailable()).Mode);
    }

    [Fact]
    public void OpeningAndChoosingKeepsOriginalProcessDisplayAndTargetUntilReplacement()
    {
        var original = Rule("A Tool.EXE", RouteTarget.Fixed("removed", "missing"));
        var profile = Profile("new", "New", Node("node"));
        var initial = SavedRouteEditor.Initial(original, [profile]);
        Assert.Null(initial.Subscription); Assert.Null(initial.Node);
        Assert.True(SavedRouteEditor.TryReplacement(original,[original],1,profile,profile.Nodes[0],[profile],out var replacement));
        Assert.Equal(original.ProcessName,replacement!.ProcessName); Assert.Equal(original.DisplayName,replacement.DisplayName);
        Assert.Equal("removed",original.Target.SubscriptionId); Assert.Equal("missing",original.Target.NodeId);
        Assert.Equal("new",replacement.Target.SubscriptionId); Assert.Equal("node",replacement.Target.NodeId);
    }

    [Fact]
    public void UnknownAndRenamedOriginalRuleCannotCommitEvenIfSameProcessKeyExists()
    {
        var original = Rule("Tool.EXE", RouteTarget.Direct());
        var replaced = Rule("tool.exe", RouteTarget.Direct());
        Assert.False(SavedRouteEditor.IsCurrent(original,[replaced]));
        Assert.False(SavedRouteEditor.IsCurrent(original,[original,replaced]));
        Assert.False(SavedRouteEditor.TryReplacement(original,[replaced],3,null,null,[],out _));
        Assert.False(SavedRouteEditor.TryReplacement(original,[],3,null,null,[],out _));
        Assert.True(SavedRouteEditor.IsCurrent(original,[original]));
    }

    [Theory]
    [InlineData(".exe")]
    [InlineData(" bad.exe")]
    [InlineData("a,b.exe")]
    [InlineData("bad<name>.exe")]
    public void InvalidSavedProcessIsNotSilentlyRenamedByEdit(string process)
    {
        var rule=Rule(process,RouteTarget.Direct());
        Assert.False(SavedRouteEditor.HasEditableName(rule));
        Assert.False(SavedRouteEditor.TryReplacement(rule,[rule],3,null,null,[],out _));
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(3)]
    public void SameTargetIsNoOp(int mode)
    {
        var p=Profile("s","P",Node("n"));
        var target=mode switch { 0=>RouteTarget.Automatic("s"),1=>RouteTarget.Fixed("s","n"),2=>RouteTarget.Direct(),_=>RouteTarget.Block() };
        var original=Rule("app.exe",target);
        Assert.True(SavedRouteEditor.TryTarget(mode,p,p.Nodes[0],[p],out var actual));
        Assert.True(SavedRouteEditor.SameTarget(target,actual!));
        Assert.False(SavedRouteEditor.TryReplacement(original,[original],mode,p,p.Nodes[0],[p],out _));
    }

    [Fact]
    public async Task ExplicitReplacementUsesExistingDurableWriterAndKeepsOtherRules()
    {
        var original=Rule("app.exe",RouteTarget.Direct());
        var unrelated=Rule("other.exe",RouteTarget.Block());
        var rows=new ObservableCollection<WindowsAppRoute>{original,unrelated};
        int writes=0, changes=0; bool fail=true;
        rows.CollectionChanged+=(_,_)=>changes++;
        var edits=new DurableRouteEdits(rows,snapshot=>{
            writes++;Assert.Same(original,rows[0]);Assert.Same(unrelated,snapshot[1]);
            return fail ? Task.FromException(new IOException("fixture storage")) : Task.CompletedTask;
        });
        Assert.True(SavedRouteEditor.TryReplacement(original,rows,3,null,null,[],out var replacement));
        Assert.Equal(0,writes);
        await Assert.ThrowsAsync<IOException>(()=>edits.SetAsync(replacement!));
        Assert.Equal(0,changes);Assert.Same(original,rows[0]);
        fail=false;Assert.True(await edits.SetAsync(replacement!));
        Assert.Equal(2,writes);Assert.Equal(1,changes);Assert.Same(replacement,rows[0]);Assert.Same(unrelated,rows[1]);
        Assert.False(SavedRouteEditor.TryReplacement(original,rows,2,null,null,[],out _));
    }

    [Fact]
    public void EditAccessibilityLabelIsLocalizedNotSerializedAndRefreshesWithDelete()
    {
        var route=Rule("应用.exe",RouteTarget.Direct());
        var notices=new List<string?>();
        route.PropertyChanged+=(_,e)=>notices.Add(e.PropertyName);
        route.RefreshLanguage();
        Assert.Contains(nameof(WindowsAppRoute.EditLabel),notices);
        Assert.Contains(nameof(WindowsAppRoute.DeleteLabel),notices);
        Assert.Equal("Edit route for 应用.exe",L.Format($"编辑 {route.ProcessName} 的分流规则","en"));
        Assert.Equal("编辑 应用.exe 的分流规则",L.Format($"编辑 {route.ProcessName} 的分流规则","zh-CN"));
        Assert.DoesNotContain(nameof(WindowsAppRoute.EditLabel),JsonSerializer.Serialize(route));
    }
}
