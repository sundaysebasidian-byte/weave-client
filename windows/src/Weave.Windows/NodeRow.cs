using System.ComponentModel;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>
/// One node line in the virtualised lists; bound with x:Bind so rows never go through reflection. The same row type serves the
/// full node table and the exit chooser on the home page, where <see cref="IsAuto"/> stands for "lowest latency".
/// </summary>
public sealed class NodeRow : INotifyPropertyChanged
{
    private string? _region;

    public NodeRow(ProxyNode? node, bool tested = false, int? delay = null, IReadOnlyList<int?>? trend = null, bool isAuto = false)
    {
        Node = node; Tested = tested; Delay = delay; Trend = trend ?? Array.Empty<int?>(); IsAuto = isAuto;
    }

    public event PropertyChangedEventHandler? PropertyChanged;
    public ProxyNode? Node { get; }
    public bool IsAuto { get; }
    public bool Tested { get; }
    public int? Delay { get; }
    public IReadOnlyList<int?> Trend { get; }

    public string Name => IsAuto ? L.T("自动选择") : Node!.Name;
    public string Protocol => IsAuto ? "" : Node!.Protocol.ToUpperInvariant();
    public string Region => IsAuto ? "" : _region ??= NodeRegion.Code(Node!);
    /// <summary>Two letters in the small chip; "··" when the region is unknown, so the column never looks broken.</summary>
    public string RegionChip => IsAuto ? "" : Region.Length == 0 ? "··" : Region;
    public bool IsNode => !IsAuto;

    /// <summary>For <see cref="LatencyMark"/>: 0 when the last test got no answer.</summary>
    public int Milliseconds => Delay ?? 0;
    /// <summary>The place where a measured node shows its delay: what "automatic" means, on its own row.</summary>
    public string AutoHint => IsAuto ? L.T("最低延迟") : "";
    public string AccessibleName => !Tested ? Name : Name + ", " + (Delay is { } ms ? $"{ms} ms" : L.T("超时"));

    public void RefreshLanguage() => PropertyChanged?.Invoke(this, new(null));
}
