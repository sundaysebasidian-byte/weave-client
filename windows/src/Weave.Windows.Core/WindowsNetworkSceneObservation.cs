using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows.Core;

/// <summary>
/// Conservative classification of a fresh read-only Windows Internet profile.
/// No settings, trusted-network store, logging or network actuation.
/// </summary>
internal static class WindowsNetworkSceneObservation
{
    private const uint Ieee80211 = 71;
    private const uint WwanPp = 243;
    private const uint WwanPp2 = 244;

    internal enum Cost { Unknown, Unrestricted, Fixed, Variable }

    // Adapter identity is ephemeral; never publish it or infer trust from it.
    internal readonly record struct ProfileReading(Guid Adapter, uint InterfaceType,
        bool Wlan, bool Wwan, bool InternetAccess, Cost NetworkCost, bool UsageRestricted);

    // OS profile data is not a trust enrollment. This entry point is deliberately
    // usable only by a caller with no configured trusted-Wi-Fi rules.
    internal static ObservationFacts WithoutTrustedWifiRules(ProfileReading first, ProfileReading confirmed)
    {
        if (first != confirmed || first.Adapter == Guid.Empty || !first.InternetAccess) return default;
        if (first is { Wlan: false, Wwan: true, InterfaceType: WwanPp or WwanPp2 })
            return new(Transport.Cellular, null, WifiTrust.Unknown);
        if (first is not { Wlan: true, Wwan: false, InterfaceType: Ieee80211 }) return default;
        var metered = first.NetworkCost switch
        {
            Cost.Unrestricted => first.UsageRestricted,
            Cost.Fixed or Cost.Variable => true,
            _ => (bool?)null,
        };
        return metered is { } flag ? new(Transport.Wifi, flag, WifiTrust.NoTrustedMatch) : default;
    }
}
