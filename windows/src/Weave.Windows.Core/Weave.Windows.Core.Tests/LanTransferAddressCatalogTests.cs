namespace Weave.Windows.Core.Tests;

public sealed class LanTransferAddressCatalogTests
{
    private static LanTransferAddressObservation Row(string id, string address, string name = "Wi-Fi", bool selectable = true) =>
        new(id, name, address, selectable);

    [Fact]
    public void FreshSingleAddressIsSelectedWithoutManualRefreshButMultipleChoicesNeedOwner()
    {
        var empty = LanTransferAddressCatalog.Reconcile(LanTransferAddressCatalog.Choices([]), null, false);
        Assert.Null(empty.Selected);
        Assert.False(empty.RequireExplicitChoice);

        var one = LanTransferAddressCatalog.Choices([Row("wifi", "192.168.43.2")]);
        var ready = LanTransferAddressCatalog.Reconcile(one, null, false);
        Assert.Equal("wifi", ready.Selected!.InterfaceId);
        Assert.Equal("192.168.43.2", ready.Selected.Address);
        Assert.False(ready.RequireExplicitChoice);

        var multiple = LanTransferAddressCatalog.Choices([
            Row("hyperv", "172.20.0.1", "Virtual switch"), Row("wifi", "192.168.43.2")
        ]);
        var undecided = LanTransferAddressCatalog.Reconcile(multiple, null, false);
        Assert.Null(undecided.Selected);
        Assert.True(undecided.RequireExplicitChoice);
    }

    [Fact]
    public void ExplicitAddressOwnerSurvivesReorderingAndInterfaceLabelChanges()
    {
        var initial = LanTransferAddressCatalog.Choices([
            Row("wifi", "192.168.43.2", "Wi-Fi"), Row("usb", "10.0.0.2", "USB")
        ]);
        var selected = initial.Single(x => x.InterfaceId == "wifi");
        var refreshed = LanTransferAddressCatalog.Choices([
            Row("usb", "10.0.0.2", "AAAA USB"), Row("wifi", "192.168.43.2", "ZZZ renamed")
        ]);
        var decision = LanTransferAddressCatalog.Reconcile(refreshed, selected, false);
        Assert.Equal("wifi", decision.Selected!.InterfaceId);
        Assert.Equal("ZZZ renamed", decision.Selected.InterfaceName);
        Assert.Equal("192.168.43.2 (ZZZ renamed)", decision.Selected.DisplayLabel);
        Assert.False(decision.RequireExplicitChoice);
    }

    [Fact]
    public void StaleAddressAndSameIpOnDifferentInterfaceNeverSilentlySwitch()
    {
        var prior = new LanTransferAddressChoice("wifi", "Wi-Fi", "192.168.43.2");
        var switched = LanTransferAddressCatalog.Choices([Row("usb", "192.168.43.2", "USB")]);
        Assert.Null(LanTransferAddressCatalog.Find(switched, prior));
        var changed = LanTransferAddressCatalog.Reconcile(switched, prior, false);
        Assert.Null(changed.Selected);
        Assert.True(changed.RequireExplicitChoice);

        // Repeated Send or refresh after an observed stale owner still requires a choice.
        var repeat = LanTransferAddressCatalog.Reconcile(switched, null, changed.RequireExplicitChoice);
        Assert.Null(repeat.Selected);
        Assert.True(repeat.RequireExplicitChoice);
        var userChoice = LanTransferAddressCatalog.Reconcile(switched, switched.Single(), true);
        Assert.Equal("usb", userChoice.Selected!.InterfaceId);
        Assert.False(userChoice.RequireExplicitChoice);
    }

    [Fact]
    public void DuplicateInterfaceOwnersAreExcludedEvenIfCompetingOwnerIsNotSelectable()
    {
        var observations = new[]
        {
            Row("wifi", "192.168.43.2"), Row("virtual", "192.168.43.2", "Weave tunnel", false),
            Row("wifi", "192.168.43.3"), Row("wifi", "192.168.43.3"),
            Row("usb", "10.0.0.2", "USB"), Row("other", "10.0.0.2", "Other")
        };
        var choices = LanTransferAddressCatalog.Choices(observations);
        var one = Assert.Single(choices);
        Assert.Equal("192.168.43.3", one.Address);
        Assert.Equal("wifi", one.InterfaceId);
        Assert.Equal(one, LanTransferAddressCatalog.Reconcile(choices, null, false).Selected);
    }

    [Fact]
    public void NoLoopbackPublicMappedOrUnidentifiableOwnerIsOffered()
    {
        var choices = LanTransferAddressCatalog.Choices([
            Row("loop", "127.0.0.1"), Row("public", "203.0.113.42"),
            Row("mapped", "::ffff:192.168.43.2"),
            Row("bad", "192.168.043.2"), Row("", "10.0.0.7"),
            Row("virtual", "172.20.0.3", "Tunnel", false),
            Row("usb", "169.254.10.2", "USB"), Row("wifi", "192.168.43.2")
        ]);
        Assert.Equal(new[] { "169.254.10.2", "192.168.43.2" }, choices.Select(x => x.Address));
        // Same-address unknown owner is also fail closed.
        Assert.Empty(LanTransferAddressCatalog.Choices([Row("wifi", "192.168.43.2"), Row("", "192.168.43.2")]));
    }

    [Fact]
    public void PriorAmbiguityCannotAutoSelectItsRemainingNetworkWithoutUserChoice()
    {
        var choices = LanTransferAddressCatalog.Choices([Row("wifi", "192.168.1.2"), Row("usb", "10.0.0.2", "USB")]);
        var unresolved = LanTransferAddressCatalog.Reconcile(choices, null, false);
        Assert.True(unresolved.RequireExplicitChoice);
        var single = LanTransferAddressCatalog.Choices([Row("wifi", "192.168.1.2")]);
        Assert.Null(LanTransferAddressCatalog.Reconcile(single, null, unresolved.RequireExplicitChoice).Selected);
        Assert.NotNull(LanTransferAddressCatalog.Reconcile(single, single.Single(), true).Selected);
    }

    [Fact]
    public void NewUserFeedbackHasRealEnglishLocalization()
    {
        Assert.Equal("Generate one-time link", L.Translate("生成一次性链接", "en"));
        Assert.Equal("Select subscriptions in Library, then generate a one-time link.",
            L.Translate("先在订阅页勾选订阅，然后生成一次性链接。", "en"));
        Assert.Equal("Active share address", L.Translate("当前分享地址", "en"));
        Assert.Equal("No available LAN IPv4 address. Connect to the same Wi-Fi, hotspot or USB network as your phone.",
            L.Translate("没有可用的局域网 IPv4 地址，请连接与手机相同的 Wi-Fi、热点或 USB 网络。", "en"));
        Assert.Equal("The selected network address changed. Choose the network again before sharing.",
            L.Translate("所选网络地址已改变，请重新选择后再分享。", "en"));
    }
}
