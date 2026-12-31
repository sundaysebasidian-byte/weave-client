using System.Text.Json.Serialization;

namespace Weave.Windows.Core;

public enum RouteKind
{
    Automatic,
    FixedNode,
    Direct,
    Block,
    NamedGroup,
}

public enum DnsProfile
{
    Privacy,
    AdBlock,
    Family,
    Custom,
}

public enum RoutingMode { Rule, Global, Direct }

/// <summary>How an automatic exit picks one of the nodes of its subscription.</summary>
public enum AutomaticStrategy { LowestLatency, Failover, LoadBalance }

public sealed class ProxyNode
{
    public required string Id { get; init; }
    public required string Name { get; init; }
    public string RawName { get; init; } = "";
    public required string Protocol { get; init; }
    public int Index { get; init; }

    [JsonIgnore]
    public string DisplayName => Name;

    public override string ToString() => DisplayName;
}

public sealed class SubscriptionRecord : System.ComponentModel.INotifyPropertyChanged
{
    public event System.ComponentModel.PropertyChangedEventHandler? PropertyChanged;
    public void RefreshLanguage()
    {
        PropertyChanged?.Invoke(this, new(nameof(Summary)));
        PropertyChanged?.Invoke(this, new(nameof(Meta)));
        PropertyChanged?.Invoke(this, new(nameof(Detail)));
        PropertyChanged?.Invoke(this, new(nameof(NodeCount)));
        PropertyChanged?.Invoke(this, new(nameof(RefreshStatusHelp)));
        PropertyChanged?.Invoke(this, new(nameof(RefreshAccessibleHelp)));
        PropertyChanged?.Invoke(this, new(nameof(HealthCoverageText)));
        PropertyChanged?.Invoke(this, new(nameof(HealthCoverageHelp)));
        PropertyChanged?.Invoke(this, new(nameof(ProviderUsageCaption)));
        PropertyChanged?.Invoke(this, new(nameof(ProviderUsageHelp)));
    }
    public required string Id { get; init; }
    public required string Name { get; set; }

    // UI-owned after an acknowledged name-only vault write. Preserve the
    // exact live provider record and its volatile probe/quota/refresh state.
    internal void PublishDisplayName(string name)
    {
        if (Name == name) return;
        Name = name;
        PropertyChanged?.Invoke(this, new(nameof(Name)));
        PropertyChanged?.Invoke(this, new(nameof(Monogram)));
    }
    public required string Source { get; init; }
    public required string Payload { get; init; }
    public required string ProviderYaml { get; init; }
    public List<ProxyNode> Nodes { get; init; } = new();
    public DateTimeOffset UpdatedAt { get; init; } = DateTimeOffset.UtcNow;
    /// <summary>Null when the user changed nothing.</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public SubscriptionOptions? Options { get; init; }
    /// <summary>Entries of the source that this import left out. Known only until the record is saved.</summary>
    [JsonIgnore]
    internal IReadOnlyList<SkippedNode> Skipped { get; init; } = [];

    // Provider-reported evidence without an extra network request. ProviderUsageStore keeps the last one;
    // it is no part of the vault, of undo or of an archive.
    private ProviderUsageRead? _providerUsage;
    [JsonIgnore]
    internal ProviderUsageRead? ProviderUsage => _providerUsage;
    [JsonIgnore]
    public string ProviderUsageCaption => _providerUsage?.Caption(L.Language == "en") ??
        (L.Language == "en" ? "No quota reported yet. Refresh to check." : "尚无流量额度信息，可刷新订阅查询。");
    [JsonIgnore]
    public string ProviderUsageHelp => !ProfileRefresh.CanRefresh(this)
        ? L.T("本地来源没有服务商额度。")
        : _providerUsage?.Description(L.Language == "en") ?? ProviderUsageCaption;

    internal void AcceptProviderUsage(ProviderUsageRead? reading)
    {
        if (reading is not null && !ProfileRefresh.CanRefresh(this)) return;
        if (Equals(_providerUsage, reading)) return;
        _providerUsage = reading;
        PropertyChanged?.Invoke(this, new(nameof(ProviderUsageCaption)));
        PropertyChanged?.Invoke(this, new(nameof(ProviderUsageHelp)));
    }

    // Only an actual successful root GET yields a non-null reading (which
    // itself can explicitly lack a usable header). Never infer quota from a
    // local import or copy a reading across different source identities.
    internal void AcceptProviderUsageFrom(SubscriptionRecord incoming)
    {
        if (incoming.ProviderUsage is { } reading && string.Equals(Source, incoming.Source, StringComparison.Ordinal))
            AcceptProviderUsage(reading);
    }

    [JsonIgnore]
    public string Summary => L.F($"{Nodes.Count} 个节点 · {UpdatedAt.ToLocalTime():yyyy-MM-dd HH:mm}");

    /// <summary>Compact list line: "12 · 2h". Language-neutral on purpose.</summary>
    [JsonIgnore]
    public string Meta => $"{Nodes.Count} · {Age(DateTimeOffset.UtcNow - UpdatedAt)}" +
        RefreshSuffix;
    private string RefreshSuffix => _refreshKey is null ? "" : " · " + (_refreshHttpFailure?.ShortText(L.Language) ?? L.T(_refreshKey));

    /// <summary>The line under the name: "12 个节点 · 2 小时前", and how the last refresh ended while there is something to say.</summary>
    [JsonIgnore]
    public string Detail => NodeCount + " · " + AgeText(DateTimeOffset.UtcNow - UpdatedAt) + RefreshSuffix;
    [JsonIgnore]
    public string NodeCount => L.F($"{Nodes.Count} 个节点");
    [JsonIgnore]
    public string? RefreshStatusHelp => _refreshHttpFailure?.Describe(L.Language);
    [JsonIgnore]
    public string RefreshAccessibleHelp => RefreshStatusHelp ?? "";
    private string? _refreshKey;
    private SubscriptionHttpFailure? _refreshHttpFailure;
    // A started attempt invalidates the older terminal presentation. Do not
    // invent a new result if fetch/review/commit is cancelled or fails later.
    internal void RetireRefreshReport()
    {
        if (_refreshKey is null) return;
        _refreshKey = null;
        _refreshHttpFailure = null;
        PropertyChanged?.Invoke(this, new(nameof(Meta)));
        PropertyChanged?.Invoke(this, new(nameof(Detail)));
        PropertyChanged?.Invoke(this, new(nameof(RefreshStatusHelp)));
        PropertyChanged?.Invoke(this, new(nameof(RefreshAccessibleHelp)));
    }
    public void ReportRefresh(ProfileRefreshResult result) => ReportRefresh(result, null);

    internal void ReportRefresh(ProfileRefreshResult result, SubscriptionHttpFailure? httpFailure)
    {
        _refreshHttpFailure = result == ProfileRefreshResult.RemoteHttpFailure ? httpFailure : null;
        _refreshKey = result switch {
            ProfileRefreshResult.Updated => "已更新", ProfileRefreshResult.Unchanged => "已是最新",
            ProfileRefreshResult.Declined => "保留原配置", ProfileRefreshResult.LocalFile => "本地文件",
            ProfileRefreshResult.Offline => "网络不可用", ProfileRefreshResult.TimedOut => "请求超时",
            ProfileRefreshResult.RemoteHttpFailure => "订阅 HTTP 响应未成功",
            _ => "配置无效",
        };
        PropertyChanged?.Invoke(this, new(nameof(Meta)));
        PropertyChanged?.Invoke(this, new(nameof(Detail)));
        PropertyChanged?.Invoke(this, new(nameof(RefreshStatusHelp)));
        PropertyChanged?.Invoke(this, new(nameof(RefreshAccessibleHelp)));
    }

    /// <summary>First visible character of the name, shown inside the avatar ring.</summary>
    [JsonIgnore]
    public string Monogram
    {
        get
        {
            var name = Name.Trim();
            return name.Length == 0 ? "?" : System.Globalization.StringInfo.GetNextTextElement(name).ToUpperInvariant();
        }
    }

    private SubscriptionHealthCoverage? _healthCoverage;

    [JsonIgnore]
    public string HealthCoverageText => (_healthCoverage ?? new(Nodes.Count, 0, 0)).ShortText(L.Language);

    /// <summary>Inside the ring: "11/12" once every node has been tested, before that only how many nodes there are.</summary>
    [JsonIgnore]
    public string HealthLabel => _healthCoverage is { CompleteFraction: not null } known ? $"{known.Responded}/{known.Total}" : Nodes.Count.ToString();

    [JsonIgnore]
    public string HealthCoverageHelp => (_healthCoverage ?? new(Nodes.Count, 0, 0)).Describe(L.Language);

    internal void SetHealthCoverage(SubscriptionHealthCoverage coverage)
    {
        var changed = _healthCoverage != coverage;
        _healthCoverage = coverage;
        Health = coverage.CompleteFraction ?? double.NaN;
        if (!changed) return;
        PropertyChanged?.Invoke(this, new(nameof(HealthLabel)));
        PropertyChanged?.Invoke(this, new(nameof(HealthCoverageText)));
        PropertyChanged?.Invoke(this, new(nameof(HealthCoverageHelp)));
    }

    private double _health = double.NaN;
    /// <summary>Share of all nodes whose last recorded test answered, 0..1. NaN when coverage is unknown or partial. UI state only.</summary>
    [JsonIgnore]
    public double Health
    {
        get => _health;
        set
        {
            if (_health.Equals(value)) return;
            _health = value;
            PropertyChanged?.Invoke(this, new(nameof(Health)));
        }
    }

    private static string Age(TimeSpan age) => age.TotalMinutes < 1 ? "now" :
        age.TotalHours < 1 ? $"{(int)age.TotalMinutes}m" : age.TotalDays < 1 ? $"{(int)age.TotalHours}h" : $"{(int)age.TotalDays}d";

    private static string AgeText(TimeSpan age) => age.TotalMinutes < 1 ? L.T("刚刚") :
        age.TotalHours < 1 ? L.F($"{(int)age.TotalMinutes} 分钟前") :
        age.TotalDays < 1 ? L.F($"{(int)age.TotalHours} 小时前") : L.F($"{(int)age.TotalDays} 天前");

    public override string ToString() => Name;
}

public sealed class RouteTarget
{
    public RouteKind Kind { get; init; }
    public string? SubscriptionId { get; init; }
    public string? NodeId { get; init; }
    /// <summary>An automatic exit that only picks among nodes with one of these words in the name. Written as <see cref="SubscriptionOptions.HiddenWords"/>.</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Words { get; init; }

    internal IEnumerable<string> WordList => Words?.Split(", ") ?? [];
    internal bool Accepts(ProxyNode node) => Words is null || WordList.Any(word => node.RawName.Contains(word, StringComparison.OrdinalIgnoreCase));

    /// <summary>Stands for every subscription in an automatic exit. No subscription has this identifier, so code that does not know it finds nothing.</summary>
    internal const string AllSubscriptions = "all-subscriptions";
    internal bool IsShared => Kind == RouteKind.Automatic && SubscriptionId == AllSubscriptions;

    public static RouteTarget Direct() => new() { Kind = RouteKind.Direct };

    public static RouteTarget Block() => new() { Kind = RouteKind.Block };

    public static RouteTarget Automatic(string subscriptionId, string? words = null) => new()
    {
        Kind = RouteKind.Automatic,
        SubscriptionId = subscriptionId,
        Words = words,
    };

    public static RouteTarget NamedGroup(string groupId) => new() { Kind=RouteKind.NamedGroup, SubscriptionId=NamedExitGroupGraph.SelectionId(groupId) };

    public static RouteTarget Fixed(string subscriptionId, string nodeId) => new()
    {
        Kind = RouteKind.FixedNode,
        SubscriptionId = subscriptionId,
        NodeId = nodeId,
    };
}

public sealed class WindowsAppRoute : System.ComponentModel.INotifyPropertyChanged
{
    public event System.ComponentModel.PropertyChangedEventHandler? PropertyChanged;
    public void RefreshLanguage()
    {
        PropertyChanged?.Invoke(this, new(nameof(TargetLabel)));
        PropertyChanged?.Invoke(this, new(nameof(DeleteLabel)));
        PropertyChanged?.Invoke(this, new(nameof(EditLabel)));
    }
    // The routing record contains an executable name, not verified icon artwork.
    [JsonIgnore] public string AppMark => RouteAppMark.From(ProcessName);
    /// <summary>Direct and blocked programs need no second line: their column already says it.</summary>
    [JsonIgnore] public bool UsesProxy => Target.Kind is RouteKind.Automatic or RouteKind.FixedNode or RouteKind.NamedGroup;
    [JsonIgnore] public string DeleteLabel => L.F($"删除 {ProcessName} 的分流规则");
    [JsonIgnore] public string EditLabel => L.F($"编辑 {ProcessName} 的分流规则");
    private RouteTargetPresentation? _targetPresentation;
    private bool _targetLabelNotifyPending;
    [JsonIgnore]
    public string TargetLabel => (_targetPresentation ?? RouteTargetPresentation.Unverified(Target)).Label(L.Language);

    internal void ApplyTargetPresentation(RouteTargetPresentation presentation)
    {
        if (_targetPresentation == presentation && !_targetLabelNotifyPending) return;
        _targetPresentation = presentation;
        _targetLabelNotifyPending = true;
        PropertyChanged?.Invoke(this, new(nameof(TargetLabel)));
        _targetLabelNotifyPending = false;
    }
    public required string ProcessName { get; init; }
    public required string DisplayName { get; init; }
    public required RouteTarget Target { get; init; }
}

public sealed record WindowsNetworkOptions
{
    public IReadOnlyList<ServiceRoute> Services { get; init; } = [];
    /// <summary>See <see cref="NameRules"/>.</summary>
    public string NameRulesText { get; init; } = "";
    public AutomaticStrategy AutomaticStrategy { get; init; }
    public bool ChinaDirect { get; init; }
    public string? GeoDataDirectory { get; init; }
    public string? ChainEntrySubscriptionId { get; init; }
    public string? ChainEntryNodeId { get; init; }
    public IReadOnlyList<DomainRoute> DomainRules { get; init; } = Array.Empty<DomainRoute>();
    public RoutingMode RoutingMode { get; init; } = RoutingMode.Rule;
    public bool EnableTun { get; init; } = true;
    public bool UseSystemProxy { get; init; } = true;
    internal ConnectionCapture Capture => new(EnableTun, UseSystemProxy);
    public bool Ipv6Enabled { get; init; } = true;
    public bool BlockUdpStun { get; init; }
    public DnsProfile DnsProfile { get; init; } = DnsProfile.Privacy;
    public IReadOnlyList<string> DefaultGroupNodeIds { get; init; } = Array.Empty<string>();
    public IReadOnlyList<NamedExitGroup> NamedGroups { get; init; } = Array.Empty<NamedExitGroup>();
    public DnsBootstrapProfile DnsBootstrap { get; init; }
    public string? CustomBootstrapDns { get; init; }
    public string? CustomDnsEndpoint { get; init; }
}

public sealed record DomainRoute(string Kind, string Value, string Target)
{
    public static IReadOnlyList<DomainRoute> Parse(string text) =>
        ParseCore(text, static (_, rule) => rule);

    internal readonly record struct Located(int Line, DomainRoute Rule);
    internal static IReadOnlyList<Located> ParseLocated(string text) =>
        ParseCore(text, static (line, rule) => new Located(line, rule));

    private static IReadOnlyList<T> ParseCore<T>(string text, Func<int, DomainRoute, T> select)
    {
        var rules = new List<T>();
        var lineNumber = 0;
        using var reader = new StringReader(text);
        while (reader.ReadLine() is { } line)
        {
            lineNumber++;
            var input = line.Trim();
            if (input.Length == 0 || input.StartsWith('#')) continue;
            try { rules.Add(select(lineNumber, ParseRule(input))); }
            catch (InvalidDataException error)
            { throw new InvalidDataException(L.F($"第 {lineNumber} 行：{error.Message}"), error); }
            if (rules.Count > 2000) throw new InvalidDataException(L.T("规则数量超过 2000 条"));
        }
        return rules;
    }
    private static DomainRoute ParseRule(string line)
    {
        var fields = line.Split(',', StringSplitOptions.TrimEntries);
        if (fields.Length < 3) throw new InvalidDataException(L.T("规则格式：DOMAIN-SUFFIX,example.com,DIRECT（也支持 PROXY / REJECT）"));
        var kind = fields[0].ToUpperInvariant();
        var target = fields[2].ToUpperInvariant();
        var value = fields[1];
        var cidr = kind is "IP-CIDR" or "IP-CIDR6";
        if (fields.Length != 3 && !(fields.Length == 4 && cidr && fields[3].Equals("no-resolve", StringComparison.OrdinalIgnoreCase)) ||
            target is not ("DIRECT" or "PROXY" or "REJECT") || value.Length == 0 || value.Any(char.IsControl))
            throw new InvalidDataException(L.T("规则格式：DOMAIN-SUFFIX,example.com,DIRECT（也支持 PROXY / REJECT）"));
        switch (kind)
        {
            case "DOMAIN":
            case "DOMAIN-SUFFIX":
                if (Uri.CheckHostName(value) != UriHostNameType.Dns) throw new InvalidDataException(L.T("规则域名无效"));
                break;
            case "DOMAIN-KEYWORD":
                if (value.Length > 253 || value.Any(c => !char.IsAsciiLetterOrDigit(c) && c is not ('.' or '-' or '_')))
                    throw new InvalidDataException(L.T("规则域名无效"));
                break;
            case "PROCESS-PATH":
                // Policy data only: never probe or open the file. Normalize portable
                // text to the path separator used by Windows process metadata.
                value = value.Replace('/', '\\');
                if (value.Length is < 8 or > 260 || !char.IsAsciiLetter(value[0]) ||
                    value[1] != ':' || value[2] != '\\' || !value.EndsWith(".exe", StringComparison.OrdinalIgnoreCase) ||
                    value.AsSpan(3).ContainsAny(":*?\"<>|".AsSpan()) ||
                    value.LastIndexOf('\\') >= value.Length - 5 ||
                    value[3..].Split('\\').Any(part => part.Length == 0 || part.EndsWith('.') || part.EndsWith(' ')))
                    throw new InvalidDataException(L.T("请输入本机 .exe 文件的完整路径，不支持相对路径或通配符"));
                break;
            case "NETWORK":
                value = value.ToLowerInvariant();
                if (value is not ("tcp" or "udp")) throw new InvalidDataException(L.T("网络类型必须是 TCP 或 UDP"));
                break;
            case "SRC-PORT":
            case "DST-PORT":
                var ports = value.Split('-');
                if (ports.Length > 2 || !ValidPort(ports[0], out var from) ||
                    (ports.Length == 2 && (!ValidPort(ports[1], out var to) || to < from)))
                    throw new InvalidDataException(L.T("请输入有效端口或从小到大的端口段（1–65535）"));
                value = string.Join("-", ports.Select(p => ushort.Parse(p, System.Globalization.CultureInfo.InvariantCulture).ToString(System.Globalization.CultureInfo.InvariantCulture)));

                break;
            case "IP-CIDR":
            case "IP-CIDR6":
                var parts = value.Split('/');
                // Mihomo uses Go netip.ParsePrefix, which does not accept the
                // permissive address spellings and prefix signs accepted by IPAddress/int.TryParse.
                if (parts.Length != 2 || !CanonicalPrefixLength(parts[1], kind == "IP-CIDR" ? 32 : 128) ||
                    !StrictCidrAddress(parts[0], kind == "IP-CIDR"))
                    throw new InvalidDataException(L.T("规则 IP 网段无效"));
                break;
            default:
                throw new InvalidDataException(L.T("规则格式：DOMAIN-SUFFIX,example.com,DIRECT（也支持 PROXY / REJECT）"));
        }
        return new(kind, value, target);
        static bool ValidPort(string text, out ushort port) =>
            ushort.TryParse(text, System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out port) && port != 0;

        static bool CanonicalPrefixLength(string text, int max) =>
            int.TryParse(text, System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out var bits) &&
            bits >= 0 && bits <= max && text == bits.ToString(System.Globalization.CultureInfo.InvariantCulture);

        static bool StrictCidrAddress(string text, bool ipv4)
        {
            // Reject bracketed addresses, IPv6 zones and non-ASCII spellings before parsing.
            if (text.Any(c => !char.IsAsciiHexDigit(c) && c is not (':' or '.')) ||
                !System.Net.IPAddress.TryParse(text, out var address))
                return false;
            if (ipv4)
                return address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork &&
                    text.Equals(address.ToString(), StringComparison.Ordinal);
            if (address.AddressFamily != System.Net.Sockets.AddressFamily.InterNetworkV6)
                return false;
            if (!text.Contains('.')) return true;
            // IPv6 may legitimately contain a dotted IPv4 tail; it must also be canonical.
            var tail = text[(text.LastIndexOf(':') + 1)..];
            return System.Net.IPAddress.TryParse(tail, out var embedded) &&
                embedded.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork &&
                tail.Equals(embedded.ToString(), StringComparison.Ordinal);
        }
    }

    public string Compile() => $"{Kind},{Value},{(Target == "PROXY" ? "DEFAULT" : Target)}{(Kind.StartsWith("IP-", StringComparison.Ordinal) ? ",no-resolve" : "")}";
}

public sealed record ConnectionEndpoint(int MixedPort, bool RequiresTun, IReadOnlyDictionary<string, int> ProviderNodeCounts)
{
    public TunIpv6Readiness TunIpv6 { get; init; }
    public bool UseSystemProxy { get; init; } = true;
    internal ConnectionCapture Capture => new(RequiresTun, UseSystemProxy);
}

public sealed class RuntimeBundle
{
    public required string Directory { get; init; }
    public required string ConfigPath { get; init; }
    public required int MixedPort { get; init; }
    public int ControllerPort { get; init; }
    public string ControllerSecret { get; init; } = "";
    internal int ReadinessListenPort { get; init; }
    internal int ReadinessTargetPort { get; init; }
    public bool RequiresTun { get; init; }
    internal TunAddressSpace? TunAddresses { get; init; }
    public string TunDevice { get; init; } = "WeaveTun";
    public IReadOnlyDictionary<string, int> ProviderNodeCounts { get; init; } = new Dictionary<string, int>();
    internal DefaultAutomaticExit? DefaultAutomaticExit { get; init; }
    internal IReadOnlySet<string> ProxyTrafficLeaves { get; init; } = new HashSet<string>(StringComparer.Ordinal);
    public IReadOnlyDictionary<string, string> RequiredSelections { get; init; } = new Dictionary<string, string>();
    internal IReadOnlyDictionary<string, string[]> RequiredGroupMembers { get; init; } = new Dictionary<string,string[]>();
    internal IReadOnlyDictionary<string, string[]> RequiredOrderedGroupMembers { get; init; } = new Dictionary<string,string[]>();
}
