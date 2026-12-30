using Weave.Windows.Core;

namespace Weave.Windows.Core.Tests;

public sealed class NodeTableOrderingTests
{
    private sealed record Row(ProxyNode Node, bool Tested, int? Last);
    private static Row R(string id, string name, int index, bool tested, int? delay) =>
        new(new ProxyNode { Id = id, RawName = id, Name = name, Protocol = "ss", Index = index }, tested, delay);
    private static Row[] Rank(Row[] rows, NodeTableOrder order) =>
        NodeTableOrdering.Rank(rows, order, r => r.Node, r => r.Tested, r => r.Last);
    private static void Exact(Row[] expected, Row[] actual)
    {
        Assert.Equal(expected.Length, actual.Length);
        for (var i = 0; i < expected.Length; ++i) Assert.Same(expected[i], actual[i]);
    }

    [Fact]
    public void AllModesRetainExactRowsAndPreserveOriginalDefault()
    {
        var unknown = R("unk", "Zebra", 0, false, null);
        var lost = R("lost", "Beta", 3, true, null);
        var slower = R("slow", "alpha", 4, true, 100);
        var faster = R("fast", "Alpha", 2, true, 30);
        var tie = R("tie", "AlPhA", 2, true, 30);
        var rows = new[] { unknown, lost, slower, tie, faster };
        Exact([tie, faster, slower, unknown, lost], Rank(rows, NodeTableOrder.Latency));
        Exact([unknown, tie, faster, lost, slower], Rank(rows, NodeTableOrder.Catalog));
        Exact([tie, faster, slower, lost, unknown], Rank(rows, NodeTableOrder.Name));
        Exact([lost, unknown, tie, faster, slower], Rank(rows, NodeTableOrder.NeedsCheck));
        Exact([unknown, lost, slower, tie, faster], rows);
        // Empty list and unknown order are distinct states.
        foreach (var mode in Enum.GetValues<NodeTableOrder>()) Assert.Empty(Rank([], mode));
        Assert.Throws<ArgumentOutOfRangeException>(() => Rank(rows, (NodeTableOrder)99));
    }

    [Fact]
    public void ExactPreviousDefaultAndFilteredCacheAcross1200ActualCatalogs()
    {
        var random = new Random(84032);
        for (var trial = 0; trial < 1200; trial++)
        {
            var rows = Enumerable.Range(0, trial % 59 == 0 ? 5000 : random.Next(0, 150)).Select(i =>
            {
                int state = random.Next(3);
                int? delay = state == 2 ? (i % 43 == 0 ? int.MaxValue : i % 47 == 0 ? int.MinValue : random.Next(1, 140)) : null;
                return R($"id-{i}", i % 7 == 0 ? "中文" : i % 11 == 0 ? "alpha" : $"Node {i%8}",
                    random.Next(-4, 9), state != 0, delay);
            }).ToArray();
            var original = rows.Any(x => x.Tested)
                ? rows.OrderBy(x => x.Last ?? int.MaxValue).ThenBy(x => x.Node.Index).ToArray()
                : rows.OrderBy(x => x.Node.Index).ToArray();
            Exact(original, Rank(rows, NodeTableOrder.Latency));
            var subset = rows.Where((_, i) => (i + trial) % 3 == 0).ToArray();
            var refs = subset.ToHashSet(ReferenceEqualityComparer.Instance);
            foreach (var mode in Enum.GetValues<NodeTableOrder>())
            {
                var full = Rank(rows, mode);
                Assert.Equal(rows.Length, full.Length);
                Assert.True(full.ToHashSet(ReferenceEqualityComparer.Instance).SetEquals(rows));
                Exact(full.Where(refs.Contains).ToArray(), Rank(subset, mode));
            }
        }
    }

    [Fact]
    public void SortingNeverExpandsTheExistingExactFilteredProbePlan()
    {
        var a = R("a", "HK Needle Z", 4, true, 10);
        var b = R("b", "US Other", 2, true, 1);
        var c = R("c", "HK Needle A", 0, true, null);
        var rows = new[] { a, b, c };
        var profile = new SubscriptionRecord { Id = "catalog", Name = "Fixture", Source = "inline://fixture",
            Payload = "synthetic", ProviderYaml = "synthetic", Nodes = rows.Select(r => r.Node).ToList() };
        foreach (var mode in Enum.GetValues<NodeTableOrder>())
        {
            var shown = Rank(rows, mode).Where(r => NodeProbePlan.MatchesFilter(r.Node, NodeRegion.Code(r.Node), "HK", "Needle"))
                .Select(r => r.Node).ToArray();
            var plan = NodeProbePlan.Create(profile, true, shown, "HK", "Needle", out var failure);
            Assert.Equal(NodeProbePlanFailure.None, failure);
            Assert.NotNull(plan);
            Assert.Same(a.Node, plan.Nodes[0]);
            Assert.Same(c.Node, plan.Nodes[1]);
            Assert.Equal(2, plan.Nodes.Count);
            Assert.Same(b.Node, profile.Nodes[1]);
            Assert.Null(NodeProbePlan.Create(profile, true, [shown[0]], "HK", "Needle", out var stale));
            Assert.Equal(NodeProbePlanFailure.StaleSelection, stale);
        }
    }

    [Fact]
    public void AllFourLocalizedLabelsAndHelpAreAvailableWithoutChangingGlobalLanguage()
    {
        Assert.Equal(new[] { "延迟优先", "原顺序", "按名称", "待测优先" },
            Enum.GetValues<NodeTableOrder>().Select(o => NodeTableOrdering.Label(o, "zh-CN")));
        Assert.Equal(new[] { "Latency", "Original order", "Name", "Needs check" },
            Enum.GetValues<NodeTableOrder>().Select(o => NodeTableOrdering.Label(o, "en")));
        Assert.Equal("Node sort: Latency", L.Format($"节点排序：{"Latency"}", "en"));
        Assert.Equal("Needs check puts last failed and untested nodes first. These are historical results. Sorting changes neither the exit nor testing.",
            L.Translate("待测优先显示上次失败和未测节点；这是历史结果。排序不改变出口，也不会发起测试。", "en"));
    }
}
