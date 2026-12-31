using System.Text;
using System.Text.Json;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core.Tests;

public sealed class NodeImportTests
{
    private static string Root
    {
        get
        {
            var path = AppContext.BaseDirectory;
            while (!Directory.Exists(Path.Combine(path, "windows"))) path = Directory.GetParent(path)!.FullName;
            return path;
        }
    }

    private static SubscriptionRecord Import(string payload)
    {
        using var importer = new SubscriptionImporter();
        return importer.ImportText("fixture", "inline://fixture", payload);
    }

    private static YamlMappingNode FirstNode(SubscriptionRecord record) =>
        (YamlMappingNode)((YamlSequenceNode)ClashPayloadParser.Find(ClashPayloadParser.Read(record.ProviderYaml), "proxies")!).Children[0];

    private static string Base64(string text) => Convert.ToBase64String(Encoding.UTF8.GetBytes(text));

    [Fact]
    public void AShareLinkDescribesTheWholeNodeOrThereIsNone()
    {
        using var corpus = JsonDocument.Parse(File.ReadAllText(Path.Combine(Root, "macos/Tests/WeaveImportTests/Fixtures/corpus.json")));
        var written = 0;
        var without = new List<string>();
        foreach (var item in corpus.RootElement.EnumerateArray())
        {
            SubscriptionRecord record;
            try { record = Import(item.GetProperty("input").GetString()!); }
            catch (InvalidDataException) { continue; }
            if (ShareLinkWriter.Write(record, record.Nodes[0]) is not { } link) { without.Add(record.Nodes[0].Protocol + ": " + item.GetProperty("title").GetString()); continue; }
            written++;
            var copy = Import(link);
            Assert.Equal(record.Nodes[0].Name, Assert.Single(copy.Nodes).Name);
            Assert.Equal(record.Nodes[0].Protocol, copy.Nodes[0].Protocol);
        }
        Assert.True(written >= 60, written + " links; none for\n" + string.Join('\n', without));

        // A setting that no link carries.
        var pinned = Import("proxies: [{name: a, type: trojan, server: a.example, port: 443, password: x, ss-opts: {enabled: true, method: aes-128-gcm, password: y}}]");
        Assert.Null(ShareLinkWriter.Write(pinned, pinned.Nodes[0]));
    }

    // Every case comes from the Android app's conversion corpus, so all platforms read the same input into the same node.
    [Fact]
    public async Task TheSharedCorpusBecomesTheSameNodesAndTheCoreAcceptsThem()
    {
        using var corpus = JsonDocument.Parse(File.ReadAllText(Path.Combine(Root, "macos/Tests/WeaveImportTests/Fixtures/corpus.json")));
        var problems = new List<string>();
        var accepted = new List<SubscriptionRecord>();
        foreach (var item in corpus.RootElement.EnumerateArray())
        {
            var title = item.GetProperty("title").GetString()!;
            var fields = item.GetProperty("fields");
            // Newer protocols of the Android core, which the bundled Windows core or its option table does not cover.
            var unavailable = fields.TryGetProperty("type", out var type) && type.GetString() is "openvpn" or "tailscale" or "masque" ||
                fields.EnumerateObject().Any(field => field.Name == "dialer-proxy" && field.Value.ValueKind != JsonValueKind.Null);
            SubscriptionRecord record;
            try { record = Import(item.GetProperty("input").GetString()!); }
            catch (InvalidDataException error)
            {
                if (!unavailable) problems.Add($"{title}: {error.Message}");
                continue;
            }
            if (unavailable) { problems.Add($"{title}: imported although it cannot work"); continue; }
            if (record.Nodes.Count != 1 || record.Skipped.Count != 0) problems.Add($"{title}: {record.Nodes.Count} nodes, {record.Skipped.Count} skipped");
            var node = FirstNode(record);
            foreach (var field in fields.EnumerateObject())
            {
                YamlNode? actual = node;
                foreach (var key in field.Name.Split('.')) actual = actual is YamlMappingNode map ? ClashPayloadParser.Find(map, key) : null;
                if (!Matches(actual, field.Value)) problems.Add($"{title}: {field.Name} is {actual} instead of {field.Value}");
            }
            accepted.Add(record);
        }
        Assert.True(problems.Count == 0, string.Join('\n', problems));
        Assert.True(accepted.Count > 80);

        if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
        var folder = Path.Combine(Path.GetTempPath(), "weave-corpus-" + Guid.NewGuid().ToString("N"));
        try
        {
            var all = Import("proxies:\n" + string.Concat(accepted.Select((record, index) =>
            {
                var node = FirstNode(record);
                node.Children[new YamlScalarNode("name")] = new YamlScalarNode($"case {index}");
                return "- " + JsonSerializer.Serialize(ToObject(node)) + "\n";
            })));
            var screened = await new CoreNodeScreen().ApplyAsync(executable, () => RuntimeSession.Reserve(folder), [all], [], all.Id, null, new(), default);
            Assert.True(screened.ExcludedNodes.Count == 0, "Refused by the core: " + string.Join(", ", screened.ExcludedNodes));
        }
        finally { await NativeSessionCleanup.DeleteAsync(folder); }
    }

    private static object? ToObject(YamlNode node) => node switch
    {
        YamlMappingNode map => map.Children.ToDictionary(pair => ((YamlScalarNode)pair.Key).Value!, pair => ToObject(pair.Value)),
        YamlSequenceNode list => list.Children.Select(ToObject).ToList(),
        YamlScalarNode { Style: YamlDotNet.Core.ScalarStyle.Plain or YamlDotNet.Core.ScalarStyle.Any } scalar when bool.TryParse(scalar.Value, out var flag) => flag,
        YamlScalarNode { Style: YamlDotNet.Core.ScalarStyle.Plain or YamlDotNet.Core.ScalarStyle.Any } scalar when long.TryParse(scalar.Value, out var number) => number,
        YamlScalarNode scalar => scalar.Value,
        _ => throw new InvalidOperationException(),
    };

    private static bool Matches(YamlNode? actual, JsonElement expected) => expected.ValueKind switch
    {
        JsonValueKind.Null => actual is null,
        JsonValueKind.Object => actual is YamlMappingNode map && expected.EnumerateObject().All(pair => Matches(ClashPayloadParser.Find(map, pair.Name), pair.Value)),
        JsonValueKind.Array => actual is YamlSequenceNode list && list.Children.Count == expected.GetArrayLength() &&
            list.Children.Zip(expected.EnumerateArray()).All(pair => Matches(pair.First, pair.Second)),
        JsonValueKind.True => actual is YamlScalarNode { Value: "true" },
        JsonValueKind.False => actual is YamlScalarNode { Value: "false" },
        JsonValueKind.Number => actual is YamlScalarNode number && number.Value == expected.GetRawText(),
        _ => actual is YamlScalarNode text && text.Value == expected.GetString(),
    };

    [Fact]
    public void OneBadLineDoesNotCostTheOthers()
    {
        var record = Import($"""
            STATUS=1 GB / 100 GB
            # comment
            trojan://pw@edge.example:443#good
            future://edge.example:443#future
            trojan://edge.example:443#no%20password
            vless://00000000-0000-4000-8000-000000000001@edge.example:443?type=quic#quic
            ss://{Base64("aes-128-gcm:pw")}@edge.example:443?plugin=unknown#plugin
            a line with a secret
            vmess://%%%
            """);
        Assert.Equal(["good"], record.Nodes.Select(node => node.RawName));
        Assert.Equal([("future", SkipReason.Protocol), ("no password", SkipReason.Incomplete), ("quic", SkipReason.Option),
            ("plugin", SkipReason.Option), (null, SkipReason.Malformed), ("vmess 节点", SkipReason.Malformed)],
            record.Skipped.Select(item => (item.Name, item.Reason)));
    }

    [Fact]
    public void ClashEntriesAreJudgedOneByOneAndRepeatedNamesNumbered()
    {
        var record = Import("""
            proxies:
              - {name: same, type: SS, server: a.example, port: 443, cipher: aes-128-gcm, password: pw, interface-name: Ethernet, routing-mark: 5, future-option: 1}
              - {name: same, type: ss, server: b.example, port: 443, cipher: aes-128-gcm, password: pw}
              - {name: same (2), type: ss, server: c.example, port: 443, cipher: aes-128-gcm, password: pw}
              - {name: tuic, type: tuic, server: d.example, port: 443, uuid: 00000000-0000-4000-8000-000000000001, password: pw, udp: true, alpn: h3}
              - {type: ss, server: e.example, port: 443}
              - {name: chained, type: http, server: f.example, port: 443, dialer-proxy: same}
              - {name: unknown, type: future, server: g.example, port: 443}
              - {name: no port, type: http, server: h.example}
              - {name: file, type: http, server: i.example, port: 443, certificate: client.pem}
              - just text
            """);
        Assert.Equal(["same", "same (3)", "same (2)", "tuic"], record.Nodes.Select(node => node.RawName));
        Assert.Equal([(null, SkipReason.Incomplete), ("chained", SkipReason.Option), ("unknown", SkipReason.Protocol),
            ("no port", SkipReason.Incomplete), ("file", SkipReason.Option), (null, SkipReason.Malformed)],
            record.Skipped.Select(item => (item.Name, item.Reason)));
        foreach (var gone in new[] { "interface-name", "routing-mark", "future-option", "dialer-proxy", "client.pem" }) Assert.DoesNotContain(gone, record.ProviderYaml);
        ProxyProviderSecurity.Validate(record);
    }

    [Fact]
    public void ASubscriptionWithoutUsableNodesSaysWhyWithoutQuotingIt()
    {
        var error = Assert.Throws<InvalidDataException>(() => Import("trojan://edge.example:443#one\nfuture://secret@edge.example:443#two\nfuture://secret@edge.example:443#three"));
        Assert.DoesNotContain("secret", error.Message);
        Assert.Contains("3", error.Message);
        Assert.Contains(L.T("协议不受支持"), error.Message);
        Assert.Contains("网页", Assert.Throws<InvalidDataException>(() => Import("<!DOCTYPE html><html></html>")).Message);
        Assert.Throws<InvalidDataException>(() => Import("https://example.com/subscribe"));
    }

    [Fact]
    public void ListsMayBeEncodedTwiceAndJoinedOnOneLine()
    {
        var list = "trojan://pw@a.example:443#n trojan://pw@b.example:443#n\r\ntrojan://pw@c.example:443#a b";
        Assert.Equal(["n", "n (2)", "a b"], Import(Base64(Base64(list))).Nodes.Select(node => node.RawName));
        Assert.Equal("edge", Assert.Single(Import(Base64("proxies: [{name: edge, type: http, server: a.example, port: 80}]")).Nodes).RawName);
    }

    [Fact]
    public void ProviderRulesApplyLikeInTheCore()
    {
        var record = Import("""
            proxy-providers:
              a:
                type: inline
                filter: "(?i)us`HK"
                exclude-filter: old
                exclude-type: http
                override: {additional-prefix: "A ", proxy-name: [{pattern: "HK-(\\d+)", target: "Hong Kong $1"}], udp: true}
                payload:
                  - {name: HK-1, type: socks5, server: a.example, port: 1080}
                  - {name: US-1, type: socks5, server: b.example, port: 1080}
                  - {name: US-old, type: socks5, server: c.example, port: 1080}
                  - {name: JP-1, type: socks5, server: d.example, port: 1080}
                  - {name: HK-2, type: http, server: e.example, port: 1080}
            """);
        Assert.Equal(["A US-1", "A Hong Kong 1"], record.Nodes.Select(node => node.RawName));
        Assert.Equal("true", ClashPayloadParser.Scalar(FirstNode(record), "udp"));
    }

    [Theory]
    [InlineData("443", 443)]
    [InlineData("5000-6000", 5000)]
    [InlineData("443,5000-6000", 443)]
    [InlineData("6000-5000", null)]
    [InlineData("443,", null)]
    [InlineData("0", null)]
    [InlineData("+443", null)]
    public void HoppingPortsAreReadExactly(string text, int? first) => Assert.Equal(first, ShareLinkReader.FirstHoppingPort(text));
}
