using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using YamlDotNet.Core;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

public sealed class SubscriptionImporter : IDisposable
{
    internal const int MaxBytes = 5 * 1024 * 1024;
    private readonly HttpClient _http;
    private readonly bool _ownsClient;
    private readonly Func<string, CancellationToken, Task<IPAddress[]>> _resolveHost;
    public SubscriptionImporter(HttpClient? httpClient = null,
        Func<string, CancellationToken, Task<IPAddress[]>>? resolveHost = null)
    {
        _resolveHost = resolveHost ?? ((host, token) => Dns.GetHostAddressesAsync(host, token));
        _ownsClient = httpClient is null;
        _http = httpClient ?? new HttpClient(new SocketsHttpHandler
        {
            UseProxy = false, UseCookies = false, AllowAutoRedirect = false, MaxResponseHeadersLength = 64,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate,
            ConnectTimeout = TimeSpan.FromSeconds(15),
            ConnectCallback = ConnectPublicAsync,
        }) { Timeout = Timeout.InfiniteTimeSpan };
    }

    public SubscriptionRecord ImportText(string name, string source, string payload, SubscriptionOptions? options = null)
    {
        if (string.IsNullOrWhiteSpace(payload) || Encoding.UTF8.GetByteCount(payload) > MaxBytes)
            throw new InvalidDataException(L.T("订阅为空或超过 5 MiB"));
        var (clash, other) = NodeDocuments.Read(payload);
        if (other is not null) return MakeRecord(name, source, other.Nodes, other.Skipped, options);
        var root = ClashPayloadParser.Read(clash!);
        var nodes = ReadInlineNodes(root);
        foreach (var provider in Providers(root))
        {
            if (ClashPayloadParser.Scalar(provider, "type") != "inline" ||
                ClashPayloadParser.Find(provider, "payload") is not YamlSequenceNode embedded)
                throw new InvalidDataException(L.T("配置含外部节点提供器。请导入 HTTPS 订阅链接，或从原客户端导出包含全部节点的配置。"));
            foreach (var node in new ProviderRules(provider).Apply(embedded.Children)) nodes.Add(node);
        }
        return MakeRecord(name, source, nodes, options: options);
    }

    public async Task<SubscriptionRecord> ImportUrlAsync(string name, string source, CancellationToken cancellationToken = default, SubscriptionOptions? options = null)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(60));
        var link = SubscriptionLink.Read(source);
        var uri = ValidateUri(link?.Address ?? source.Trim());
        if (string.IsNullOrWhiteSpace(name)) name = ImportValues.Readable(link?.Name ?? "").Trim();
        var budget = new DownloadBudget { UserAgent = options?.UserAgent is { Length: > 0 } agent ? agent : DefaultUserAgent };
        var skipped = new List<SkippedNode>();
        var sequence = await ResolveAsync(uri, new HashSet<string>(StringComparer.Ordinal), budget, 0, null, skipped, timeout.Token).ConfigureAwait(false);
        timeout.Token.ThrowIfCancellationRequested();
        var record = MakeRecord(string.IsNullOrWhiteSpace(name) ? uri.Host : name, uri.AbsoluteUri, sequence, skipped, options);
        timeout.Token.ThrowIfCancellationRequested();
        record.AcceptProviderUsage(budget.RootUsage);
        return record;
    }

    /// <summary>Downloads a list of rules as strictly as a subscription.</summary>
    internal async Task<(string Address, RuleList List)> DownloadListAsync(string source, CancellationToken token)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(60));
        var uri = ValidateUri(source.Trim());
        var text = await DownloadAsync(uri, new() { MaxBytes = RuleList.MaxBytes }, false, [], timeout.Token).ConfigureAwait(false);
        return (uri.AbsoluteUri, await Task.Run(() => RuleList.Parse(text), timeout.Token).ConfigureAwait(false));
    }

    private async Task<YamlSequenceNode> ResolveAsync(Uri uri, HashSet<string> visited, DownloadBudget budget, int depth,
        ProviderRules? rules, List<SkippedNode> skipped, CancellationToken token)
    {
        if (depth > 3 || !visited.Add(uri.AbsoluteUri) || visited.Count > 16)
            throw new InvalidDataException(L.T("节点提供器存在循环或超过安全上限"));
        var text = await DownloadAsync(uri, budget, depth == 0, rules?.Headers ?? [], token).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(text)) throw new InvalidDataException(L.T("订阅为空或超过 5 MiB"));
        var (clash, other) = NodeDocuments.Read(text);
        if (other is not null)
        {
            skipped.AddRange(other.Skipped);
            return other.Nodes;
        }
        var root = ClashPayloadParser.Read(clash!);
        var result = ReadInlineNodes(root);
        foreach (var provider in Providers(root))
        {
                var type = ClashPayloadParser.Scalar(provider, "type");
                var change = new ProviderRules(provider);
                YamlSequenceNode nodes;
                if (type == "inline" && ClashPayloadParser.Find(provider, "payload") is YamlSequenceNode embedded)
                    nodes = embedded;
                else if (type == "http" && ClashPayloadParser.Scalar(provider, "url") is { } url)
                    nodes = await ResolveAsync(ValidateUri(url), new HashSet<string>(visited), budget, depth + 1, change, skipped, token).ConfigureAwait(false);
                else throw new InvalidDataException(L.T("仅支持 HTTPS 或内嵌节点提供器；不会读取提供器指定的本地文件"));
                foreach (var node in change.Apply(nodes.Children)) result.Add(node);
        }
        return result;
    }

    private static YamlSequenceNode ReadInlineNodes(YamlMappingNode root) =>
        ClashPayloadParser.Find(root, "proxies") switch
        {
            null => new(),
            YamlSequenceNode sequence => new(sequence.Children),
            _ => throw new InvalidDataException(L.T("节点提供器格式无效")),
        };

    private static IEnumerable<YamlMappingNode> Providers(YamlMappingNode root)
    {
        var value = ClashPayloadParser.Find(root, "proxy-providers");
        if (value is null) yield break;
        if (value is not YamlMappingNode map) throw new InvalidDataException(L.T("节点提供器格式无效"));
        foreach (var entry in map.Children.Values)
        {
            if (entry is not YamlMappingNode provider) throw new InvalidDataException(L.T("节点提供器格式无效"));
            yield return provider;
        }
    }

    internal const string DefaultUserAgent = "clash.meta/1.19.30 Weave-Windows/0.1";

    private static readonly HashSet<string> ReservedHeaders = new(StringComparer.OrdinalIgnoreCase)
        { "Host", "Connection", "Proxy-Authorization", "Proxy-Connection", "Transfer-Encoding", "Upgrade", "Accept-Encoding", "Range", "Expect", "TE" };

    private async Task<string> DownloadAsync(Uri uri, DownloadBudget budget, bool root,
        IReadOnlyList<(string Name, string Value)> headers, CancellationToken token)
    {
        var origin = uri.Authority;
        for (var redirect = 0; redirect <= 5; redirect++)
        {
            if (++budget.Requests > 24) throw new InvalidDataException(L.T("订阅请求数量超过上限"));
            using var request = new HttpRequestMessage(HttpMethod.Get, uri);
            request.Headers.TryAddWithoutValidation("User-Agent", budget.UserAgent);
            if (uri.Authority == origin) foreach (var (key, value) in headers.Take(32))
            {
                if (key.Length is 0 or > 128 || value.Length > 4096 || ReservedHeaders.Contains(key)) continue;
                request.Headers.Remove(key);
                request.Headers.TryAddWithoutValidation(key, value);
            }
            using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token).ConfigureAwait(false);
            // 304/305/306 are not redirects to follow. A received non-success
            // status is HTTP evidence, not a malformed node payload.
            if ((int)response.StatusCode is 300 or 301 or 302 or 303 or 307 or 308)
            {
                var location = response.Headers.Location ?? throw new SubscriptionHttpFailureException(SubscriptionHttpFailure.FromResponse(response, DateTimeOffset.UtcNow));
                uri = ValidateUri(new Uri(uri, location).AbsoluteUri);
                continue;
            }
            // No Range was requested; a syntactically valid partial YAML
            // is still not a complete replacement subscription.
            if (!response.IsSuccessStatusCode || response.StatusCode == HttpStatusCode.PartialContent)
                throw new SubscriptionHttpFailureException(SubscriptionHttpFailure.FromResponse(response, DateTimeOffset.UtcNow));
            if (response.Content.Headers.ContentLength > budget.MaxBytes) throw new InvalidDataException(budget.TooLarge("订阅超过 5 MiB"));
            using var memory = new MemoryStream();
            await using var stream = await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false);
            var buffer = new byte[16384];
            int count;
            while ((count = await stream.ReadAsync(buffer, token).ConfigureAwait(false)) > 0)
            {
                budget.Bytes += count;
                if (budget.Bytes > budget.MaxBytes) throw new InvalidDataException(budget.TooLarge("订阅及提供器总内容超过 5 MiB"));
                memory.Write(buffer, 0, count);
            }
            try
            {
                var text = new UTF8Encoding(false, true).GetString(memory.GetBuffer(), 0, checked((int)memory.Length));
                token.ThrowIfCancellationRequested();
                if (root) budget.RootUsage = ProviderUsageRead.Capture(response, DateTimeOffset.UtcNow);
                return text;
            }
            catch (DecoderFallbackException)
            {
                token.ThrowIfCancellationRequested();
                throw new InvalidDataException(L.T("订阅文本不是有效的 UTF-8 编码。"));
            }
        }
        throw new InvalidDataException(L.T("订阅重定向过多"));
    }

    public SubscriptionRecord ImportFile(string name, string path) => ImportFileCore(name, path, CancellationToken.None);

    private SubscriptionRecord ImportFileCore(string name, string path, CancellationToken token)
    {
        using var stream = File.OpenRead(path);
        var payload = ReadFilePayload(stream, token);
        return ImportText(string.IsNullOrWhiteSpace(name) ? Path.GetFileNameWithoutExtension(path) : name,
            path, payload);
    }

    internal static string ReadFilePayload(Stream stream, CancellationToken token = default)
    {
        using var memory = new MemoryStream();
        token.ThrowIfCancellationRequested();
        if (stream.CanSeek && stream.Length - stream.Position > MaxBytes)
            throw new InvalidDataException(L.T("文件不存在或超过 5 MiB"));
        var buffer = new byte[16384];
        int count;
        while ((count = stream.Read(buffer, 0, buffer.Length)) > 0)
        {
            token.ThrowIfCancellationRequested();
            if (memory.Length + count > MaxBytes)
                throw new InvalidDataException(L.T("文件不存在或超过 5 MiB"));
            memory.Write(buffer, 0, count);
        }
        memory.Position = 0;
        using var reader = new StreamReader(memory, new UTF8Encoding(false, true), detectEncodingFromByteOrderMarks: true);
        return reader.ReadToEnd();
    }

    public Task<SubscriptionRecord> ImportTextAsync(string name, string source, string payload,
        CancellationToken token = default) => Task.Run(() =>
    {
        token.ThrowIfCancellationRequested();
        var record = ImportText(name, source, payload);
        token.ThrowIfCancellationRequested();
        return record;
    }, token);

    public Task<SubscriptionRecord> ImportFileAsync(string name, string path,
        CancellationToken token = default) => Task.Run(() =>
    {
        token.ThrowIfCancellationRequested();
        var record = ImportFileCore(name, path, token);
        token.ThrowIfCancellationRequested();
        return record;
    }, token);

    private static SubscriptionRecord MakeRecord(string name, string source, YamlSequenceNode entries, IEnumerable<SkippedNode>? skippedEarlier = null, SubscriptionOptions? options = null)
    {
        var (nodes, skipped) = NodeScreen.Clean(entries.Children, skippedEarlier);
        if (nodes.Children.Count == 0 && skipped.Count > 0) throw SkippedNode.Failure(skipped);
        if (options is { Filters: true })
        {
            foreach (var node in nodes.Children.Cast<YamlMappingNode>().ToArray())
                if (ClashPayloadParser.Scalar(node, "name") is { } label && options.Hides(label))
                {
                    nodes.Children.Remove(node);
                    skipped.Add(new(label, SkipReason.Hidden));
                }
            if (nodes.Children.Count == 0) throw new InvalidDataException(L.T("按这份订阅的隐藏设置，所有节点都会被隐藏。"));
        }
        var parsed = ClashPayloadParser.Parse(new YamlMappingNode(new YamlScalarNode("proxies"), nodes));
        // Source identity is stable when a remote subscription adds/removes/reorders nodes.
        var identity = source.StartsWith("clipboard:", StringComparison.Ordinal) ? source + name : source;
        return new SubscriptionRecord
        {
            Id = Hash(identity)[..16], Name = string.IsNullOrWhiteSpace(name) ? L.T("未命名订阅") : name.Trim(),
            Source = source, Payload = parsed.ProviderYaml, ProviderYaml = parsed.ProviderYaml, Nodes = parsed.Nodes,
            Skipped = skipped, Options = options,
        };
    }

    // An unchanged non-remote source keeps the local provider body. Every
    // other proposed source, including edits of existing remote profiles,
    // must pass the same HTTPS policy as the actual downloader. Never silently
    // reinterpret malformed remote input as a local edit.
    internal static string? ResolveEditedRemoteSource(SubscriptionRecord existing, string? proposed)
    {
        if (!ProfileRefresh.CanRefresh(existing) &&
            string.Equals(existing.Source, proposed, StringComparison.Ordinal))
            return null;
        return ValidateUri(SubscriptionLink.Read(proposed ?? "")?.Address ?? (proposed ?? "").Trim()).AbsoluteUri;
    }

    private static Uri ValidateUri(string source)
    {
        if (source.Length > 8192 || !Uri.TryCreate(source, UriKind.Absolute, out var uri) || uri.Scheme != "https" ||
            !string.IsNullOrEmpty(uri.UserInfo) || !string.IsNullOrEmpty(uri.Fragment) || uri.Port is < 1 or > 65535 ||
            uri.Host.TrimEnd('.').Equals("localhost", StringComparison.OrdinalIgnoreCase) ||
            uri.Host.TrimEnd('.').EndsWith(".localhost", StringComparison.OrdinalIgnoreCase) ||
            uri.Host.TrimEnd('.').EndsWith(".local", StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException(L.T("远程订阅只接受无用户信息的 HTTPS 地址"));
        return uri;
    }

    private async ValueTask<Stream> ConnectPublicAsync(SocketsHttpConnectionContext context, CancellationToken token)
    {
        IPAddress[] addresses = IPAddress.TryParse(context.DnsEndPoint.Host, out var literal)
            ? [literal] : await _resolveHost(context.DnsEndPoint.Host, token).ConfigureAwait(false);
        if (addresses.Length is 0 or > 32 || addresses.Any(address => !PublicSubscriptionAddress.IsPublic(address)))
            throw new HttpRequestException(L.T("订阅地址解析到本机、内网或保留地址，已阻止"));
        // Connect to the addresses just checked: no second DNS resolution/rebinding window.
        var socket = new Socket(SocketType.Stream, ProtocolType.Tcp);
        try
        {
            await socket.ConnectAsync(addresses, context.DnsEndPoint.Port, token).ConfigureAwait(false);
            return new NetworkStream(socket, ownsSocket: true);
        }
        catch { socket.Dispose(); throw; }
    }

    internal static string Hash(string text) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text))).ToLowerInvariant();
    public void Dispose() { if (_ownsClient) _http.Dispose(); }
    private sealed class DownloadBudget {
        internal int MaxBytes { get; init; } = SubscriptionImporter.MaxBytes;
        internal string TooLarge(string subscription) => MaxBytes == SubscriptionImporter.MaxBytes ? L.T(subscription) : L.F($"规则列表超过 {MaxBytes >> 20} MiB。");
        internal string UserAgent { get; init; } = DefaultUserAgent; public int Bytes; public int Requests; public ProviderUsageRead? RootUsage; }
}

internal sealed record ParsedClashPayload(string ProviderYaml, List<ProxyNode> Nodes);
internal static class ClashPayloadParser
{
    internal static YamlMappingNode Read(string text)
    {
        try
        {
            var stream = new YamlStream();
            stream.Load(new StringReader(text));
            if (stream.Documents.Count != 1 || stream.Documents[0].RootNode is not YamlMappingNode root)
                throw new InvalidDataException(L.T("Clash 配置必须只有一个对象文档"));
            var budget = 100_000;
            var scalarBytes = SubscriptionImporter.MaxBytes;
            return (YamlMappingNode)Clone(root, new HashSet<YamlNode>(ReferenceEqualityComparer.Instance), 0, ref budget, ref scalarBytes);
        }
        catch (YamlException) { throw new InvalidDataException(L.T("Clash 配置格式无效，请检查缩进、引号及重复字段")); }
    }

    internal static ParsedClashPayload Parse(YamlMappingNode root)
    {
        if (Find(root, "proxies") is not YamlSequenceNode sequence || sequence.Children.Count == 0)
            throw new InvalidDataException(L.T("订阅中没有节点；请使用包含完整节点的 Clash 配置"));
        var nodes = new List<ProxyNode>();
        var names = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in sequence.Children)
        {
            if (item is not YamlMappingNode proxy || Scalar(proxy, "name") is not { Length: > 0 } name ||
                Scalar(proxy, "type") is not { Length: > 0 } protocol)
                throw new InvalidDataException(L.T("节点缺少名称或协议"));
            if (Find(proxy, "name") is YamlScalarNode { Style: ScalarStyle.Plain or ScalarStyle.Any } label && ReadsAsAnotherType(name))
                label.Style = ScalarStyle.SingleQuoted;
            if (!names.Add(name)) throw new InvalidDataException(L.T("节点名称重复"));
            nodes.Add(new ProxyNode { Id = SubscriptionImporter.Hash(name + "\n" + protocol)[..12],
                Name = NodeName.Core(name), RawName = name, Protocol = protocol.ToLowerInvariant(), Index = nodes.Count });
        }
        var clean = new YamlMappingNode(new YamlScalarNode("proxies"), sequence);
        using var writer = new ProviderWriter();
        new YamlStream(new YamlDocument(clean)).Save(writer, assignAnchors: false);
        var provider = writer.ToString();
        if (Encoding.UTF8.GetByteCount(provider) > SubscriptionImporter.MaxBytes) throw ExpansionLimit();
        return new ParsedClashPayload(provider, nodes);
    }

    // Mihomo's YAML reader turns an unquoted 01 into the number 1 and renames the node, so a
    // choice of that node could never be confirmed. Quote only names it would not read as text.
    private static bool ReadsAsAnotherType(string name) =>
        char.IsAsciiDigit(name[0]) || name[0] is '+' or '-' or '.' || name == "~" ||
        name.ToLowerInvariant() is "true" or "false" or "null";

    // Expand aliases and YAML merge keys with a depth/size/cycle budget. Save only actual
    // proxy data, never the subscription's controller, TUN, rules or filesystem paths.
    private static YamlNode Clone(YamlNode node, HashSet<YamlNode> path, int depth, ref int budget, ref int scalarBytes)
    {
        if (depth > 40 || --budget < 0 || !path.Add(node)) throw new InvalidDataException(L.T("配置过于复杂或存在循环引用"));
        try
        {
            if (node is YamlScalarNode scalar)
            {
                scalarBytes -= Encoding.UTF8.GetByteCount(scalar.Value ?? "");
                if (scalarBytes < 0) throw ExpansionLimit();
                return new YamlScalarNode(scalar.Value) { Style = scalar.Style };
            }
            if (node is YamlSequenceNode sequence)
            {
                var copy = new YamlSequenceNode();
                foreach (var child in sequence.Children) copy.Add(Clone(child, path, depth + 1, ref budget, ref scalarBytes));
                return copy;
            }
            if (node is YamlMappingNode mapping)
            {
                var copy = new YamlMappingNode();
                var merge = Find(mapping, "<<");
                if (merge is not null)
                {
                    var expanded = Clone(merge, path, depth + 1, ref budget, ref scalarBytes);
                    IEnumerable<YamlNode> maps = expanded is YamlSequenceNode list ? list.Children : new[] { expanded };
                    foreach (var entry in maps)
                    {
                        if (entry is not YamlMappingNode inherited) throw new InvalidDataException(L.T("YAML 合并对象无效"));
                        foreach (var pair in inherited.Children) if (!copy.Children.ContainsKey(pair.Key)) copy.Add(pair.Key, pair.Value);
                    }
                }
                foreach (var pair in mapping.Children)
                {
                    if (pair.Key is YamlScalarNode { Value: "<<" }) continue;
                    copy.Children[Clone(pair.Key, path, depth + 1, ref budget, ref scalarBytes)] = Clone(pair.Value, path, depth + 1, ref budget, ref scalarBytes);
                }
                return copy;
            }
            throw new InvalidDataException(L.T("不支持的 YAML 节点"));
        }
        finally { path.Remove(node); }
    }
    internal static YamlNode? Find(YamlMappingNode mapping, string key) =>
        mapping.Children.TryGetValue(new YamlScalarNode(key), out var value) ? value : null;
    internal static string? Scalar(YamlMappingNode mapping, string key) => (Find(mapping, key) as YamlScalarNode)?.Value;

    private static InvalidDataException ExpansionLimit() => new(L.T("展开后的订阅超过 5 MiB"));

    private sealed class ProviderWriter : TextWriter
    {
        private readonly StringBuilder _text = new();
        public override Encoding Encoding => Encoding.UTF8;
        private void Check(int characters)
        {
            // UTF-16 characters are a lower bound on UTF-8 bytes. Bound the emitter's
            // buffer first, then check its exact UTF-8 size once serialization finishes.
            if ((long)_text.Length + characters > SubscriptionImporter.MaxBytes) throw ExpansionLimit();
        }
        public override void Write(char value) { Check(1); _text.Append(value); }
        public override void Write(string? value) { Check(value?.Length ?? 0); _text.Append(value); }
        public override void Write(char[] buffer, int index, int count) { Check(count); _text.Append(buffer, index, count); }
        public override void Write(ReadOnlySpan<char> buffer) { Check(buffer.Length); _text.Append(buffer); }
        public override string ToString() => _text.ToString();
    }
}
