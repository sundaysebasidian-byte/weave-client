using System.Collections.ObjectModel;

namespace Weave.Windows.Core.Tests;

public sealed class RouteSaveValidationTests
{
    private static WindowsAppRoute Rule(string process, RouteTarget? target = null, string display = "") =>
        new() { ProcessName = process, DisplayName = display, Target = target ?? RouteTarget.Direct() };

    private static SubscriptionRecord Profile(string id, params string[] nodes) =>
        new()
        {
            Id = id, Name = "same display name", Source = "inline://fixture", Payload = "", ProviderYaml = "",
            Nodes = nodes.Select(n => new ProxyNode { Id = n, Name = "same display name", Protocol = "http" }).ToList(),
        };

    [Theory]
    [InlineData(".exe")]
    [InlineData("*.exe")]
    [InlineData("bad<name>.exe")]
    [InlineData("bad|name.exe")]
    [InlineData("bad?name.exe")]
    [InlineData("bad\u0001name.exe")]
    [InlineData("bad\nname.exe")]
    [InlineData("bad,name.exe")]
    [InlineData("app.dll")]
    [InlineData("")]
    public void InvalidNewProcessMatchesCompilerRejection(string process)
    {
        Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.NormalizeForSave(Rule(process), []));
        Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.Compile([Rule(process)], new Dictionary<string, SubscriptionRecord>()));
    }

    [Fact]
    public void LengthBoundaryAndPathInducedAmbiguousBasename()
    {
        var maximum = new string('a', 251) + ".exe";
        Assert.Equal(maximum, ProcessRuleCompiler.NormalizeForSave(Rule(maximum), []).ProcessName);
        Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.NormalizeForSave(Rule("a" + maximum), []));
        // Existing outer text trimming is preserved. A path-internal leading
        // blank would otherwise persist a different key than the compiler uses.
        Assert.Equal("tool.exe", ProcessRuleCompiler.NormalizeForSave(Rule(" tool.exe "), []).ProcessName);
        Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.NormalizeForSave(Rule("folder/ tool.exe"), []));
        Assert.Equal("tool.exe", ProcessRuleCompiler.NormalizeForSave(Rule("folder/tool.exe"), []).ProcessName);
        if (OperatingSystem.IsWindows())
        {
            Assert.Equal("Tool.EXE", ProcessRuleCompiler.NormalizeForSave(Rule(@"C:\Program Files\Tool.EXE"), []).ProcessName);
            Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.NormalizeForSave(Rule(@"C:\Apps\ Tool.exe"), []));
        }
    }

    [Theory]
    [InlineData("auto", "removed", null)]
    [InlineData("auto", "empty", null)]
    [InlineData("fixed", "removed", "node")]
    [InlineData("fixed", "empty", "node")]
    [InlineData("fixed", "sub", "removed")]
    [InlineData("fixed", "sub", "other-node")]
    public void MissingOrEmptyRouteTargetCannotBePrepared(string mode, string id, string? node)
    {
        var profiles = new[] { Profile("sub", "A"), Profile("empty"), Profile("other", "other-node") };
        var target = mode == "fixed" ? RouteTarget.Fixed(id, node!) :
            RouteTarget.Automatic(id);
        Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.NormalizeForSave(Rule("target.exe", target), profiles));
    }

    [Theory]
    [InlineData(0, "sub-good-auto")]
    [InlineData(1, "node-good-n1")]
    [InlineData(2, "DIRECT")]
    [InlineData(3, "REJECT")]
    public void ValidRuleUsesActualStableIdsAndExistingCompiler(int mode, string expected)
    {
        var profiles = new[] { Profile("good", "n1"), Profile("other", "n1") };
        var target = mode switch
        {
            0 => RouteTarget.Automatic("good"),
            1 => RouteTarget.Fixed("good", "n1"),
            2 => RouteTarget.Direct(),
            _ => RouteTarget.Block(),
        };
        var normalized = ProcessRuleCompiler.NormalizeForSave(Rule(" 我的 工具.EXE ", target, " 名称 "), profiles);
        Assert.Equal("我的 工具.EXE", normalized.ProcessName);
        Assert.Equal("名称", normalized.DisplayName);
        Assert.Same(target, normalized.Target);
        Assert.Equal($"PROCESS-NAME,我的 工具.EXE,{expected}",
            Assert.Single(ProcessRuleCompiler.Compile([normalized], profiles.ToDictionary(p => p.Id, StringComparer.Ordinal))));
    }

    [Fact]
    public void DirectOrBlockedRuleDoesNotReadSubscriptions()
    {
        static IEnumerable<SubscriptionRecord> Unavailable()
        {
            yield return Fail();
        }
        static SubscriptionRecord Fail() => throw new InvalidOperationException("unexpected subscription enumeration");
        Assert.Equal("tool.exe", ProcessRuleCompiler.NormalizeForSave(Rule("tool.exe"), Unavailable()).DisplayName);
        Assert.Equal("tool.exe", ProcessRuleCompiler.NormalizeForSave(Rule("tool.exe", RouteTarget.Block()), Unavailable()).ProcessName);
        Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.NormalizeForSave(Rule("tool.exe", new RouteTarget { Kind = (RouteKind)99 }), Unavailable()));
    }

    [Fact]
    public async Task ExistingUnresolvedRuleCanBeRemovedAndNewValidRuleDoesNotRewriteIt()
    {
        var legacy = Rule("legacy.exe", RouteTarget.Fixed("gone", "missing"));
        var rows = new ObservableCollection<WindowsAppRoute> { legacy };
        List<WindowsAppRoute[]> writes = [];
        var edits = new DurableRouteEdits(rows, next => { writes.Add(next.ToArray()); return Task.CompletedTask; });
        var newRule = ProcessRuleCompiler.NormalizeForSave(Rule("fresh.exe"), []);
        Assert.True(await edits.SetAsync(newRule));
        Assert.Same(legacy, rows[0]);
        Assert.Same(legacy, writes[0][0]);
        Assert.True(await edits.RemoveAsync("legacy.exe"));
        Assert.Same(newRule, Assert.Single(rows));
        Assert.Equal(2, writes.Count);
    }

    [Fact]
    public async Task InvalidReplacementDoesNotChangeExistingRule()
    {
        var previous = Rule("current.exe", RouteTarget.Direct());
        var rows = new ObservableCollection<WindowsAppRoute> { previous };
        List<WindowsAppRoute[]> writes = [];
        var edits = new DurableRouteEdits(rows, next => { writes.Add(next.ToArray()); return Task.CompletedTask; });
        // The save entrypoint performs this preflight before DurableRouteEdits.
        await Assert.ThrowsAsync<InvalidDataException>(async () =>
            await edits.SetAsync(ProcessRuleCompiler.NormalizeForSave(Rule("CURRENT.exe", RouteTarget.Fixed("missing", "n")), [])));
        Assert.Empty(writes); Assert.Same(previous, Assert.Single(rows));
    }
}
