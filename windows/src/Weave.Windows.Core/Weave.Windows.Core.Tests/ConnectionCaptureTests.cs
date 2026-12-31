using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class ConnectionCaptureTests
{
    [Theory]
    [InlineData(0, true, true)]
    [InlineData(1, false, true)]
    [InlineData(2, true, false)]
    [InlineData(3, false, false)]
    public void FourScopesAreExplicitAndOnlyRequestedSystemProxyIsAcquired(int index, bool tun, bool proxy)
    {
        var capture = ConnectionCapture.FromIndex(index);
        Assert.Equal(index, capture.Index);
        Assert.Equal(tun, capture.Tun);
        Assert.Equal(proxy, capture.SystemProxy);
        var calls = new List<int>();
        capture.ApplySystemProxy(23456, calls.Add);
        Assert.Equal(proxy ? new[] { 23456 } : Array.Empty<int>(), calls);
        Assert.Throws<ArgumentOutOfRangeException>(() => capture.ApplySystemProxy(0, _ => throw new Exception("unsafe")));
        var opts = new WindowsNetworkOptions { EnableTun = tun, UseSystemProxy = proxy };
        Assert.Equal(capture, opts.Capture);
        var endpoint = new ConnectionEndpoint(23456, tun, new Dictionary<string, int>()) { UseSystemProxy = proxy };
        Assert.Equal(capture, endpoint.Capture);
    }

    [Fact]
    public void OldSavedPreferenceAndDefaultHaveTheSameSystemProxyBehavior()
    {
        // The production preferences type is compiled into this test, not mirrored.
        const string old = """{"SubscriptionId":"synthetic","NodeId":null,"Mode":0,"Dns":0,"Ipv6":true,"Stun":false,"CustomDns":"","Tun":false}""";
        var migrated = Assert.IsType<global::Weave.Windows.Preferences>(JsonSerializer.Deserialize<global::Weave.Windows.Preferences>(old));
        Assert.False(migrated.Tun); Assert.True(migrated.UseSystemProxy);
        var roundtrip = JsonSerializer.Deserialize<global::Weave.Windows.Preferences>(
            JsonSerializer.Serialize(migrated with { Tun=true, UseSystemProxy=false }));
        Assert.NotNull(roundtrip); Assert.True(roundtrip.Tun); Assert.False(roundtrip.UseSystemProxy);
        Assert.True(new WindowsNetworkOptions().UseSystemProxy);
        Assert.Throws<ArgumentOutOfRangeException>(() => ConnectionCapture.FromIndex(-1));
        Assert.Throws<ArgumentOutOfRangeException>(() => ConnectionCapture.FromIndex(4));
    }

    [Fact]
    public void AppliedCaptureRemainsBoundToExactEndpointDespiteNewDraftAndUnknownExit()
    {
        var session = new SessionDashboardExit();
        var endpoint = new ConnectionEndpoint(12345, true, new Dictionary<string,int>()) { UseSystemProxy=false };
        var applied = DashboardExitSelection.Capture(RoutingMode.Direct, true, [], null, null) with { UsesSystemProxy=false };
        var draft = DashboardExitSelection.Draft(false, false, false, null, null, false);
        session.Publish(endpoint, applied);
        var current = session.Resolve(true, endpoint, false, draft)!.Value;
        Assert.Equal(DashboardExitSource.Applied, current.Source);
        Assert.Equal<ConnectionCapture?>(new ConnectionCapture(true,false), current.Selection.CaptureScope);
        Assert.Equal(DashboardExitSource.Unknown, session.Resolve(true, endpoint with {}, false, draft)!.Value.Source);
        var mismatched = applied with { UsesSystemProxy=true };
        session.Publish(endpoint, mismatched);
        current = session.Resolve(true,endpoint,false,draft)!.Value;
        Assert.Equal(DashboardExitSource.Unknown, current.Source);
        // Core endpoint still provides its configured capture even with unknown exit identity.
        Assert.Equal<ConnectionCapture?>(new ConnectionCapture(true,false), current.Selection.CaptureScope);
    }
}
