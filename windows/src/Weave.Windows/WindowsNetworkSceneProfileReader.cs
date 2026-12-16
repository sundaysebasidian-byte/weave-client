using System.Runtime.InteropServices;
using Windows.Networking.Connectivity;
using Weave.Windows.Core;
using static Weave.Windows.Core.WindowsNetworkSceneObservation;
using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows;

/// <summary>
/// Isolated read-only adapter. No event subscription or application ownership yet.
/// The caller must have a live committed connection and no trusted-Wi-Fi rules.
/// </summary>
internal static partial class WindowsNetworkSceneProfileReader
{
    internal static long? SampleWithoutTrustedWifiRules(Connection.Intake intake, CancellationToken token)
        => SampleCore(intake, token, ReadProfile);

    private static long? SampleCore(Connection.Intake intake, CancellationToken token, Func<ProfileReading> read)
        => intake.Sample(() => ReadFacts(read, intake.Owner.Lifetime, token), token);

    private static ObservationFacts ReadFacts(Func<ProfileReading> read, CancellationToken lifetime, CancellationToken token)
    {
        try
        {
            // Read twice to discard a readily detectable change during the sample.
            // Equality is not an atomic OS snapshot or evidence of Wi-Fi trust.
            var first = read();
            if (lifetime.IsCancellationRequested || token.IsCancellationRequested) return default;
            return WithoutTrustedWifiRules(first, read());
        }
        catch (Exception error) when (error is COMException or UnauthorizedAccessException or InvalidOperationException)
        {
            return default;
        }
    }

    private static ProfileReading ReadProfile()
    {
        var profile = NetworkInformation.GetInternetConnectionProfile();
        if (profile is null || profile.NetworkAdapter is not { } adapter ||
            profile.GetNetworkConnectivityLevel() != NetworkConnectivityLevel.InternetAccess)
            return default;
        bool wlan = profile.IsWlanConnectionProfile, wwan = profile.IsWwanConnectionProfile;
        if (wlan == wwan) return default;
        var cost = wlan ? profile.GetConnectionCost() : null;
        return new(adapter.NetworkAdapterId, adapter.IanaInterfaceType, wlan, wwan, true,
            cost?.NetworkCostType switch
            {
                NetworkCostType.Unrestricted => Cost.Unrestricted,
                NetworkCostType.Fixed => Cost.Fixed,
                NetworkCostType.Variable => Cost.Variable,
                _ => Cost.Unknown,
            },
            cost is not null && (cost.Roaming || cost.OverDataLimit ||
                cost.ApproachingDataLimit || cost.BackgroundDataUsageRestricted));
    }
}
