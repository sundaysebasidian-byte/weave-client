using System.Net;
using System.Net.NetworkInformation;
using System.Text.Json;
using System.Text;
namespace Weave.Windows.Core.Tests;
public class TunEffectiveReadinessTests
{
    [Theory]
    [InlineData("missing-effective-fields", """{"mixed-port":31301,"tun":{"enable":true}}""")]
    [InlineData("wrong-device", """{"mixed-port":31301,"ipv6":true,"tun":{"enable":true,"device":"OtherTun","inet4-address":["198.19.0.1/30"]}}""")]
    [InlineData("unbound-correct-looking", """{"mixed-port":31301,"ipv6":true,"tun":{"enable":true,"device":"WeaveTun","inet4-address":["198.19.0.1/30"],"inet6-address":["fd57:6561:7665::1/126"]}}""")]
    public async Task UnboundTunBundleCannotCertifyEffectiveConfiguration(string fixture, string json)
    {
        Assert.NotEmpty(fixture);
        var bundle = new RuntimeBundle { Directory="", ConfigPath="", MixedPort=31301, ControllerPort=31302, ControllerSecret="test-only", RequiresTun=true };
        using var controller = new MihomoController(bundle, new SyntheticReply(json));
        Assert.False(await controller.IsReadyAsync(bundle, CancellationToken.None));
    }
    private static RuntimeBundle Plan(bool ipv6 = true) => new()
    {
        Directory = "", ConfigPath = "", MixedPort = 31301, ControllerPort = 31302, ControllerSecret = "test-only",
        RequiresTun = true, TunAddresses = new("198.19.64.1/18", ipv6 ? "fd57:6561:7665:1::1/126" : "")
    };
    private const string Base = """{"mixed-port":31301,"ipv6":true,"tun":{"enable":true,"device":"WeaveTun","stack":"Mixed","auto-route":true,"auto-detect-interface":true,"strict-route":true,"inet4-address":["198.19.64.1/30"]}}""";
    private static string WithV6(string payload = Base) => payload[..^2] + ""","inet6-address":["fd57:6561:7665:1::1/126"]}}""";
    private static async Task<TunCoreIpv6Configuration?> Effective(RuntimeBundle bundle, string json)
    {
        using var controller = new MihomoController(bundle, new SyntheticReply(json));
        return await controller.ReadEffectiveConfigurationAsync(bundle, CancellationToken.None);
    }
    [Fact]
    public async Task ControllerDistinguishesActualDualStackIntentFromSuppressedAndDisabled()
    {
        Assert.Equal(TunCoreIpv6Configuration.Configured, await Effective(Plan(), WithV6()));
        Assert.Equal(TunCoreIpv6Configuration.Suppressed, await Effective(Plan(), Base));
        Assert.Equal(TunCoreIpv6Configuration.NotRequested, await Effective(Plan(false), Base.Replace("true,\"tun", "false,\"tun")));
        Assert.Equal(TunIpv6Readiness.NotConfigured,TunReadiness.ConfirmedStartupState(TunCoreIpv6Configuration.Suppressed));
        Assert.Equal(TunIpv6Readiness.AddressReady,TunReadiness.ConfirmedStartupState(TunCoreIpv6Configuration.Configured));
    }
    [Theory]
    [InlineData("WeaveTun","OtherTun")]
    [InlineData("198.19.64.1/30","198.19.64.1/18")]
    [InlineData("198.19.64.1/30","198.19.0.1/30")]
    [InlineData("31301","31309")]
    [InlineData("true,\"tun","false,\"tun")]
    [InlineData("fd57:6561:7665:1::1/126","fd57:6561:7665:2::1/126")]
    [InlineData("fd57:6561:7665:1::1/126","fd57:6561:7665:1::1/64")]
    [InlineData("[\"fd57:6561:7665:1::1/126\"]","[]")]
    [InlineData("[\"fd57:6561:7665:1::1/126\"]","null")]
    [InlineData("[\"198.19.64.1/30\"]","[\"198.19.64.1/30\",\"198.19.64.1/30\"]")]
    [InlineData("[\"fd57:6561:7665:1::1/126\"]","[\"fd57:6561:7665:1::1/126\",\"fd57:6561:7665:1::2/126\"]")]
    [InlineData("\"enable\":true","\"enable\":false")]
    [InlineData("\"stack\":\"Mixed\"","\"stack\":\"System\"")]
    [InlineData("\"auto-route\":true","\"auto-route\":false")]
    [InlineData("\"auto-detect-interface\":true","\"auto-detect-interface\":false")]
    [InlineData("\"strict-route\":true","\"strict-route\":false")]
    [InlineData("\"strict-route\":true,","")]
    public async Task WrongOrAmbiguousEffectiveConfigurationIsRejected(string from, string to) =>
        Assert.Null(await Effective(Plan(), WithV6().Replace(from,to)));

    [Fact]
    public async Task LegacyAndContradictoryConfigurationCannotClaimDualStack()
    {
        Assert.Null(await Effective(Plan(), """{"mixed-port":31301,"ipv6":true,"tun":{"enable":true,"device":"WeaveTun"}}"""));
        Assert.Null(await Effective(Plan(false), WithV6().Replace("true,\"tun","false,\"tun")));
        Assert.Null(await Effective(Plan(), Base.Replace("\"ipv6\":true,", "")));
        await Assert.ThrowsAnyAsync<JsonException>(()=>Effective(Plan(), Base.Replace("\"ipv6\":true", "\"ipv6\":false,\"ipv6\":true")));
    }
    private static TunUnicast Address(string address, int prefix, DuplicateAddressDetectionState dad = DuplicateAddressDetectionState.Preferred)
        => new(IPAddress.Parse(address), prefix, dad);
    private static TunAdapter Actual() => new("synthetic-owned-id","WeaveTun", OperationalStatus.Up, 7, 9,
        [Address("198.19.64.1",30), Address("fd57:6561:7665:1::1",126)]);
    private static string Observe(TunCoreIpv6Configuration state, params TunAdapter[] adapters) => TunReadiness.MatchAdapter(Plan(),state,adapters);
    [Fact]
    public void ActualIpv4OnlyRequiresItsAddressButDoesNotInventIpv6()
    {
        var onlyV4 = Actual() with { Ipv6Index = null, Addresses = [Address("198.19.64.1",30)] };
        Assert.Equal("",Observe(TunCoreIpv6Configuration.Suppressed,onlyV4));
        Assert.Equal("TUN IPv6 address",Observe(TunCoreIpv6Configuration.Configured,onlyV4));
        Assert.Equal("",TunReadiness.MatchAdapter(Plan(false),TunCoreIpv6Configuration.NotRequested,[onlyV4]));
        Assert.NotEqual("",Observe(TunCoreIpv6Configuration.NotRequested,onlyV4));
        Assert.NotEqual("",TunReadiness.MatchAdapter(Plan(false),TunCoreIpv6Configuration.Suppressed,[onlyV4]));
    }
    [Fact]
    public void ActualUniqueOwnedDualStackRequiresIndexesPrefixesAndCurrentPreferredAddresses()
    {
        var current = Actual();
        Assert.Equal("",Observe(TunCoreIpv6Configuration.Configured,current));
        Assert.Equal("",Observe(TunCoreIpv6Configuration.Configured,current with { Name = "weavetun" }, current with { Name = "Other" }));
        Assert.Equal("TUN adapter",Observe(TunCoreIpv6Configuration.Configured));
        Assert.Equal("TUN adapter",Observe(TunCoreIpv6Configuration.Configured,current,current with { Status = OperationalStatus.Down }));
        Assert.Equal("TUN adapter",Observe(TunCoreIpv6Configuration.Configured,current with { Name = "Other" }));
        Assert.Equal("TUN adapter",Observe(TunCoreIpv6Configuration.Configured,current with { Status = OperationalStatus.Down }));
        Assert.Equal("TUN IPv4 address",Observe(TunCoreIpv6Configuration.Configured,current with { Ipv4Index = 0 }));
        Assert.Equal("TUN IPv6 address",Observe(TunCoreIpv6Configuration.Configured,current with { Ipv6Index = 0 }));
        Assert.Equal("TUN IPv4 address",Observe(TunCoreIpv6Configuration.Configured,current with { Addresses = [Address("198.19.64.1",18), current.Addresses[1]] }));
        Assert.Equal("TUN IPv6 address",Observe(TunCoreIpv6Configuration.Configured,current with { Addresses = [current.Addresses[0], Address("fd57:6561:7665:1::1",64)] }));
        Assert.Equal("TUN IPv6 address",Observe(TunCoreIpv6Configuration.Configured,current with { Addresses = [current.Addresses[0], Address("fd57:6561:7665:1::1%7",126)] }));
        Assert.Equal("TUN IPv4 address",Observe(TunCoreIpv6Configuration.Configured,current with { Addresses = [current.Addresses[0], current.Addresses[0], current.Addresses[1]] }));
        Assert.Equal("TUN configuration",Observe((TunCoreIpv6Configuration)(-1),current));
        Assert.Equal("TUN configuration",Observe((TunCoreIpv6Configuration)999,current));
    }
    [Fact]
    public void ReobservedAdapterMustBeSameOwnerAndIndexesEvenWithIdenticalConfiguredAddresses()
    {
        var original=Actual();
        TunAdapterIdentity? Proof(TunAdapter adapter)
        {
            Assert.Equal("",TunReadiness.MatchAdapter(Plan(),TunCoreIpv6Configuration.Configured,[adapter],out var proof));
            Assert.NotNull(proof);
            return proof;
        }
        var first=Proof(original);
        Assert.True(TunReadiness.SameIdentity(first,Proof(original)));
        Assert.False(TunReadiness.SameIdentity(first,Proof(original with { Id="replacement" })));
        Assert.False(TunReadiness.SameIdentity(first,Proof(original with { Ipv4Index=8 })));
        Assert.False(TunReadiness.SameIdentity(first,Proof(original with { Ipv6Index=10 })));
        Assert.False(TunReadiness.SameIdentity(first,null));
        Assert.False(TunReadiness.SameIdentity(null,null));
        Assert.Equal("TUN adapter",TunReadiness.MatchAdapter(Plan(),TunCoreIpv6Configuration.Configured,[original with { Id="" }],out var missing));
        Assert.Null(missing);
    }
    [Theory]
    [InlineData(DuplicateAddressDetectionState.Invalid)]
    [InlineData(DuplicateAddressDetectionState.Tentative)]
    [InlineData(DuplicateAddressDetectionState.Duplicate)]
    [InlineData(DuplicateAddressDetectionState.Deprecated)]
    public void NonPreferredOrPendingDadStateDoesNotCertifyEitherFamily(DuplicateAddressDetectionState dad)
    {
        var actual = Actual();
        Assert.Equal("TUN IPv4 address",Observe(TunCoreIpv6Configuration.Configured,actual with { Addresses = [actual.Addresses[0] with { DadState = dad },actual.Addresses[1]] }));
        Assert.Equal("TUN IPv6 address",Observe(TunCoreIpv6Configuration.Configured,actual with { Addresses = [actual.Addresses[0],actual.Addresses[1] with { DadState = dad }] }));
        Assert.Equal("",Observe(TunCoreIpv6Configuration.Configured,actual)); // recovery within original deadline is permitted
    }
    [Fact]
    public async Task BrokerUsesExistingStrictWireSlotMatchingRequestedFamilyAndLegacyUnknown()
    {
        Assert.Equal(TunIpv6Readiness.Unknown,TunReadiness.ParseCapability(null,true));
        Assert.Equal(TunIpv6Readiness.Unknown,TunReadiness.ParseCapability(["traffic-totals-v1"],true));
        Assert.Null(TunReadiness.ParseCapability(["tun-ipv6-address-ready-v1"],false));
        Assert.Null(TunReadiness.ParseCapability(["tun-ipv6-disabled-v1"],true));
        Assert.Null(TunReadiness.ParseCapability(["tun-ipv6-address-ready-v1","tun-ipv6-address-ready-v1"],true));
        Assert.Null(TunReadiness.ParseCapability(["tun-ipv6-address-ready-v1","tun-ipv6-unavailable-v1"],true));
        Assert.Null(TunReadiness.ParseCapability(["tun-ipv6-future"],true));
        foreach (var state in new[] { TunIpv6Readiness.NotRequested,TunIpv6Readiness.NotConfigured,TunIpv6Readiness.AddressReady })
        {
            var requested=state!=TunIpv6Readiness.NotRequested;
            var reply=new BrokerReply(1,Runtime:new BrokerRuntimeInfo(31301,requested,new Dictionary<string,int>()),
                Addresses:["traffic-totals-v1",TunReadiness.Capability(state)],Ready:true);
            using var stream=new MemoryStream();
            await BrokerWire.WriteAsync(stream,reply,CancellationToken.None);stream.Position=0;
            var decoded=await BrokerWire.ReadAsync<BrokerReply>(stream,CancellationToken.None);
            Assert.NotNull(decoded); Assert.Equal(requested,decoded.Runtime!.Ipv6Enabled);
            Assert.Equal(state,TunReadiness.ParseCapability(decoded.Addresses,requested));
        }
    }
    [Fact]
    public void UnavailableAndUnknownHaveDistinctLocalizedStatusWithoutInternetClaim()
    {
        Assert.Equal("IPv6 TUN unavailable; check system IPv6 and reconnect",L.Translate("IPv6 TUN 不可用，检查系统 IPv6 后重连","en"));
        Assert.Equal("IPv6 TUN status unconfirmed",L.Translate("IPv6 TUN 状态未确认","en"));
        Assert.Equal("IPv6 TUN unavailable",L.Translate("IPv6 TUN 不可用","en"));
        Assert.Equal(L.T("IPv6 TUN 不可用"),TunReadiness.StatusLabel(TunIpv6Readiness.NotConfigured));
        Assert.Equal(L.T("IPv6 TUN 状态未确认"),TunReadiness.StatusLabel(TunIpv6Readiness.Unknown));
        Assert.Empty(TunReadiness.StatusLabel(TunIpv6Readiness.AddressReady));
        Assert.Empty(TunReadiness.StatusSuffix(TunIpv6Readiness.AddressReady));
        Assert.Empty(TunReadiness.StatusSuffix(TunIpv6Readiness.NotRequested));
    }
    private sealed class SyntheticReply(string json) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            Assert.Equal("http://127.0.0.1:31302/configs",request.RequestUri!.AbsoluteUri);
            Assert.Equal("Bearer",request.Headers.Authorization!.Scheme);
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content=new StringContent(json, Encoding.UTF8, "application/json") });
        }
    }
}
