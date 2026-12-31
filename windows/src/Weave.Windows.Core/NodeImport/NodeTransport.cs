namespace Weave.Windows.Core;

internal enum TransportKind { Tcp, Http, H2, WebSocket, HttpUpgrade, Grpc, Xhttp, Kcp, Quic, Unknown }

/// <summary>How a node's stream is carried. The only code that writes <c>network</c> and the <c>*-opts</c> maps.</summary>
internal sealed record NodeTransport(TransportKind Kind)
{
    internal string? Path { get; init; }
    internal List<string> Hosts { get; init; } = [];
    internal Dictionary<string, string> Headers { get; init; } = [];
    internal string? ServiceName { get; init; }
    internal string? Method { get; init; }
    internal int? EarlyData { get; init; }
    internal string? EarlyDataHeader { get; init; }
    internal string? Seed { get; init; }
    internal string? Disguise { get; init; }
    /// <summary>Complete core <c>xhttp-opts</c> besides path and host, see <see cref="XhttpOptions"/>.</summary>
    internal Dictionary<string, object?> Xhttp { get; init; } = [];

    /// <summary>Call after TLS: hosts fall back to the TLS server name, as in Xray.</summary>
    internal void ApplyTo(NodeBuilder node)
    {
        if (!node.Protocol.Carries(Kind)) throw NodeBuilder.Reject(SkipReason.Option);
        var serverName = node.Protocol.ServerNameKey is { } key ? node[key] as string : null;
        var headers = Headers.Where(pair => pair.Key != "Host").ToDictionary(pair => pair.Key, object? (pair) => pair.Value);
        switch (Kind)
        {
            case TransportKind.Http:
                node["network"] = "http";
                var lists = headers.ToDictionary(pair => pair.Key, object? (pair) => new[] { pair.Value });
                lists["Host"] = AllHosts();
                node["http-opts"] = new Dictionary<string, object?>
                {
                    ["method"] = Method, ["headers"] = lists,
                    ["path"] = Path is null ? ["/"] : Path.Split(',').Select(path => path.Trim()).ToArray(),
                };
                break;
            case TransportKind.H2:
                node["network"] = "h2";
                // The core would otherwise announce www.example.com.
                var names = AllHosts();
                node["h2-opts"] = new Dictionary<string, object?>
                    { ["host"] = names.Count > 0 ? names : [serverName ?? (string)node["server"]!], ["path"] = Path ?? "/" };
                break;
            case TransportKind.WebSocket or TransportKind.HttpUpgrade:
                node["network"] = "ws";
                headers["Host"] = HostList().FirstOrDefault() ?? serverName;
                var options = new Dictionary<string, object?> { ["path"] = Path, ["headers"] = headers };
                if (Kind == TransportKind.HttpUpgrade)
                {
                    options["v2ray-http-upgrade"] = true;
                    if (EarlyData is not null) options["v2ray-http-upgrade-fast-open"] = true;
                }
                else if (EarlyData > 0)
                {
                    options["max-early-data"] = EarlyData;
                    options["early-data-header-name"] = EarlyDataHeader;
                }
                node["ws-opts"] = options;
                break;
            case TransportKind.Grpc:
                node["network"] = "grpc";
                node["grpc-opts"] = new Dictionary<string, object?> { ["grpc-service-name"] = ServiceName };
                break;
            case TransportKind.Xhttp:
                node["network"] = "xhttp";
                node["xhttp-opts"] = new Dictionary<string, object?>(Xhttp)
                    { ["path"] = Path, ["host"] = HostList().FirstOrDefault(), ["headers"] = headers };
                break;
            case TransportKind.Kcp:
                node["network"] = "kcp";
                node["mkcp-opts"] = new Dictionary<string, object?> { ["seed"] = Seed, ["header"] = Disguise == "none" ? null : Disguise };
                break;
        }
    }

    private List<string> HostList() => Hosts.Count > 0 ? Hosts : Headers.TryGetValue("Host", out var host) ? [host] : [];

    // Only the two HTTP transports pick one of several names, which links separate with commas.
    private List<string> AllHosts() =>
        HostList().SelectMany(host => host.Split(',')).Select(host => host.Trim()).Where(host => host.Length > 0).ToList();

    /// <summary>Names used by links, V2Ray, Xray and sing-box for the same transports.</summary>
    internal static TransportKind KindOf(string? name, string? header = null) => (name?.Trim().ToLowerInvariant() ?? "") switch
    {
        "" or "tcp" or "raw" or "none" => "http".Equals(header, StringComparison.OrdinalIgnoreCase) ? TransportKind.Http : TransportKind.Tcp,
        "http" or "h2" => TransportKind.H2,
        "ws" or "websocket" => TransportKind.WebSocket,
        "httpupgrade" => TransportKind.HttpUpgrade,
        "grpc" or "gun" => TransportKind.Grpc,
        "xhttp" or "splithttp" => TransportKind.Xhttp,
        "kcp" or "mkcp" => TransportKind.Kcp,
        "quic" => TransportKind.Quic,
        _ => TransportKind.Unknown,
    };
}

/// <summary>Translates Xray's XHTTP settings, which links carry in <c>extra</c> and configurations in <c>xhttpSettings</c>.</summary>
internal static class XhttpOptions
{
    private static readonly (string Source, string Target)[] Names =
    [
        ("mode", "mode"), ("xPaddingBytes", "x-padding-bytes"), ("xPaddingKey", "x-padding-key"), ("xPaddingHeader", "x-padding-header"),
        ("xPaddingPlacement", "x-padding-placement"), ("xPaddingMethod", "x-padding-method"), ("uplinkHTTPMethod", "uplink-http-method"),
        ("uplinkHttpMethod", "uplink-http-method"), ("sessionPlacement", "session-placement"), ("sessionIDPlacement", "session-placement"),
        ("sessionKey", "session-key"), ("sessionIDKey", "session-key"), ("sessionIDTable", "session-table"), ("sessionIDLength", "session-length"),
        ("seqPlacement", "seq-placement"), ("seqKey", "seq-key"), ("uplinkDataPlacement", "uplink-data-placement"), ("uplinkDataKey", "uplink-data-key"),
        ("uplinkChunkSize", "uplink-chunk-size"), ("scMaxEachPostBytes", "sc-max-each-post-bytes"), ("scMinPostsIntervalMs", "sc-min-posts-interval-ms"),
    ];
    private static readonly (string Source, string Target)[] ReuseNames =
    [
        ("maxConcurrency", "max-concurrency"), ("maxConnections", "max-connections"), ("cMaxReuseTimes", "c-max-reuse-times"),
        ("hMaxRequestTimes", "h-max-request-times"), ("hMaxReusableSecs", "h-max-reusable-secs"),
    ];

    internal static Dictionary<string, object?> Read(Fields settings)
    {
        var result = Ranges(settings, Names);
        if (settings.Flag("noGRPCHeader")) result["no-grpc-header"] = true;
        if (settings.Flag("xPaddingObfsMode")) result["x-padding-obfs-mode"] = true;
        if (settings.Object("xmux") is { } reuse) result["reuse-settings"] = Reuse(reuse);
        if (settings.Object("downloadSettings") is { } download) result["download-settings"] = Download(download);
        return result;
    }

    private static Dictionary<string, object?> Ranges(Fields settings, (string Source, string Target)[] names)
    {
        var result = new Dictionary<string, object?>();
        foreach (var (source, target) in names)
        {
            // Xray writes numbers, "1-10" and {"from":1,"to":10} interchangeably.
            var value = settings.Get(source) is Fields range
                ? range.Text("from") is { } from && range.Text("to") is { } to ? $"{from}-{to}" : null
                : ImportValues.AsText(settings.Get(source));
            if (value is not null) result[target] = value;
        }
        return result;
    }

    private static Dictionary<string, object?> Reuse(Fields settings)
    {
        var result = Ranges(settings, ReuseNames);
        result["h-keep-alive-period"] = settings.Int("hKeepAlivePeriod");
        return result;
    }

    // Downloads may use another server, so this is a small node of its own.
    private static Dictionary<string, object?> Download(Fields stream)
    {
        var result = new Dictionary<string, object?> { ["server"] = stream.Text("address"), ["port"] = stream.Int("port") };
        if (XrayReader.Tls(stream) is { } tls)
        {
            result["tls"] = true;
            result["servername"] = tls.ServerName;
            foreach (var (key, value) in tls.Options()) result[key] = value;
        }
        if ((stream.Object("xhttpSettings") ?? stream.Object("splithttpSettings")) is not { } settings) return result;
        result["path"] = settings.Text("path");
        result["host"] = settings.Text("host");
        result["headers"] = settings.Object("headers")?.Headers().ToDictionary(pair => pair.Key, object? (pair) => pair.Value);
        if ((settings.Object("extra")?.Object("xmux") ?? settings.Object("xmux")) is { } reuse) result["reuse-settings"] = Reuse(reuse);
        return result;
    }
}
