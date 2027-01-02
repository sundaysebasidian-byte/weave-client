using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text;
using System.Text.RegularExpressions;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>What a connection uses after the nodes that the core refuses were taken out.</summary>
internal sealed record ScreenedConnection(SubscriptionRecord[] Subscriptions, WindowsAppRoute[] Routes, WindowsNetworkOptions Options,
    IReadOnlyList<string> ExcludedNodes, IReadOnlyDictionary<string, int> ExcludedCounts)
{
    /// <summary>The rest of the app compares a session with the saved subscription, so the excluded nodes count again.</summary>
    internal IReadOnlyDictionary<string, int> SavedCounts(IReadOnlyDictionary<string, int> running) =>
        ExcludedCounts.Count == 0 ? running : running.ToDictionary(pair => pair.Key, pair => pair.Value + ExcludedCounts.GetValueOrDefault(pair.Key));

    /// <summary>Null when every node is in use.</summary>
    internal string? Notice => ExcludedNodes.Count switch
    {
        0 => null,
        <= 3 => L.F($"内核不支持这些节点，本次未使用：{string.Join(L.T("、"), ExcludedNodes)}"),
        _ => L.F($"内核不支持 {ExcludedNodes.Count} 个节点，本次未使用：{string.Join(L.T("、"), ExcludedNodes.Take(3))} 等"),
    };
}

/// <summary>
/// The core loads a subscription as a whole: one node that it refuses leaves the group without any node, and
/// the connection never becomes ready. So every subscription is checked once before it is used.
/// </summary>
internal sealed partial class CoreNodeScreen
{
    private const int MaxChecks = 200;
    private readonly ConcurrentDictionary<string, string[]> _refused = new(StringComparer.Ordinal);
    // A null output used to mean both actual success and a timed-out check.
    // Inconclusive screening may still defer to whole-config validation, but
    // must never persist as evidence about the provider for the next attempt.
    internal readonly record struct CheckResult(bool Accepted, string? Rejection);
    internal Func<string, string, string, CancellationToken, Task<CheckResult>> TestCheckAsync { get; init; } = RunAsync;
    private readonly record struct ScreenResult(string[] Refused, bool Complete);

    /// <param name="executable">Without a core only the options are checked.</param>
    /// <param name="reserveSession">Creates a private folder; the checked file contains credentials.</param>
    internal async Task<ScreenedConnection> ApplyAsync(string? executable, Func<RuntimeSession> reserveSession,
        SubscriptionRecord[] subscriptions, WindowsAppRoute[] routes, string? subscriptionId, string? nodeId,
        WindowsNetworkOptions options, CancellationToken token)
    {
        var activeRoutes = options.RoutingMode == RoutingMode.Rule ? routes : [];
        var required = MihomoConfigBuilder.RequiredSubscriptions(subscriptions, activeRoutes, subscriptionId, options);
        var usable = new Dictionary<string, SubscriptionRecord>(StringComparer.Ordinal);
        var excluded = new List<string>();
        var counts = new Dictionary<string, int>(StringComparer.Ordinal);
        foreach (var record in required)
        {
            token.ThrowIfCancellationRequested();
            var screened = await ScreenAsync(record, executable, reserveSession, token).ConfigureAwait(false);
            usable[record.Id] = screened;
            if (screened.Nodes.Count == record.Nodes.Count) continue;
            var kept = screened.Nodes.Select(node => node.Id).ToHashSet(StringComparer.Ordinal);
            var gone = record.Nodes.Where(node => !kept.Contains(node.Id)).ToList();
            excluded.AddRange(gone.Select(node => node.Name));
            counts["provider-" + record.Id] = gone.Count;
            RequireChosen(record, screened, record.Id == subscriptionId, nodeId);
            if (ProxyChain.Enabled(options) && record.Id == options.ChainEntrySubscriptionId) RequireChosen(record, screened, true, options.ChainEntryNodeId);
        }
        if (excluded.Count == 0 && usable.All(pair => ReferenceEquals(pair.Value, required.First(item => item.Id == pair.Key))))
            return new(subscriptions, routes, options, [], counts);
        // A rule whose exit is gone blocks its app. Any other exit would be a silent change of route.
        bool Gone(RouteTarget target) => target.IsShared ? !usable.Values.Any(record => record.Nodes.Any(target.Accepts)) && required.Any(record => record.Nodes.Any(target.Accepts)) : target.SubscriptionId is { } id && usable.TryGetValue(id, out var record) &&
            (record.Nodes.Count == 0 || !record.Nodes.Any(target.Accepts) && required.First(item => item.Id == id).Nodes.Any(target.Accepts) || target.Kind == RouteKind.FixedNode && record.Nodes.All(node => node.Id != target.NodeId) &&
                required.First(item => item.Id == id).Nodes.Any(node => node.Id == target.NodeId));
        return new(subscriptions.Select(item => usable.GetValueOrDefault(item.Id, item)).Where(item => item.Nodes.Count > 0).ToArray(),
            routes.Select(route => !Gone(route.Target) ? route : new WindowsAppRoute
                { ProcessName = route.ProcessName, DisplayName = route.DisplayName, Target = RouteTarget.Block() }).ToArray(),
            options with { Services = options.Services.Select(route => !Gone(route.Target) ? route : route with { Target = RouteTarget.Block() }).ToArray() }, excluded, counts);
    }

    private static void RequireChosen(SubscriptionRecord saved, SubscriptionRecord screened, bool chosen, string? nodeId)
    {
        if (!chosen) return;
        if (screened.Nodes.Count == 0) throw new InvalidDataException(L.F($"内核不支持“{saved.Name}”里的所有节点，请更新订阅或换一份。"));
        if (nodeId is not null && screened.Nodes.All(node => node.Id != nodeId) && saved.Nodes.FirstOrDefault(node => node.Id == nodeId) is { } node)
            throw new InvalidDataException(L.F($"内核不支持节点“{node.Name}”，请选择其他节点。"));
    }

    private async Task<SubscriptionRecord> ScreenAsync(SubscriptionRecord record, string? executable, Func<RuntimeSession> reserveSession, CancellationToken token)
    {
        ProxyProviderSecurity.CheckTotalSize([record]);
        var root = ClashPayloadParser.Read(record.ProviderYaml);
        if (ClashPayloadParser.Find(root, "proxies") is not YamlSequenceNode sequence || sequence.Children.Count != record.Nodes.Count) return record;
        var rows = sequence.Children.Select((node, index) => (Node: node as YamlMappingNode, Saved: record.Nodes[index])).ToList();
        if (rows.Any(row => row.Node is null || ClashPayloadParser.Scalar(row.Node, "name") != row.Saved.RawName)) return record;
        var before = Write(rows.Select(row => row.Node!));
        rows.RemoveAll(row => ProxyProviderSecurity.Prune(row.Node!) is not null);
        string? screenedYaml = null;
        if (executable is not null && rows.Count > 0)
        {
            // A different executable must not inherit another core's screening.
            // Whole-config validation is still authoritative on every start.
            var file = new FileInfo(executable);
            var identity = file.Exists ? $"{file.FullName}\0{file.Length}\0{file.LastWriteTimeUtc.Ticks}" : executable;
            // The key, first check, and (when no node was removed) final output
            // use the same pruned bytes. The original before/after comparison
            // still detects ignored-option pruning even when no node is refused.
            var prunedYaml = Write(rows.Select(row => row.Node!));
            var key = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(Encoding.UTF8.GetBytes(identity + "\0" + prunedYaml)));
            if (!_refused.TryGetValue(key, out var refused))
            {
                var checkedNodes = await AskCoreAsync(executable, reserveSession, rows.Select(row => row.Node!).ToList(), prunedYaml, token).ConfigureAwait(false);
                refused = checkedNodes.Refused;
                if (checkedNodes.Complete)
                {
                    if (_refused.Count > 256) _refused.Clear();
                    _refused[key] = refused;
                }
            }
            if (refused.Length == 0)
                screenedYaml = prunedYaml;
            else
            {
                var refusedNames = refused.ToHashSet(StringComparer.Ordinal);
                if (rows.RemoveAll(row => refusedNames.Contains(row.Saved.RawName)) == 0)
                    screenedYaml = prunedYaml;
            }
        }
        var after = screenedYaml ?? Write(rows.Select(row => row.Node!));
        if (after == before) return record;
        return new()
        {
            Id = record.Id, Name = record.Name, Source = record.Source, Payload = "", UpdatedAt = record.UpdatedAt,
            ProviderYaml = after, Nodes = rows.Select(row => row.Saved).ToList(),
        };
    }

    private static string Write(IEnumerable<YamlMappingNode> nodes)
    {
        using var writer = new StringWriter();
        new YamlStream(new YamlDocument(new YamlMappingNode(new YamlScalarNode("proxies"), new YamlSequenceNode(nodes)))).Save(writer, assignAnchors: false);
        return writer.ToString();
    }

    [GeneratedRegex("proxy ([0-9]+): ")]
    private static partial Regex RefusedNode();

    // The core stops at the first node it refuses and names its position, so the rest is checked again from there.
    private async Task<ScreenResult> AskCoreAsync(string executable, Func<RuntimeSession> reserveSession, List<YamlMappingNode> nodes, string firstConfig, CancellationToken token)
    {
        var refused = new List<string>();
        var complete = false;
        using var session = reserveSession();
        try
        {
            Directory.CreateDirectory(session.DirectoryPath);
            var path = Path.Combine(session.DirectoryPath, "config.yaml");
            for (int start = 0, checks = 0; start < nodes.Count && checks < MaxChecks; checks++)
            {
                await File.WriteAllTextAsync(path, start == 0 ? firstConfig : Write(nodes.Skip(start)), new UTF8Encoding(false), token).ConfigureAwait(false);
                var outcome = await TestCheckAsync(executable, session.DirectoryPath, path, token).ConfigureAwait(false);
                if (outcome.Accepted) { complete = true; break; }
                // Unrecognised errors, a timed-out subprocess, malformed index,
                // or the bounded check limit: retain only explicit rejections
                // in this attempt. The full configuration still has to pass.
                if (outcome.Rejection is not { } output) break;
                var match = RefusedNode().Match(output);
                if (!match.Success || !int.TryParse(match.Groups[1].Value,
                    System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out var relative) ||
                    relative < 0 || relative >= nodes.Count - start) break;
                var index = start + relative;
                refused.Add(ClashPayloadParser.Scalar(nodes[index], "name")!);
                start = index + 1;
                if (start == nodes.Count) complete = true;
            }
        }
        finally { await session.CleanupAfterCoreExitAsync().ConfigureAwait(false); }
        return new(refused.ToArray(), complete);
    }

    /// <summary>Actual zero exit, explicit rejection text, or inconclusive.</summary>
    private static async Task<CheckResult> RunAsync(string executable, string directory, string path, CancellationToken token)
    {
        var start = new ProcessStartInfo(executable)
        {
            WorkingDirectory = directory, UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true,
        };
        foreach (var argument in new[] { "-t", "-d", directory, "-f", path }) start.ArgumentList.Add(argument);
        using var process = Process.Start(start) ?? throw new IOException(L.T("无法启动 Mihomo 配置检查"));
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(10));
        try
        {
            var output = process.StandardOutput.ReadToEndAsync(timeout.Token);
            var errors = process.StandardError.ReadToEndAsync(timeout.Token);
            await process.WaitForExitAsync(timeout.Token).ConfigureAwait(false);
            var text = await output.ConfigureAwait(false) + await errors.ConfigureAwait(false);
            return process.ExitCode == 0 ? new(true, null) : new(false, text);
        }
        catch (OperationCanceledException)
        {
            try { process.Kill(entireProcessTree: true); } catch (InvalidOperationException) { }
            using var exit = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            await process.WaitForExitAsync(exit.Token).ConfigureAwait(false);
            token.ThrowIfCancellationRequested();
            return new(false, null);
        }
    }
}
