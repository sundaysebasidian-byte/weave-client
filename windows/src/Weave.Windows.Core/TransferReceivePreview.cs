using System.Collections.Immutable;

namespace Weave.Windows.Core;

/// <summary>Bound by the list. An original packet item is deliberately not a row member.</summary>
public sealed class TransferReceivePreviewRow
{
    internal TransferReceivePreviewRow(int position, string label) => (Position, Label) = (position, label);

    public int Position { get; }
    public string Label { get; }

    public override string ToString() => Label;
}

/// <summary>One received batch and its current display generation, independent of list selection.</summary>
public sealed class TransferReceivePreview
{
    private readonly ImmutableArray<TransferSubscription> _items;

    private TransferReceivePreview(IReadOnlyList<TransferSubscription> items, string language)
    {
        _items = items.ToImmutableArray();
        Relabel(language);
    }

    public IReadOnlyList<TransferReceivePreviewRow> Rows { get; private set; } = [];

    public static TransferReceivePreview Create(IReadOnlyList<TransferSubscription> items, string language) =>
        new(items, language);

    public void Relabel(string language)
    {
        var names = _items.Select(item => string.IsNullOrWhiteSpace(item.Name)
            ? L.Translate("未命名订阅", language) : item.Name.Trim()).ToArray();
        // Packet names arrive as valid UTF-8. Group only display equivalents; never normalize the record.
        var keys = names.Select(name => name.Normalize()).ToArray();
        var totals = keys.GroupBy(key => key, StringComparer.Ordinal)
            .ToDictionary(group => group.Key, group => group.Count(), StringComparer.Ordinal);
        var ordinals = new Dictionary<string, int>(StringComparer.Ordinal);
        var numberAll = totals.Values.Any(count => count > 1);
        var rows = new TransferReceivePreviewRow[_items.Length];
        for (var position = 0; position < _items.Length; position++)
        {
            var label = names[position];
            var key = keys[position];
            var total = totals[key];
            if (total > 1)
            {
                var ordinal = ordinals.GetValueOrDefault(key) + 1;
                ordinals[key] = ordinal;
                var source = L.Translate(SourceLabel(_items[position].Source), language);
                label = L.Format($"同名 {ordinal}/{total}，{source}：{label}", language);
            }
            // Every resulting label then starts with a different delimited position, even when
            // a sender chose a literal name matching the localized duplicate annotation.
            if (numberAll) label = L.Format($"第 {position + 1} 项：{label}", language);
            rows[position] = new(position, label);
        }
        Rows = Array.AsReadOnly(rows);
    }

    public bool TryGetPositions(IReadOnlyList<object?> choices, out int[] positions)
    {
        positions = [];
        if (choices.Count > Rows.Count) return false;
        var next = new int[choices.Count];
        var seen = new HashSet<int>();
        for (var i = 0; i < choices.Count; i++)
        {
            if (choices[i] is not TransferReceivePreviewRow row || (uint)row.Position >= (uint)Rows.Count ||
                !ReferenceEquals(Rows[row.Position], row) || !seen.Add(row.Position)) return false;
            next[i] = row.Position;
        }
        positions = next;
        return true;
    }

    public bool TryGetItems(IReadOnlyList<object?> choices, out TransferSubscription[] items)
    {
        items = [];
        if (!TryGetPositions(choices, out var positions)) return false;
        items = positions.Select(position => _items[position]).ToArray();
        return true;
    }

    private static string SourceLabel(string source)
    {
        if (source.StartsWith("https://", StringComparison.OrdinalIgnoreCase)) return "网页链接";
        if (source.StartsWith("clipboard:", StringComparison.OrdinalIgnoreCase) ||
            source.StartsWith("file:", StringComparison.OrdinalIgnoreCase) ||
            source.StartsWith("inline:", StringComparison.OrdinalIgnoreCase)) return "本地内容";
        return "来源未标注";
    }
}
