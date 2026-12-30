using Weave.Windows.Core;

namespace Weave.Windows.Core.Tests;

public sealed class QuickNodeRankingTests
{
    private static List<ProxyNode> Original(List<ProxyNode> nodes, NodeHistory history, ProxyNode? current)
    {
        if (current is not null && !nodes.Contains(current)) current = null;
        var ranked = nodes
            .Select(node => (Node: node, Seen: history.Latest(node.Id)))
            .OrderBy(item => item.Seen.Tested ? item.Seen.Last ?? int.MaxValue - 1 : int.MaxValue)
            .ThenBy(item => item.Node.Index)
            .Select(item => item.Node).Take(5).ToList();
        if (current is not null && ranked.Count > 0 && !ranked.Contains(current)) ranked[^1] = current;
        return ranked;
    }

    private static ProxyNode Node(string id, int index) =>
        new() { Id = id, Name = id, Protocol = "ss", Index = index };

    private static void SameOrder(List<ProxyNode> expected, List<ProxyNode> actual)
    {
        Assert.Equal(expected.Count, actual.Count);
        for (int i = 0; i < expected.Count; i++) Assert.Same(expected[i], actual[i]);
    }

    [Fact]
    public void PreservesUnknownLostTieOrderingAndExactCurrentReference()
    {
        var h = new NodeHistory();
        var unknown1 = Node("unknown1", 0);
        var unknown2 = Node("unknown2", 0);
        var lost = Node("lost", -4);
        var good1 = Node("good1", 3);
        var good2 = Node("good2", 3);
        var best = Node("best", 99);
        h.Record(lost.Id, null); h.Record(good1.Id, 500); h.Record(good2.Id, 500); h.Record(best.Id, 20);
        var rows = new List<ProxyNode> { unknown1, good2, good1, unknown2, lost, best };
        SameOrder(new() { best, good2, good1, lost, unknown1 }, QuickNodeRanking.TopFive(rows, h, null));
        SameOrder(new() { best, good2, good1, lost, unknown2 }, QuickNodeRanking.TopFive(rows, h, unknown2));
        SameOrder(new() { best, good2, good1, lost, unknown1 }, QuickNodeRanking.TopFive(rows, h, Node("unknown2", 0)));
        SameOrder(new(), QuickNodeRanking.TopFive(new List<ProxyNode>(), h, unknown1));
        SameOrder(rows.Take(1).ToList(), QuickNodeRanking.TopFive(rows.Take(1).ToList(), h, unknown2));
    }

    [Fact]
    public void MatchesOriginalAcrossShuffledCatalogsAndAdversarialIntegerKeys()
    {
        var random = new Random(90631);
        for (int round = 0; round < 1200; round++)
        {
            int size = round % 11 == 0 ? 5000 : random.Next(0, 160);
            var rows = new List<ProxyNode>(size);
            var h = new NodeHistory();
            for (int i = 0; i < size; i++)
            {
                var node = Node((i % 17 == 0 ? "collision" : i.ToString()), random.Next(-8, 9));
                rows.Add(node);
                if (i % 41 == 0) h.Record(node.Id, int.MaxValue);
                else if (i % 37 == 0) h.Record(node.Id, int.MaxValue - 1);
                else if (i % 31 == 0) h.Record(node.Id, int.MinValue);
                else if (i % 7 == 0) h.Record(node.Id, null);
                else if (i % 3 != 0) h.Record(node.Id, random.Next(-5, 150));
            }
            ProxyNode? current = rows.Count == 0 || round % 3 == 0 ? null
                : round % 3 == 1 ? rows[random.Next(rows.Count)] : Node("collision", 0);
            SameOrder(Original(rows, h, current), QuickNodeRanking.TopFive(rows, h, current));
        }
    }
}
