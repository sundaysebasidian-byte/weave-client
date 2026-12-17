namespace Weave.Windows.Core.Tests;

public sealed class ShareAddressChoiceTests
{
    [Fact]
    public void AndroidCompatibleCollectedAddressWinsOnlyForAutomaticChoice()
    {
        string[] entries = ["169.254.1.10", "192.168.2.3", "10.0.0.9"];
        Assert.Equal(("192.168.2.3", false), ShareAddressChoice.Pick(entries, null));
        Assert.Equal(("169.254.1.10", true), ShareAddressChoice.Pick(entries, "169.254.1.10"));
        Assert.Equal(("10.0.0.9", true), ShareAddressChoice.Pick(entries, "10.0.0.9"));
        Assert.Equal(("192.168.2.3", false), ShareAddressChoice.Pick(entries, "169.254.1.11"));
        Assert.Equal(("169.254.1.10", false), ShareAddressChoice.Pick(["169.254.1.10"], null));
        Assert.Equal(((string?)null, false), ShareAddressChoice.Pick([], "169.254.1.10"));
        Assert.Equal(new[] { "169.254.1.10", "192.168.2.3", "10.0.0.9" }, entries);
    }

    [Fact]
    public void RecommendationFollowsPinnedAndroidPrivateV4Boundaries()
    {
        foreach (var address in new[] { "10.0.0.1", "172.16.0.1", "172.31.0.1", "192.168.0.1" })
            Assert.True(ShareAddressChoice.IsAndroidCompatible(address));
        foreach (var address in new[] { "169.254.1.10", "172.15.0.1", "172.32.0.1", "192.168.00.1", "127.0.0.1", "8.8.8.8", "::1" })
            Assert.False(ShareAddressChoice.IsAndroidCompatible(address));
        Assert.True(ShareAddressChoice.IsWindowsLinkLocal("169.254.1.10"));
        Assert.False(ShareAddressChoice.IsWindowsLinkLocal("169.254.01.10"));
        Assert.False(ShareAddressChoice.IsWindowsLinkLocal("169.253.1.10"));
    }

    [Fact]
    public void FallbackRequiresOneExplicitDecisionForTheSameCurrentAddress()
    {
        const string normal = "10.0.0.9";
        const string local = "169.254.1.10";
        Assert.True(ShareAddressChoice.CanUseAfterReview(normal, normal, false));
        Assert.False(ShareAddressChoice.CanUseAfterReview(local, local, false));
        Assert.True(ShareAddressChoice.CanUseAfterReview(local, local, true));
        Assert.False(ShareAddressChoice.CanUseAfterReview(local, normal, true));
        Assert.False(ShareAddressChoice.CanUseAfterReview(local, "169.254.1.11", true));
        Assert.False(ShareAddressChoice.CanUseAfterReview(local, null, true));
    }
}
