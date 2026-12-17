using System.Reflection;

namespace Weave.Windows.Core.Tests;

public sealed class TransferReceivePreviewTests
{
    [Fact]
    public void PositionPrefixPreventsGeneratedCopyAndNamesFromCollidingInEitherLanguage()
    {
        var items = new[]
        {
            Packet("Family", "https://fixture.invalid/SYNTHETIC_SECRET"),
            Packet("Family", "file:SYNTHETIC_SECRET"),
            Packet("Same name 1/2, Web link: Family"),
            Packet("同名 1/2，网页链接：Family"),
            Packet("Item 1: Same name 1/2, Web link: Family"),
            Packet("第 1 项：同名 1/2，网页链接：Family"),
        };
        var batch = TransferReceivePreview.Create(items, "en");
        Assert.Equal("Item 1: Same name 1/2, Web link: Family", batch.Rows[0].Label);
        Assert.Equal("Item 2: Same name 2/2, Local content: Family", batch.Rows[1].Label);
        Assert.Equal("Item 3: Same name 1/2, Web link: Family", batch.Rows[2].Label);
        Assert.Equal("Item 5: Item 1: Same name 1/2, Web link: Family", batch.Rows[4].Label);
        Assert.Equal(items.Length, batch.Rows.Select(row => row.Label).Distinct(StringComparer.Ordinal).Count());
        batch.Relabel("zh-CN");
        Assert.Equal("第 1 项：同名 1/2，网页链接：Family", batch.Rows[0].Label);
        Assert.Equal("第 4 项：同名 1/2，网页链接：Family", batch.Rows[3].Label);
        Assert.Equal("第 6 项：第 1 项：同名 1/2，网页链接：Family", batch.Rows[5].Label);
        Assert.Equal(items.Length, batch.Rows.Select(row => row.Label).Distinct(StringComparer.Ordinal).Count());
        Assert.Equal("单独", TransferReceivePreview.Create([Packet("单独")], "en").Rows[0].Label);
    }

    [Fact]
    public void BoundRowContainsOnlyAnIndexAndRedactedLabel()
    {
        var source = new[] { Packet("Family", "https://fixture.invalid/SYNTHETIC_SECRET"), Packet("Family", "file:SYNTHETIC_PATH") };
        var batch = TransferReceivePreview.Create(source, "en");
        Assert.Equal(new[] { "Label", "Position" }, typeof(TransferReceivePreviewRow)
            .GetProperties(BindingFlags.Public | BindingFlags.Instance | BindingFlags.DeclaredOnly)
            .Select(p => p.Name).OrderBy(name => name, StringComparer.Ordinal).ToArray());
        var fields = typeof(TransferReceivePreviewRow).GetFields(BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Instance);
        Assert.Equal(2, fields.Length);
        Assert.All(fields, field => Assert.True(field.IsInitOnly && (field.FieldType == typeof(int) || field.FieldType == typeof(string))));
        Assert.All(batch.Rows, row =>
        {
            Assert.Equal(row.Label, row.ToString());
            Assert.DoesNotContain("SYNTHETIC", row.ToString(), StringComparison.OrdinalIgnoreCase);
            Assert.DoesNotContain("https:", row.ToString(), StringComparison.Ordinal);
            Assert.DoesNotContain("file:", row.ToString(), StringComparison.Ordinal);
        });
        var packet = source[0];
        source[0] = Packet("Substituted after projection");
        Assert.True(batch.TryGetItems([batch.Rows[0]], out var chosen));
        Assert.Same(packet, Assert.Single(chosen));
    }

    [Fact]
    public void RejectsOldGenerationsOtherBatchesDuplicateTokensAndForeignPositions()
    {
        var packet = Packet("Office");
        var batch = TransferReceivePreview.Create([packet, packet], "en");
        var old = batch.Rows[1];
        batch.Relabel("zh-CN");
        var foreign = TransferReceivePreview.Create([packet, packet, packet], "zh-CN");
        foreach (var invalid in new object?[][]
        {
            [old], [foreign.Rows[1]], [foreign.Rows[2]], [batch.Rows[0], batch.Rows[0]], [null], ["a label"],
            [batch.Rows[0], foreign.Rows[1]]
        })
        {
            Assert.False(batch.TryGetItems(invalid, out var rejected));
            Assert.Empty(rejected);
        }
        Assert.True(batch.TryGetPositions([batch.Rows[1], batch.Rows[0]], out var positions));
        Assert.Equal(new[] { 1, 0 }, positions);
        Assert.True(batch.TryGetItems([batch.Rows[0], batch.Rows[1]], out var valid));
        Assert.Equal(2, valid.Length);
        Assert.All(valid, item => Assert.Same(packet, item));
        Assert.True(batch.TryGetPositions([], out var none));
        Assert.Empty(none);
    }

    [Fact]
    public void CanonicalAndBlankDisplayEquivalentsHaveStableDistinctPositions()
    {
        var rows = TransferReceivePreview.Create([
            Packet("  Cafe\u0301  "), Packet("Café"), Packet("", "clipboard:synthetic"), Packet(" \u3000 ", "clipboard:synthetic")
        ], "zh-CN").Rows;
        Assert.Equal(new[] { "第 1 项：同名 1/2，来源未标注：Cafe\u0301", "第 2 项：同名 2/2，来源未标注：Café",
            "第 3 项：同名 1/2，本地内容：未命名订阅", "第 4 项：同名 2/2，本地内容：未命名订阅" },
            rows.Select(row => row.Label).ToArray());
        Assert.Empty(TransferReceivePreview.Create([], "en").Rows);
    }

    private static TransferSubscription Packet(string name, string source = "opaque:synthetic") =>
        new(name, source, "SYNTHETIC_PRIVATE_PROVIDER");
}
