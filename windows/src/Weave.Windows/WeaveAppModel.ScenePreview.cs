using Weave.Windows.Core;

namespace Weave.Windows;

internal sealed partial class WeaveAppModel
{
    private readonly WindowsNetworkScenePreview _networkScenePreview = new();

    private object? ScenePreviewBackend => (object?)_broker ?? _process;

    internal bool CanPreviewNetworkScene => !_previewConnected && IsConnected && ActiveConnection is not null;

    internal WindowsNetworkScenePreview.Read? StartNetworkScenePreview(
        DnsProfile? dns, bool? chinaDirect, CancellationToken token) => !CanPreviewNetworkScene ? null :
        _networkScenePreview.StartRead(ActiveConnection, ScenePreviewBackend, NetworkRevision, dns, chinaDirect,
            WindowsNetworkSceneProfileReader.SampleWithoutTrustedWifiRules, token);

    internal bool IsNetworkScenePreviewCurrent(WindowsNetworkScenePreview.Request request) =>
        CanPreviewNetworkScene &&
        _networkScenePreview.IsCurrent(request, ActiveConnection, ScenePreviewBackend, NetworkRevision);
}
