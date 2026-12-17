namespace Weave.Windows.Core;

/// <summary>Ranks an existing local picker list for Android compatibility; never authorizes an endpoint.</summary>
internal static class ShareAddressChoice
{
    internal static bool IsAndroidCompatible(string address) =>
        LanTransferLink.IsPrivateIpv4(address) &&
        (address.StartsWith("10.", StringComparison.Ordinal) ||
         address.StartsWith("172.", StringComparison.Ordinal) ||
         address.StartsWith("192.168.", StringComparison.Ordinal));

    internal static bool IsWindowsLinkLocal(string address) =>
        address.StartsWith("169.254.", StringComparison.Ordinal) &&
        LanTransferLink.IsPrivateIpv4(address);

    internal static (string? Address, bool PreservedExplicit) Pick(IReadOnlyList<string> collected, string? explicitlySelected)
    {
        if (explicitlySelected is not null && collected.Contains(explicitlySelected, StringComparer.Ordinal))
            return (explicitlySelected, true);
        return (collected.FirstOrDefault(IsAndroidCompatible) ?? collected.FirstOrDefault(), false);
    }

    internal static bool CanUseAfterReview(string captured, string? current, bool allowedForWindows) =>
        string.Equals(captured, current, StringComparison.Ordinal) &&
        (!IsWindowsLinkLocal(captured) || allowedForWindows);
}
