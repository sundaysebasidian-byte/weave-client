using System.Net;
using System.Reflection;
using System.Text.Json;
using Xunit.Abstractions;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core.Tests;

public sealed class AutomaticHealthCheckConfigurationTests(ITestOutputHelper output)
{
    private const string Url = "https://www.gstatic.com/generate_204";

    // The real private config generator (before any socket reservations or writes).
    // No Build(), actual network, Mihomo process or OS setting is touched.
    private static YamlMappingNode SyntheticYaml(SubscriptionRecord[] subscriptions,
        WindowsAppRoute[] routes, SubscriptionRecord selected, string? node, WindowsNetworkOptions options)
    {
        var active = options.RoutingMode == RoutingMode.Rule ? routes : [];
        var usable = MihomoConfigBuilder.RequiredSubscriptions(subscriptions, active, selected.Id, options);
        var byId = usable.ToDictionary(x => x.Id, StringComparer.Ordinal);
        var method = typeof(MihomoConfigBuilder).GetMethod("BuildYaml", BindingFlags.Static | BindingFlags.NonPublic)!;
        var config = Assert.IsType<string>(method.Invoke(null, [usable, byId, active, selected, node, options, 30101, 30102, "synthetic"]));
        var yaml = new YamlStream();
        yaml.Load(new StringReader(config));
        return Assert.IsType<YamlMappingNode>(yaml.Documents.Single().RootNode);
    }

    private static string? Scalar(YamlMappingNode node, string field) =>
        node.Children.TryGetValue(new YamlScalarNode(field), out var value) ? Assert.IsType<YamlScalarNode>(value).Value : null;
    private static YamlMappingNode Map(YamlMappingNode node, string field) =>
        Assert.IsType<YamlMappingNode>(node.Children[new YamlScalarNode(field)]);
    private static YamlMappingNode Group(YamlMappingNode root, string name) =>
        Assert.IsType<YamlSequenceNode>(root.Children[new YamlScalarNode("proxy-groups")]).Children
            .OfType<YamlMappingNode>().Single(row => Scalar(row, "name") == name);
    private static WindowsAppRoute Rule(string exe, RouteTarget target) => new() { ProcessName = exe, DisplayName = exe, Target = target };

    private sealed record HealthRow(string Provider, bool ExpectedAuto, string? Enable, string? ProviderLazy,
        string? ProviderUrl, string? ProviderInterval, string? ProviderExpectedStatus,
        string? GroupLazy, string? GroupUrl, string? GroupInterval, string? GroupExpectedStatus);

    [Theory]
    [InlineData("automatic-default")]
    [InlineData("global-fixed-ignores-rule")]
    [InlineData("rule-fixed-auto-other")]
    [InlineData("rule-auto-fixed-other")]
    [InlineData("rule-fixed-auto-same")]
    [InlineData("chain-only")]
    [InlineData("chain-and-auto-route")]
    [InlineData("fixed-direct-block-routes")]
    public void OnlyActuallyUsedAutomaticProvidersGetSameStrictHealthSchedule(string scenario)
    {
        using var importer = new SubscriptionImporter();
        var records = new[] { "A", "B", "C" }.Select((name, index) => importer.ImportText(name, "inline://fixture-" + name,
            $"proxies:\n- {{name: node-{name}, type: http, server: 192.0.2.{10+index}, port: 8443}}\n")).ToArray();
        var a = records[0]; var b = records[1]; var c = records[2];
        string? selected = a.Nodes[0].Id;
        WindowsAppRoute[] routes = [];
        var mode = RoutingMode.Rule; string? chainSubscription = null, chainNode = null;
        string[] activeProviders = ["A"];
        string[] autoProviders = [];
        string defaultGroup = $"node-{a.Id}-{a.Nodes[0].Id}";
        switch (scenario)
        {
            case "automatic-default":
                mode = RoutingMode.Global; selected = null; autoProviders = ["A"]; defaultGroup = $"sub-{a.Id}-auto"; break;
            case "global-fixed-ignores-rule":
                mode = RoutingMode.Global; routes = [Rule("fixture.exe", RouteTarget.Automatic(b.Id))]; break;
            case "rule-fixed-auto-other":
                routes = [Rule("fixture.exe", RouteTarget.Automatic(b.Id))]; activeProviders = ["A","B"]; autoProviders = ["B"]; break;
            case "rule-auto-fixed-other":
                selected = null; routes = [Rule("fixture.exe", RouteTarget.Fixed(b.Id,b.Nodes[0].Id))];
                activeProviders = ["A","B"]; autoProviders = ["A"]; defaultGroup = $"sub-{a.Id}-auto"; break;
            case "rule-fixed-auto-same":
                routes = [Rule("fixture.exe", RouteTarget.Automatic(a.Id))]; autoProviders = ["A"]; break;
            case "chain-only":
                chainSubscription = b.Id; chainNode = b.Nodes[0].Id;
                activeProviders = ["A","B"]; defaultGroup = "WEAVE-CHAIN"; break;
            case "chain-and-auto-route":
                chainSubscription = b.Id; chainNode = b.Nodes[0].Id;
                routes = [Rule("fixture.exe", RouteTarget.Automatic(c.Id))]; activeProviders = ["A","B","C"]; autoProviders = ["C"]; defaultGroup = "WEAVE-CHAIN"; break;
            case "fixed-direct-block-routes":
                routes = [Rule("fixture.exe", RouteTarget.Direct()), Rule("other.exe", RouteTarget.Block())]; break;
            default: throw new ArgumentException();
        }
        var options = new WindowsNetworkOptions { EnableTun = false, Ipv6Enabled = false, RoutingMode = mode, ChinaDirect = false, ChainEntrySubscriptionId = chainSubscription, ChainEntryNodeId = chainNode };
        var root = SyntheticYaml(records,routes,a,selected,options);
        var providers = Map(root,"proxy-providers");
        var rows = records.Where(r => providers.Children.ContainsKey(new YamlScalarNode("provider-"+r.Id))).Select(r =>
        {
            var health = Map(Map(providers,"provider-"+r.Id),"health-check");
            var auto = Group(root,$"sub-{r.Id}-auto");
            var use=Assert.IsType<YamlSequenceNode>(auto.Children[new YamlScalarNode("use")]);
            Assert.Equal("provider-"+r.Id,Assert.IsType<YamlScalarNode>(Assert.Single(use.Children)).Value);
            return new HealthRow(r.Name,autoProviders.Contains(r.Name),Scalar(health,"enable"),Scalar(health,"lazy"),
                Scalar(health,"url"),Scalar(health,"interval"),Scalar(health,"expected-status"),
                Scalar(auto,"lazy"),Scalar(auto,"url"),Scalar(auto,"interval"),Scalar(auto,"expected-status"));
        }).ToArray();
        var primary = Assert.IsType<YamlSequenceNode>(Group(root,"DEFAULT").Children[new YamlScalarNode("proxies")]);
        Assert.Equal(defaultGroup,Assert.IsType<YamlScalarNode>(primary.Children[0]).Value);
        output.WriteLine("WEAVE_AUTO_HEALTH_CONFIG "+JsonSerializer.Serialize(new { Scenario=scenario, Rows=rows }));
        Assert.Equal(activeProviders, rows.Select(r=>r.Provider));
        foreach (var row in rows)
        {
            Assert.Equal(row.ExpectedAuto?"true":"false",row.Enable);
            Assert.Equal("true",row.ProviderLazy);
            Assert.Equal(Url,row.ProviderUrl);
            Assert.Equal(row.ExpectedAuto?"180":"300",row.ProviderInterval);
            Assert.Equal("204",row.ProviderExpectedStatus);
            Assert.Equal("true",row.GroupLazy);
            Assert.Equal(Url,row.GroupUrl);
            Assert.Equal("180",row.GroupInterval);
            Assert.Equal("204",row.GroupExpectedStatus);
        }
    }

    private sealed class ReplyHandler(int status) : HttpMessageHandler
    {
        public Uri? Target { get; private set; }
        public int Count { get; private set; }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken token)
        {
            Target=request.RequestUri;
            Count++;
            return Task.FromResult(new HttpResponseMessage((HttpStatusCode)status) { Content=new StringContent("{\"delay\":42}") });
        }
    }

    [Theory]
    [InlineData(200,42)]
    [InlineData(503,null)]
    public async Task ManualProbeUsesSameStrictStatusForTheSharedCoreCacheButRemainsLatencyOnly(int status,int? latency)
    {
        using var handler = new ReplyHandler(status);
        using var controller = new MihomoController(new RuntimeBundle { Directory="", ConfigPath="", MixedPort=30101,
            ControllerPort=30102, ControllerSecret="synthetic" },handler);
        Assert.Equal(latency,await controller.ProbeNodeAsync("fixture/A",CancellationToken.None));
        Assert.Equal(1,handler.Count); var uri=Assert.IsType<Uri>(handler.Target);
        var query=uri.Query.TrimStart('?').Split('&').Select(row=>row.Split('=',2))
            .ToDictionary(row=>row[0],row=>Uri.UnescapeDataString(row[1]));
        output.WriteLine("WEAVE_MANUAL_PROBE_QUERY "+JsonSerializer.Serialize(query));
        Assert.Equal("5000",query["timeout"]);
        Assert.Equal(Url,query["url"]);
        Assert.Equal("204",query.GetValueOrDefault("expected"));
        Assert.Equal(3,query.Count);
        // A positive returned delay is not proof that the HEAD response met 204:
        // pinned core's route handler returns elapsed delay on HTTP mismatch.
    }
}
