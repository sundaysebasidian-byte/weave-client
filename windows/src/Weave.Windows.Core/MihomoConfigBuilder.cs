using System.Text;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;

namespace Weave.Windows.Core;

public sealed class MihomoConfigBuilder
{
    internal const string NodeHealthCheckUrl = "https://www.gstatic.com/generate_204";
    internal const string NodeHealthExpectedStatus = "204";
    private const int AutomaticHealthIntervalSeconds = 180;

    public RuntimeBundle Build(
        IReadOnlyCollection<SubscriptionRecord> subscriptions,
        IReadOnlyCollection<WindowsAppRoute> routes,
        string? selectedSubscriptionId,
        string? selectedNodeId,
        WindowsNetworkOptions options,
        string runtimeDirectory)
    {
        ValidateDnsOptions(options);
        if (options.RoutingMode == RoutingMode.Direct) { _ = DefaultNodeSubset.Validate(null,null,options); return BuildDirect(options, runtimeDirectory); }
        var activeRoutes = options.RoutingMode == RoutingMode.Rule ? routes : Array.Empty<WindowsAppRoute>();
        var namedDefault=NamedExitGroupGraph.SelectedGroup(selectedSubscriptionId);
        var named=NamedExitGroupGraph.ForConnection(subscriptions,activeRoutes,selectedSubscriptionId,options);
        if (namedDefault is not null && (selectedNodeId is not null || ProxyChain.Enabled(options) || options.DefaultGroupNodeIds.Count>0))
            throw new InvalidDataException(L.T("自定义策略组不能同时选择固定节点、链式代理或默认自动子集。"));
        var usable = RequiredSubscriptions(subscriptions, activeRoutes, selectedSubscriptionId, options);
        if (usable.Count == 0)
        {
            throw new InvalidDataException(L.T("没有可用订阅，请先导入 Clash/Mihomo 节点"));
        }

        var byId = usable.ToDictionary(item => item.Id, StringComparer.Ordinal);
        SubscriptionRecord selectedSubscription;
        if (namedDefault is not null) selectedSubscription=usable.First(record=>named.RequiredSubscriptions.Contains(record.Id,StringComparer.Ordinal));
        else if (selectedSubscriptionId is null || !byId.TryGetValue(selectedSubscriptionId, out selectedSubscription!))
            throw new InvalidDataException(L.T("请先选择订阅"));

        if (selectedNodeId is not null && selectedSubscription.Nodes.All(node => node.Id != selectedNodeId))
        {
            throw new InvalidDataException(L.T("所选节点已不存在，请重新选择"));
        }

        var subset = DefaultNodeSubset.Validate(selectedSubscription, selectedNodeId, options);
        if (Directory.Exists(runtimeDirectory))
            throw new InvalidDataException(L.T("运行目录已存在，请使用新的会话目录"));
        if (usable.Any(item => !System.Text.RegularExpressions.Regex.IsMatch(item.Id, "^[a-zA-Z0-9_-]{1,80}$")))
            throw new InvalidDataException(L.T("订阅标识无效"));
        // Validate every provider before creating any runtime files, including persisted
        // records that did not pass through this version of the import UI.
        ProxyProviderSecurity.CheckTotalSize(usable);
        var providers = usable.ToDictionary(item => item.Id, ProxyProviderSecurity.Validate, StringComparer.Ordinal);
        var mixedPort = LocalMixedPort.Select();
        var controllerPort = AvailablePort(mixedPort);
        var readinessListenPort = AvailablePort(mixedPort, controllerPort);
        var readinessTargetPort = AvailablePort(mixedPort, controllerPort, readinessListenPort);
        var secret = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));

        // Check the whole configuration before persisting any credential-bearing
        // provider snippets; stale routes or invalid options leave no partial session.
        var yaml = BuildYamlWithAddresses(usable, byId, activeRoutes, selectedSubscription, selectedNodeId, options, mixedPort, controllerPort, secret, out var addressSpace,named,namedDefault)
            + ReadinessTunnel(readinessListenPort, readinessTargetPort);

        var providersDirectory = Path.Combine(runtimeDirectory, "providers");
        Directory.CreateDirectory(providersDirectory);
        if (options.ChinaDirect && options.RoutingMode == RoutingMode.Rule)
        {
            foreach (var file in new[] { "GeoIP.dat", "GeoSite.dat" })
            {
                var source = Path.Combine(options.GeoDataDirectory ?? "", file);
                if (!File.Exists(source)) throw new InvalidDataException(L.T("国内直连规则库缺失，请重新安装完整发行包"));
                var expected = file == "GeoIP.dat" ? "1e49d985b16d13f3407d43582af64e0431c76e204a97460e5a8f859537687d13"
                    : "b2c9500f8e3403126a99f47bd9a5bced435c04316823b914bab6d5ee639e8cb7";
                // Verify the exact bytes that the core will open, not a prior read of its source.
                var target = Path.Combine(runtimeDirectory, file);
                File.Copy(source, target);
                using var staged = File.OpenRead(target);
                if (!Convert.ToHexString(SHA256.HashData(staged)).Equals(expected, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidDataException(L.T("国内直连规则库完整性校验失败，请重新安装完整发行包"));
            }
        }
        foreach (var subscription in usable)
        {
            var providerPath = Path.Combine(providersDirectory, ProviderFileName(subscription));
            File.WriteAllText(providerPath, providers[subscription.Id], new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
        }

        var configPath = Path.Combine(runtimeDirectory, "config.yaml");
        File.WriteAllText(configPath, yaml, new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
        var requiredSelections = new Dictionary<string, string>
        {
            ["DEFAULT"] = namedDefault is not null ? NamedExitGroupGraph.RuntimeGroup(namedDefault) : ProxyChain.Enabled(options) ? "WEAVE-CHAIN" : subset.Length > 0 ? DefaultNodeSubset.GroupName : selectedNodeId is null ? AutomaticGroup(selectedSubscription) : FixedGroup(selectedSubscription, selectedNodeId),
        };
        var targets = Targets(activeRoutes, options).Where(target => target.Kind == RouteKind.FixedNode).ToList();
        if (selectedNodeId is not null) targets.Add(RouteTarget.Fixed(selectedSubscription.Id, selectedNodeId));
        foreach (var target in targets)
        {
            var subscription = byId[target.SubscriptionId!];
            var node = subscription.Nodes.First(item => item.Id == target.NodeId);
            requiredSelections[FixedGroup(subscription, node.Id)] = NodePrefix(subscription.Id) + node.RawName;
        }
        var orderedMembers=new Dictionary<string,string[]>(StringComparer.Ordinal);
        foreach(var leaf in named.Leaves)
        {
            var raw=NodePrefix(leaf.SubscriptionId)+leaf.RawName;
            requiredSelections.Add(leaf.RuntimeName,raw);
            orderedMembers.Add(leaf.RuntimeName,[raw]);
        }
        foreach(var group in named.Groups)
        {
            orderedMembers.Add(group.RuntimeName,group.Members);
            if(group.RequiredSelection is { } exact) requiredSelections.Add(group.RuntimeName,exact);
        }
        if(namedDefault is not null)orderedMembers.Add("DEFAULT",[NamedExitGroupGraph.RuntimeGroup(namedDefault)]);
        // ProxyProviderSecurity validated the named transport nodes against their source above.
        var proxyLeaves = usable.SelectMany(s => s.Nodes.Select(n => NodePrefix(s.Id) + n.RawName)).ToHashSet(StringComparer.Ordinal);
        if (ProxyChain.Enabled(options)) proxyLeaves.Add("WEAVE-CHAIN-EXIT");
        if (ProxyChain.Enabled(options)) requiredSelections["WEAVE-CHAIN"] = "WEAVE-CHAIN-EXIT";
        return new RuntimeBundle
        {
            Directory = runtimeDirectory,
            ConfigPath = configPath,
            MixedPort = mixedPort,
            ControllerPort = controllerPort,
            ControllerSecret = secret,
            ReadinessListenPort = readinessListenPort,
            ReadinessTargetPort = readinessTargetPort,
            RequiresTun = options.EnableTun, TunAddresses = addressSpace,
            ProviderNodeCounts = usable.ToDictionary(ProviderName, subscription => subscription.Nodes.Count),
            RequiredSelections = requiredSelections,
            RequiredGroupMembers = subset.Length == 0 ? new Dictionary<string,string[]>() : new Dictionary<string,string[]>
            { [DefaultNodeSubset.GroupName] = subset.Select(n=>NodePrefix(selectedSubscription.Id)+n.RawName).ToArray() },
            ProxyTrafficLeaves = proxyLeaves,
            RequiredOrderedGroupMembers=orderedMembers,
            DefaultAutomaticExit = namedDefault is null && selectedNodeId is null && !ProxyChain.Enabled(options)
                ? DefaultAutomaticExit.Capture(selectedSubscription, usable, subset) : null,
        };
    }

    internal static List<SubscriptionRecord> RequiredSubscriptions(IEnumerable<SubscriptionRecord> subscriptions,
        IEnumerable<WindowsAppRoute> activeRoutes, string? selectedSubscriptionId, WindowsNetworkOptions options)
    {
        if (options.RoutingMode == RoutingMode.Direct) return [];
        var all=subscriptions as IReadOnlyCollection<SubscriptionRecord> ?? subscriptions.ToArray();
        var routeSnapshot=activeRoutes as IReadOnlyCollection<WindowsAppRoute> ?? activeRoutes.ToArray();
        var named=NamedExitGroupGraph.ForConnection(all,routeSnapshot,selectedSubscriptionId,options);
        var requiredIds = Targets(routeSnapshot, options).Select(target => target.SubscriptionId).Where(id => id is not null).ToHashSet();
        requiredIds.UnionWith(named.RequiredSubscriptions);
        requiredIds.Add(selectedSubscriptionId);
        var shared = Targets(routeSnapshot, options).Where(target => target.IsShared).ToArray();
        if (ProxyChain.Enabled(options)) requiredIds.Add(options.ChainEntrySubscriptionId);
        return all.Where(item => item.Nodes.Count > 0 && (requiredIds.Contains(item.Id) || shared.Any(target => item.Nodes.Any(target.Accepts)))).ToList();
    }

    // Rules only count in rule mode, for apps as for groups of websites.
    private static IEnumerable<RouteTarget> Targets(IEnumerable<WindowsAppRoute> activeRoutes, WindowsNetworkOptions options) =>
        activeRoutes.Select(route => route.Target).Concat(options.RoutingMode == RoutingMode.Rule ? options.Services.Select(route => route.Target) : []);

    private static string BuildYaml(
        IReadOnlyList<SubscriptionRecord> subscriptions,
        IReadOnlyDictionary<string, SubscriptionRecord> byId,
        IReadOnlyCollection<WindowsAppRoute> routes,
        SubscriptionRecord selectedSubscription,
        string? selectedNodeId,
        WindowsNetworkOptions options, int mixedPort, int controllerPort, string secret) =>
        BuildYamlWithAddresses(subscriptions, byId, routes, selectedSubscription, selectedNodeId, options, mixedPort, controllerPort, secret, out _);

    private static string BuildYamlWithAddresses(
        IReadOnlyList<SubscriptionRecord> subscriptions,
        IReadOnlyDictionary<string, SubscriptionRecord> byId,
        IReadOnlyCollection<WindowsAppRoute> routes,
        SubscriptionRecord selectedSubscription,
        string? selectedNodeId,
        WindowsNetworkOptions options, int mixedPort, int controllerPort, string secret,
        out TunAddressSpace? addressSpace, NamedExitRuntimePlan? namedPlan=null, string? namedDefault=null)
    {
        var named=namedPlan ?? new NamedExitRuntimePlan([],[]);
        var namedIds=named.Groups.Select(g=>g.Id).ToHashSet(StringComparer.Ordinal);
        var subset = DefaultNodeSubset.Validate(selectedSubscription, selectedNodeId, options);
        var selectedGroup = namedDefault is not null ? NamedExitGroupGraph.RuntimeGroup(namedDefault) : ProxyChain.Enabled(options) ? "WEAVE-CHAIN" : subset.Length > 0 ? DefaultNodeSubset.GroupName : selectedNodeId is null
            ? AutomaticGroup(selectedSubscription)
            : FixedGroup(selectedSubscription, selectedNodeId);
        var builder = new StringBuilder();
        addressSpace = AppendNetworkSettings(builder, options, mixedPort, controllerPort, secret);
        AppendSniffer(builder);

        // DIRECT is built into Mihomo; redefining it is a duplicate-name error.
        if (ProxyChain.Enabled(options)) builder.AppendLine(ProxyChain.Build(byId, selectedSubscription, selectedNodeId, options));
        // Mihomo v1.19.30 ignores an identical group test URL registered on
        // an already configured provider. A disabled provider then has interval
        // zero, so its automatic group has no initial/periodic health schedule.
        // Enable the existing lazy schedule only for actual automatic routes,
        // not for fixed/chain-only providers.
        var automatic = Targets(routes, options).Where(target => target.Kind == RouteKind.Automatic)
            .Select(target => target.SubscriptionId).ToHashSet(StringComparer.Ordinal);
        if (namedDefault is null && selectedNodeId is null && !ProxyChain.Enabled(options)) automatic.Add(selectedSubscription.Id);
        if (automatic.Contains(RouteTarget.AllSubscriptions)) automatic.UnionWith(subscriptions.Select(subscription => subscription.Id));
        builder.AppendLine("proxy-providers:");
        foreach (var subscription in subscriptions)
        {
            builder.AppendLine($"  {YamlString(ProviderName(subscription))}:");
            builder.AppendLine("    type: file");
            builder.AppendLine($"    path: {YamlString($"providers/{ProviderFileName(subscription)}")}");
            builder.AppendLine("    override:");
            builder.AppendLine($"      additional-prefix: {YamlString(NodePrefix(subscription.Id))}");
            builder.AppendLine("    health-check:");
            var activeAutomatic = automatic.Contains(subscription.Id);
            builder.AppendLine($"      enable: {(activeAutomatic ? "true" : "false")}");
            builder.AppendLine("      lazy: true");
            builder.AppendLine($"      url: {NodeHealthCheckUrl}");
            builder.AppendLine($"      interval: {(activeAutomatic ? AutomaticHealthIntervalSeconds : 300)}");
            builder.AppendLine($"      expected-status: {YamlString(NodeHealthExpectedStatus)}");
        }

        builder.AppendLine("proxy-groups:");
        if (ProxyChain.Enabled(options))
        {
            builder.AppendLine("  - name: WEAVE-CHAIN");
            builder.AppendLine("    type: select");
            builder.AppendLine("    proxies: [WEAVE-CHAIN-EXIT]");
        }
        foreach (var (id, words) in subscriptions.Select(subscription => (subscription.Id, Words: (string?)null))
            .Concat(Targets(routes, options).Where(target => target.Kind == RouteKind.Automatic && (target.Words is not null || target.IsShared))
                .Select(target => (target.SubscriptionId!, target.Words)).Distinct()))
        {
            var shared = id == RouteTarget.AllSubscriptions;
            var filter = words is null ? null : $"(?i)^{(shared ? NodePrefix("[^:]+") : RegexEscape(NodePrefix(id)))}.*({string.Join('|', words.Split(", ").Select(RegexEscape))})";
            AppendAutomatic(AutomaticGroup(id, words), shared ? subscriptions : [byId[id]], filter);
        }
        if (subset.Length > 0)
        {
            // A different name, so app/site rules referencing the ordinary
            // automatic group retain their original membership and strategy.
            var exact = "^(" + string.Join('|', subset.Select(n=>RegexEscape(NodePrefix(selectedSubscription.Id)+n.RawName))) + ")$";
            AppendAutomatic(DefaultNodeSubset.GroupName, [selectedSubscription], exact);
        }

        void AppendAutomatic(string name, IEnumerable<SubscriptionRecord> providers, string? filter)
        {
            builder.AppendLine($"  - name: {YamlString(name)}");
            builder.AppendLine("    type: " + options.AutomaticStrategy switch
            {
                AutomaticStrategy.Failover => "fallback",
                AutomaticStrategy.LoadBalance => "load-balance",
                _ => "url-test",
            });
            builder.AppendLine("    use:");
            foreach (var subscription in providers) builder.AppendLine($"      - {YamlString(ProviderName(subscription))}");
            if (filter is not null) builder.AppendLine($"    filter: {YamlString(filter)}");
            builder.AppendLine($"    url: {NodeHealthCheckUrl}");
            builder.AppendLine($"    interval: {AutomaticHealthIntervalSeconds}");
            builder.AppendLine($"    expected-status: {YamlString(NodeHealthExpectedStatus)}");
            builder.AppendLine("    lazy: true");
            if (options.AutomaticStrategy == AutomaticStrategy.LoadBalance) builder.AppendLine("    strategy: consistent-hashing");
            if (options.AutomaticStrategy == AutomaticStrategy.LowestLatency) builder.AppendLine("    tolerance: 50");
            builder.AppendLine("    timeout: 5000");
            builder.AppendLine("    max-failed-times: 2");
        }

        var fixedTargets = Targets(routes, options)
            .Where(target => target.Kind == RouteKind.FixedNode)
            .ToList();
        if (selectedNodeId is not null)
        {
            fixedTargets.Add(RouteTarget.Fixed(selectedSubscription.Id, selectedNodeId));
        }

        fixedTargets = fixedTargets
            .GroupBy(target => $"{target.SubscriptionId}:{target.NodeId}", StringComparer.Ordinal)
            .Select(group => group.First())
            .ToList();
        foreach (var target in fixedTargets)
        {
            var targetSubscription = target.SubscriptionId is not null && byId.TryGetValue(target.SubscriptionId, out var candidate)
                ? candidate
                : throw new InvalidDataException(L.T("应用分流引用的订阅不存在"));
            var targetNodeId = target.NodeId ?? throw new InvalidDataException(L.T("应用分流没有指定节点"));
            var node = targetSubscription.Nodes.FirstOrDefault(item => item.Id == targetNodeId)
                ?? throw new InvalidDataException(L.T("应用分流引用的节点不存在"));
            builder.AppendLine($"  - name: {YamlString(FixedGroup(targetSubscription, targetNodeId))}");
            builder.AppendLine("    type: select");
            builder.AppendLine("    use:");
            builder.AppendLine($"      - {YamlString(ProviderName(targetSubscription))}");
            builder.AppendLine($"    filter: {YamlString($"^{RegexEscape(NodePrefix(targetSubscription.Id) + node.RawName)}$")}");
        }

        foreach(var leaf in named.Leaves)
        {
            builder.AppendLine($"  - name: {YamlString(leaf.RuntimeName)}");
            builder.AppendLine("    type: select");
            builder.AppendLine("    use:");
            builder.AppendLine($"      - {YamlString(ProviderName(byId[leaf.SubscriptionId]))}");
            builder.AppendLine($"    filter: {YamlString($"^{RegexEscape(NodePrefix(leaf.SubscriptionId)+leaf.RawName)}$")}");
        }
        foreach(var group in named.Groups)
        {
            builder.AppendLine($"  - name: {YamlString(group.RuntimeName)}");
            builder.AppendLine("    type: "+(group.Strategy switch
            {
                NamedExitStrategy.Select=>"select", NamedExitStrategy.Latency=>"url-test",
                NamedExitStrategy.Failover=>"fallback",NamedExitStrategy.LoadBalance=>"load-balance",
                _=>throw new InvalidDataException("Invalid named strategy")
            }));
            builder.AppendLine("    proxies:");
            foreach(var member in group.Members)builder.AppendLine($"      - {YamlString(member)}");
            if(group.Strategy!=NamedExitStrategy.Select)
            {
                builder.AppendLine($"    url: {NodeHealthCheckUrl}");
                builder.AppendLine($"    interval: {AutomaticHealthIntervalSeconds}");
                builder.AppendLine($"    expected-status: {YamlString(NodeHealthExpectedStatus)}");
                builder.AppendLine("    lazy: true");
                if(group.Strategy==NamedExitStrategy.LoadBalance)builder.AppendLine("    strategy: consistent-hashing");
                if(group.Strategy==NamedExitStrategy.Latency)builder.AppendLine("    tolerance: 50");
                builder.AppendLine("    timeout: 5000");
                builder.AppendLine("    max-failed-times: 2");
            }
        }
        builder.AppendLine("  - name: DEFAULT");
        builder.AppendLine("    type: select");
        builder.AppendLine("    proxies:");
        builder.AppendLine($"      - {YamlString(selectedGroup)}");
        foreach (var subscription in subscriptions.Where(item => namedDefault is null && item.Id != selectedSubscription.Id))
        {
            builder.AppendLine($"      - {YamlString(AutomaticGroup(subscription))}");
        }

        if (options.RoutingMode == RoutingMode.Rule) ServiceRoutes.AppendProviders(builder, options.Services);
        builder.AppendLine("rules:");
        if (options.BlockUdpStun)
        {
            builder.AppendLine("  - DST-PORT,3478-3479,REJECT");
            builder.AppendLine("  - DST-PORT,19302-19309,REJECT");
        }
        if (options.RoutingMode == RoutingMode.Rule)
        {
            // An explicit executable should win over a generic rule for every
            // process with that filename. Other custom rules keep their old priority.
            foreach (var rule in options.DomainRules.Where(rule => rule.Kind == "PROCESS-PATH"))
                builder.AppendLine($"  - {YamlString(rule.Compile())}");
            foreach (var rule in ProcessRuleCompiler.Compile(routes, byId,namedIds))
                builder.AppendLine($"  - {YamlString(rule)}");
            foreach (var rule in options.DomainRules.Where(rule => rule.Kind != "PROCESS-PATH")) builder.AppendLine($"  - {YamlString(rule.Compile())}");
            foreach (var rule in ServiceRoutes.Rules(options.Services, byId,namedIds)) builder.AppendLine($"  - {YamlString(rule)}");
            foreach (var network in LocalNetworks)
                builder.AppendLine($"  - {(network.Contains(':') ? "IP-CIDR6" : "IP-CIDR")},{network},DIRECT,no-resolve");
            if (options.ChinaDirect)
            {
                builder.AppendLine("  - GEOSITE,cn,DIRECT");
                builder.AppendLine("  - GEOIP,cn,DIRECT");
            }
        }
        builder.AppendLine(options.RoutingMode == RoutingMode.Direct ? "  - MATCH,DIRECT" : "  - MATCH,DEFAULT");
        return builder.ToString();
    }

    // Loopback, private, link-local and multicast ranges never belong on a remote node.
    private static readonly string[] LocalNetworks =
    [
        "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4",
        "255.255.255.255/32", "::1/128", "fc00::/7", "fe80::/10", "ff00::/8",
    ];

    // Windows compares the answers for its own connectivity test names with fixed addresses. A
    // fake address there makes the taskbar report "no internet" and Store apps stay offline.
    private static readonly string[] RealAddressNames =
    [
        "*.lan", "*.local", "*.home.arpa", "localhost", "+.msftconnecttest.com", "+.msftncsi.com", "time.windows.com",
    ];

    // Apps that resolve names themselves (their own DoH, a cached address) reach the core as a bare
    // address. The sniffed host lets domain rules apply; the destination itself is never replaced.
    private static void AppendSniffer(StringBuilder builder)
    {
        builder.AppendLine("sniffer:");
        builder.AppendLine("  enable: true");
        builder.AppendLine("  force-dns-mapping: false");
        builder.AppendLine("  parse-pure-ip: true");
        builder.AppendLine("  override-destination: false");
        builder.AppendLine("  sniff:");
        builder.AppendLine("    TLS:");
        builder.AppendLine("      ports: [443, 8443]");
        builder.AppendLine("    HTTP:");
        builder.AppendLine("      ports: [80, 8080-8880]");
        builder.AppendLine("    QUIC:");
        builder.AppendLine("      ports: [443, 8443]");
    }

    private static TunAddressSpace? AppendNetworkSettings(StringBuilder builder, WindowsNetworkOptions options, int mixedPort, int controllerPort, string secret)
    {
        var addressSpace = options.EnableTun ? TunAddressSpace.Current(options.Ipv6Enabled) : null;
        builder.AppendLine($"mixed-port: {mixedPort}");
        builder.AppendLine("bind-address: 127.0.0.1");
        builder.AppendLine($"external-controller: 127.0.0.1:{controllerPort}");
        builder.AppendLine($"secret: {YamlString(secret)}");
        builder.AppendLine("allow-lan: false");
        // Use explicit terminal rules so global mode cannot accidentally select built-in DIRECT.
        builder.AppendLine("mode: rule");
        builder.AppendLine("log-level: warning");
        builder.AppendLine($"ipv6: {options.Ipv6Enabled.ToString().ToLowerInvariant()}");
        builder.AppendLine("find-process-mode: strict");
        builder.AppendLine("unified-delay: true");
        builder.AppendLine("tcp-concurrent: true");
        builder.AppendLine("geodata-mode: true");
        builder.AppendLine("geo-auto-update: false");
        builder.AppendLine("profile:");
        builder.AppendLine("  store-selected: false");

        if (options.EnableTun)
        {
            builder.AppendLine("tun:");
            builder.AppendLine("  enable: true");
            builder.AppendLine("  device: WeaveTun");
            if (options.Ipv6Enabled) builder.AppendLine($"  inet6-address: ['{addressSpace!.Ipv6Address}']");
            builder.AppendLine("  stack: mixed");
            builder.AppendLine("  mtu: 1500");
            builder.AppendLine("  auto-route: true");
            builder.AppendLine("  auto-detect-interface: true");
            builder.AppendLine("  strict-route: true");
            builder.AppendLine("  dns-hijack:");
            builder.AppendLine("    - any:53");
            builder.AppendLine("    - tcp://any:53");
        }

        builder.AppendLine("dns:");
        builder.AppendLine("  enable: true");
        builder.AppendLine($"  ipv6: {options.Ipv6Enabled.ToString().ToLowerInvariant()}");
        builder.AppendLine("  enhanced-mode: fake-ip");
        builder.AppendLine($"  fake-ip-range: {addressSpace?.FakeIpv4Range ?? "198.18.0.1/16"}");
        // Bootstrap must not depend on the proxy it is trying to resolve, or on a
        // content-filtering resolver that can block the node's own hostname.
        var bootstrap = DnsBootstrap.Endpoints(options.DnsBootstrap, options.CustomBootstrapDns);
        builder.AppendLine($"  default-nameserver: [{string.Join(", ", bootstrap.Select(YamlString))}]");
        builder.AppendLine("  respect-rules: true");
        builder.AppendLine("  fake-ip-filter:");
        foreach (var name in RealAddressNames) builder.AppendLine($"    - {YamlString(name)}");
        builder.AppendLine("  nameserver:");
        foreach (var endpoint in DnsEndpoints(options))
        {
            builder.AppendLine($"    - {YamlString(endpoint)}");
        }

        var names = NameRules.Parse(options.NameRulesText);
        if (names.Resolvers.Count > 0)
        {
            builder.AppendLine("  nameserver-policy:");
            foreach (var (name, resolver) in names.Resolvers) builder.AppendLine($"    {YamlString(name)}: {YamlString(resolver)}");
        }
        builder.AppendLine("  proxy-server-nameserver:");
        foreach (var endpoint in bootstrap) builder.AppendLine($"    - {YamlString(endpoint)}");
        if (names.Hosts.Count > 0)
        {
            builder.AppendLine("hosts:");
            foreach (var (name, addresses) in names.Hosts) builder.AppendLine($"  {YamlString(name)}: [{string.Join(", ", addresses.Select(YamlString))}]");
        }
        return addressSpace;
    }

    private static RuntimeBundle BuildDirect(WindowsNetworkOptions options, string directory)
    {
        if (Directory.Exists(directory)) throw new InvalidDataException(L.T("运行目录已存在"));
        var mixedPort = LocalMixedPort.Select();
        var controllerPort = AvailablePort(mixedPort);
        var readinessListenPort = AvailablePort(mixedPort, controllerPort);
        var readinessTargetPort = AvailablePort(mixedPort, controllerPort, readinessListenPort);
        var secret = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
        var builder = new StringBuilder();
        var addressSpace = AppendNetworkSettings(builder, options, mixedPort, controllerPort, secret);
        builder.AppendLine("rules:");
        if (options.BlockUdpStun)
        {
            builder.AppendLine("  - DST-PORT,3478-3479,REJECT");
            builder.AppendLine("  - DST-PORT,19302-19309,REJECT");
        }
        builder.AppendLine("  - MATCH,DIRECT");
        builder.Append(ReadinessTunnel(readinessListenPort, readinessTargetPort));
        Directory.CreateDirectory(directory);
        var path = Path.Combine(directory, "config.yaml");
        File.WriteAllText(path, builder.ToString(), new UTF8Encoding(false));
        return new RuntimeBundle { Directory = directory, ConfigPath = path, MixedPort = mixedPort,
            ControllerPort = controllerPort, ControllerSecret = secret, RequiresTun = options.EnableTun, TunAddresses = addressSpace,
            ReadinessListenPort = readinessListenPort, ReadinessTargetPort = readinessTargetPort };
    }

    internal static bool IsSupportedCustomDnsEndpoint(string? text)
    {
        // Mihomo treats literal fragments as proxy/interface parameters and drops
        // URL queries from its HTTPS/TLS DNS endpoint. Reject unsupported syntax,
        // rather than silently altering it or allowing mode-dependent routing.
        if (text is not { Length: > 0 and <= 2048 } ||
            !text.Equals(text.Trim(), StringComparison.Ordinal) || text.Any(char.IsControl) ||
            text.Contains('#') || text.Contains('?') ||
            !Uri.TryCreate(text, UriKind.Absolute, out var endpoint) ||
            endpoint.Scheme is not ("https" or "tls") || string.IsNullOrEmpty(endpoint.Host) ||
            endpoint.UserInfo.Length != 0 || endpoint.Fragment.Length != 0 || endpoint.Query.Length != 0)
            return false;

        // Uri may repair malformed percent escapes but the pinned core parses the raw text.
        for (var i = 0; i < text.Length; i++)
        {
            if (text[i] != '%') continue;
            if (i + 2 >= text.Length || !char.IsAsciiHexDigit(text[i + 1]) || !char.IsAsciiHexDigit(text[i + 2]))
                return false;
            i += 2;
        }

        // Uri can normalize away invalid raw suffixes such as "[::1]foo".
        // Examine the actual authority passed to Mihomo, never the path.
        var authority = text.IndexOf("://", StringComparison.Ordinal);
        if (authority < 0) return false;
        var hostStart = authority + 3;
        var path = text.IndexOf('/', hostStart);
        var rawAuthority = text.AsSpan(hostStart, (path < 0 ? text.Length : path) - hostStart);
        if (rawAuthority.IsEmpty || rawAuthority.Contains('@') || rawAuthority.Contains('\\'))
            return false;
        if (rawAuthority[0] == '[')
        {
            var close = rawAuthority.IndexOf(']');
            if (close <= 1 || !IsSupportedRawDnsIpv6Literal(rawAuthority[1..close]))
                return false;
            var suffix = rawAuthority[(close + 1)..];
            if (!suffix.IsEmpty &&
                (suffix[0] != ':' || suffix.Length == 1 ||
                 !ushort.TryParse(suffix[1..], System.Globalization.NumberStyles.None,
                     System.Globalization.CultureInfo.InvariantCulture, out _)))
                return false;
        }
        else if (rawAuthority.Contains('[') || rawAuthority.Contains(']'))
            return false;

        if (endpoint.Scheme != "tls") return true;
        if (endpoint.AbsolutePath is not ("" or "/")) return false;
        // Also reject non-root raw paths that Uri might normalize to "/".
        return path < 0 || path == text.Length - 1;
    }

    private static bool IsSupportedRawDnsIpv6Literal(ReadOnlySpan<char> literal)
    {
        // Uri may treat an arbitrary '%' as a scope delimiter and discard the
        // raw zone text. The actual core uses Go's net/url, then netip and
        // SplitHostPort. Only RFC 6874's literal %25 starts the URI zone.
        var zoneStart = literal.IndexOf("%25", StringComparison.Ordinal);
        var address = zoneStart < 0 ? literal : literal[..zoneStart];
        foreach (var c in address)
            if (!char.IsAsciiHexDigit(c) && c is not (':' or '.')) return false;
        if (!System.Net.IPAddress.TryParse(address, out var ip) ||
            ip.AddressFamily != System.Net.Sockets.AddressFamily.InterNetworkV6)
            return false;

        // Go's netip rejects embedded dotted IPv4 octets with leading zeros,
        // even when Uri and IPAddress accept that normalized IPv6 address.
        if (address.Contains('.'))
        {
            var octets = address[(address.LastIndexOf(':') + 1)..];
            var count = 0;
            while (true)
            {
                var dot = octets.IndexOf('.');
                var part = dot < 0 ? octets : octets[..dot];
                if (part.IsEmpty || part.Length > 3 ||
                    (part.Length > 1 && part[0] == '0') ||
                    !byte.TryParse(part, System.Globalization.NumberStyles.None,
                        System.Globalization.CultureInfo.InvariantCulture, out _))
                    return false;
                count++;
                if (dot < 0) break;
                octets = octets[(dot + 1)..];
            }
            if (count != 4) return false;
        }

        if (zoneStart < 0) return true;
        var zone = literal[(zoneStart + 3)..];
        if (zone.IsEmpty) return false;
        for (var i = 0; i < zone.Length; i++)
        {
            var c = zone[i];
            if (c == '%')
            {
                // Unlike escaped DNS path bytes, Go's encodeZone accepts only
                // %25, %20, or unescaped ASCII host bytes. Escaped non-ASCII
                // is invalid; raw non-ASCII zone characters stay permitted.
                if (i + 2 >= zone.Length ||
                    !byte.TryParse(zone.Slice(i + 1, 2), System.Globalization.NumberStyles.AllowHexSpecifier,
                        System.Globalization.CultureInfo.InvariantCulture, out var decoded) ||
                    (decoded != '%' && decoded != ' ' && !IsRawDnsZoneAscii((char)decoded)))
                    return false;
                i += 2;
            }
            else if (c < 128 && !IsRawDnsZoneAscii(c))
                return false;
        }
        return true;
    }

    private static bool IsRawDnsZoneAscii(char c) =>
        char.IsAsciiLetterOrDigit(c) ||
        // Go's encodeHost/encodeZone host punctuation, excluding brackets:
        // decoded or nested brackets fail the core's SplitHostPort/parseHost.
        c is '!' or '$' or '&' or '\'' or '(' or ')' or '*' or '+' or ',' or ';' or '=' or ':' or '<' or '>' or '"' or '-' or '_' or '.' or '~';

    internal static void ValidateDnsOptions(WindowsNetworkOptions options)
    {
        if (options.DnsProfile == DnsProfile.Custom && !IsSupportedCustomDnsEndpoint(options.CustomDnsEndpoint))
            throw new InvalidDataException(L.T("自订 DNS 必须是有效的 HTTPS 或 TLS 地址"));
        _ = DnsBootstrap.Endpoints(options.DnsBootstrap, options.CustomBootstrapDns);
    }

    private static IEnumerable<string> DnsEndpoints(WindowsNetworkOptions options)
    {
        ValidateDnsOptions(options);
        return options.DnsProfile switch
        {
            DnsProfile.AdBlock => new[] { "https://dns.adguard-dns.com/dns-query" },
            DnsProfile.Family => new[] { "https://family.adguard-dns.com/dns-query" },
            DnsProfile.Custom => new[] { options.CustomDnsEndpoint! },
            _ => new[] { "https://dns.alidns.com/dns-query", "https://doh.pub/dns-query" },
        };
    }

    private static string ReadinessTunnel(int listenPort, int targetPort) =>
        // A fixed loopback target tests the normal forwarding pipeline without DNS,
        // an external health service, or any exception to the user's routing rules.
        $"tunnels:\n  - network: [tcp]\n    address: 127.0.0.1:{listenPort}\n    target: 127.0.0.1:{targetPort}\n    proxy: DIRECT\n";

    private static int AvailablePort(params int[] excluded)
    {
        while (true)
        {
            using var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            var port = ((IPEndPoint)listener.LocalEndpoint).Port;
            if (!excluded.Contains(port)) return port;
        }
    }

    private static string ProviderName(SubscriptionRecord subscription) => $"provider-{subscription.Id}";
    public static string NodePrefix(string subscriptionId) => $"weave-{subscriptionId}::";

    private static string ProviderFileName(SubscriptionRecord subscription) => $"{ProviderName(subscription)}.yaml";

    internal static string AutomaticGroup(SubscriptionRecord subscription) => AutomaticGroup(subscription.Id, null);
    internal static string AutomaticGroup(string subscriptionId, string? words) =>
        $"sub-{subscriptionId}-auto" + (words is null ? "" : "-" + SubscriptionImporter.Hash(words)[..12]);

    private static string FixedGroup(SubscriptionRecord subscription, string nodeId) => $"node-{subscription.Id}-{nodeId}";

    private static string RegexEscape(string value)
    {
        const string meta = @"\.^$|?*+()[]{}";
        var builder = new StringBuilder();
        foreach (var character in value)
        {
            // Mihomo splits a filter into several expressions at every backtick.
            if (character == '`')
            {
                builder.Append(@"\x60");
                continue;
            }

            if (meta.IndexOf(character) >= 0)
            {
                builder.Append('\\');
            }

            builder.Append(character);
        }

        return builder.ToString();
    }

    private static string YamlString(string value) => $"'{value.Replace("'", "''", StringComparison.Ordinal)}'";
}
