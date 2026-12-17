using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Weave.Windows.Core;

public sealed record RoutePreviewDraft(string Application, string Destination, string Address, string DestinationPort, string SourcePort, string? Protocol);
public sealed record RoutePreviewSettings(RoutingMode Mode, bool PortBlock, bool ChinaDirect, string LocalRules,
    string? DefaultSubscriptionId, string? DefaultNodeId, bool MissingFixedNode,
    bool Chain, string? EntrySubscriptionId, string? EntryNodeId);

public enum RoutePreviewState { InvalidInput, InvalidSettings, Unknown, Match }
public sealed record RoutePreviewResult(RoutePreviewState State, string StageKey, string DetailKey, string? TargetKey = null,
    string? ConfiguredCandidateKey = null, string? EligibilityKey = null);

/// <summary>Reads configuration and supplied metadata only. Never consults an address, live process or provider payload.</summary>
public static class RoutePreview
{
    private enum Verdict { No, Yes, Unknown }
    private sealed record Parsed(string? Name, string? Path, string? Host, IPAddress? Address, ushort? Dst, ushort? Src, string? Protocol);

    public static RoutePreviewResult Explain(RoutePreviewDraft draft, RoutePreviewSettings settings,
        IReadOnlyList<WindowsAppRoute> appRoutes, IReadOnlyList<SubscriptionRecord> subscriptions)
    {
        if (!TryRead(draft, out var input, out var problem))
            return new(RoutePreviewState.InvalidInput, "检查输入", problem);
        if (settings.Mode is not (RoutingMode.Rule or RoutingMode.Global or RoutingMode.Direct))
            return Invalid("无法识别所选分流模式。");

        RoutePreviewResult Conclude(string stage, string detail, string target)
        {
            // The core may skip a matching forwarding adapter for UDP. The selected leaf and its capability
            // are not established by configuration metadata alone, including for the terminal DEFAULT rule.
            if (input.Protocol != "tcp" && target is not ("直连" or "阻止"))
                return new(RoutePreviewState.Unknown, stage, detail, ConfiguredCandidateKey: target,
                    EligibilityKey: input.Protocol is null
                        ? "未指定协议，无法排除核心因出口不支持 UDP 而跳过此规则。"
                        : "未核实此出口是否支持 UDP，核心可能跳过此规则。");
            return Match(stage, detail, target);
        }

        var fallback = "直连";
        if (settings.Mode != RoutingMode.Direct)
        {
            if (settings.MissingFixedNode) return Invalid("原固定节点已移除，请重新选择出口。");
            var chosen = subscriptions.FirstOrDefault(item => item.Id == settings.DefaultSubscriptionId && item.Nodes.Count > 0);
            if (chosen is null) return Invalid("请先在连接页选择有可用节点的订阅。");
            var exit = settings.DefaultNodeId is null ? null : chosen.Nodes.FirstOrDefault(node => node.Id == settings.DefaultNodeId);
            if (settings.DefaultNodeId is not null && exit is null) return Invalid("原固定节点已移除，请重新选择出口。");
            fallback = exit is null ? "默认出口：自动测速" : "默认出口：固定节点";
            if (settings.Chain)
            {
                var entry = subscriptions.FirstOrDefault(item => item.Id == settings.EntrySubscriptionId)?.Nodes
                    .FirstOrDefault(node => node.Id == settings.EntryNodeId);
                if (entry is null || exit is null) return Invalid("链式代理需要选择入口和出口两个固定节点。");
                if (chosen.Id == settings.EntrySubscriptionId && exit.Id == entry.Id)
                    return Invalid("入口和出口不能是同一节点。");
                if (entry.Protocol == "http" && exit.Protocol is "hysteria" or "hysteria2" or "tuic" or "wireguard")
                    return Invalid("HTTP 入口无法承载所选出口所需的 UDP。");
                fallback = "默认出口：链式代理";
            }
        }

        IReadOnlyList<DomainRoute> local = [];
        if (settings.Mode == RoutingMode.Rule)
        {
            if (settings.LocalRules.Length > 131072)
                return Unknown("自定义规则", "规则文本太长，未进行离线判断。");
            try { local = DomainRoute.Parse(settings.LocalRules); }
            catch (InvalidDataException) { return Invalid("自定义规则格式无效，请到设置检查规则文本。"); }
            if (local.Any(rule => rule.Kind.StartsWith("IP-", StringComparison.Ordinal) && !TryPrefix(rule.Value, out _)))
                return Invalid("自定义规则含不能由核心使用的 IP 网段。");

            // This validation is already used by the compiler; it never reads a provider payload.
            if (appRoutes.Any(route => route is null || route.ProcessName is null || route.Target is null))
                return Invalid("应用分流包含无效或已失效的规则，请返回分流页检查。");
            var byId = new Dictionary<string, SubscriptionRecord>(StringComparer.Ordinal);
            foreach (var profile in subscriptions)
                if (!byId.TryAdd(profile.Id, profile)) return Invalid("订阅标识重复，无法判断配置。");
            try { _ = ProcessRuleCompiler.Compile(appRoutes, byId); }
            catch (InvalidDataException) { return Invalid("应用分流包含无效或已失效的规则，请返回分流页检查。"); }
        }

        // The builder emits these DST-PORT clauses without a NETWORK condition in all three modes.
        if (settings.PortBlock)
        {
            if (input.Dst is null) return Unknown("端口拦截", "请输入目标端口，才能排除优先匹配的端口拦截。");
            if (input.Dst is >= 3478 and <= 3479 or >= 19302 and <= 19309)
                return Conclude("端口拦截", "提前匹配了当前配置的目的端口拦截规则。", "阻止");
        }
        if (settings.Mode == RoutingMode.Direct)
            return Conclude("直连模式", "此模式不使用应用、域名或地域分流。", fallback);
        if (settings.Mode == RoutingMode.Global)
            return Conclude("全局模式", "此模式忽略应用、域名和地域分流；端口拦截仍优先。", fallback);

        foreach (var rule in local.Where(rule => rule.Kind == "PROCESS-PATH"))
        {
            var verdict = MatchPath(input, rule.Value);
            if (verdict == Verdict.Unknown) return Unknown("应用路径规则", "请输入确切的应用完整路径，才能判断优先于文件名的规则。");
            if (verdict == Verdict.Yes) return Conclude("应用路径规则", "完整应用路径先于应用文件名匹配。", LocalTarget(rule.Target, fallback));
        }
        foreach (var route in appRoutes.OrderBy(route => route.ProcessName.Trim(), StringComparer.OrdinalIgnoreCase))
        {
            var verdict = input.Name is null ? Verdict.Unknown : CompareProcess(input.Name, route.ProcessName.Trim());
            if (verdict == Verdict.Unknown) return Unknown("应用名称规则", "请输入确切的应用文件名，才能排除优先匹配的应用规则。");
            if (verdict == Verdict.Yes)
                return Conclude("应用名称规则", "已命中保存的应用文件名规则。", route.Target.Kind switch
                {
                    RouteKind.Direct => "直连",
                    RouteKind.Block => "阻止",
                    RouteKind.Automatic => "应用指定：自动测速",
                    _ => "应用指定：固定节点",
                });
        }
        foreach (var rule in local.Where(rule => rule.Kind != "PROCESS-PATH"))
        {
            var (verdict, reason) = MatchLocal(input, rule);
            if (verdict == Verdict.Unknown) return Unknown("自定义规则", reason);
            if (verdict == Verdict.Yes) return Conclude("自定义规则", LocalDetail(rule.Kind), LocalTarget(rule.Target, fallback));
        }

        if (input.Address is null)
            return Unknown("私有网段", "仅凭域名无法排除私有网段规则；可填写已经知道的目标 IP，本功能不会解析地址。");
        if (InCidr(input.Address, "10.0.0.0/8") || InCidr(input.Address, "172.16.0.0/12") ||
            InCidr(input.Address, "192.168.0.0/16") || InCidr(input.Address, "fc00::/7"))
            return Conclude("私有网段", "目标 IP 匹配了内置私有网段规则。", "直连");
        if (settings.ChinaDirect)
            return Unknown("国内直连", "未读取地域规则库，无法排除国内直连先于默认出口匹配。");
        return Conclude("默认出口", "按所填信息未匹配更靠前的规则。", fallback);
    }

    private static RoutePreviewResult Match(string stage, string detail, string target) => new(RoutePreviewState.Match, stage, detail, target);
    private static RoutePreviewResult Unknown(string stage, string detail) => new(RoutePreviewState.Unknown, stage, detail);
    private static RoutePreviewResult Invalid(string detail) => new(RoutePreviewState.InvalidSettings, "检查分流配置", detail);

    private static bool TryRead(RoutePreviewDraft draft, out Parsed result, out string error)
    {
        result = new(null, null, null, null, null, null, null);
        error = "";
        if (!Field(draft.Application, 260) || !Field(draft.Destination, 253) || !Field(draft.Address, 64) ||
            !Field(draft.DestinationPort, 5) || !Field(draft.SourcePort, 5))
        { error = "输入超长或包含无效字符。"; return false; }
        string? name = null, path = null;
        var application = draft.Application.Trim();
        if (application.Length != 0)
        {
            try
            {
                if (application.Contains('/') || application.Contains('\\') || application.Contains(':'))
                {
                    if (application.Contains(',')) throw new InvalidDataException();
                    path = DomainRoute.Parse($"PROCESS-PATH,{application},DIRECT").Single().Value;
                    name = BaseName(path);
                }
                else name = application;
                _ = ProcessRuleCompiler.Compile([new() { ProcessName = name, DisplayName = "", Target = RouteTarget.Direct() }],
                    new Dictionary<string, SubscriptionRecord>());
            }
            catch (InvalidDataException) { error = "请输入 .exe 文件名或完整的 Windows 应用路径，不含通配符或逗号。"; return false; }
        }
        var destination = draft.Destination.Trim();
        var extra = draft.Address.Trim();
        IPAddress? ip = null;
        string? host = null;
        if (destination.Length != 0 && !TryIp(destination, out ip))
        {
            if (!AsciiHost(destination)) { error = "请输入域名或 IP，不要粘贴链接。国际域名请使用 ASCII 形式。"; return false; }
            host = destination;
        }
        if (extra.Length != 0)
        {
            if (!TryIp(extra, out var known) || (ip is not null && !ip.Equals(known)))
            { error = "请输入已知的目标 IP；两个目标 IP 不能不同。"; return false; }
            ip = known;
        }
        if (ip is null && host is null) { error = "请填写目标域名或 IP。"; return false; }
        if (!TryPort(draft.DestinationPort, out var dst) || !TryPort(draft.SourcePort, out var src))
        { error = "端口必须为 1–65535 的整数，也可以留空。"; return false; }
        if (draft.Protocol is not (null or "tcp" or "udp")) { error = "请选择 TCP、UDP 或未知。"; return false; }
        result = new(name, path, host, ip, dst, src, draft.Protocol);
        return true;
    }

    private static bool Field(string text, int max) => text.Trim().Length <= max && !text.Any(char.IsControl);

    private static bool TryPort(string source, out ushort? result)
    {
        result = null;
        source = source.Trim();
        if (source.Length == 0) return true;
        if (!ushort.TryParse(source, NumberStyles.None, CultureInfo.InvariantCulture, out var n) || n == 0) return false;
        result = n; return true;
    }

    private static bool AsciiHost(string value) =>
        !value.EndsWith('.') && value.Any(char.IsAsciiLetter) &&
        value.All(ch => char.IsAsciiLetterOrDigit(ch) || ch is '-' or '.') &&
        Uri.CheckHostName(value) == UriHostNameType.Dns;

    private static bool TryIp(string value, out IPAddress? address)
    {
        if (!TryAddress(value, out var parsed)) { address = null; return false; }
        address = parsed.IsIPv4MappedToIPv6 ? parsed.MapToIPv4() : parsed;
        return true;
    }

    private static bool TryAddress(string value, out IPAddress address)
    {
        address = IPAddress.None;
        if (value.Contains('%') || value.Contains('[') || value.Contains(']') || !IPAddress.TryParse(value, out var parsed)) return false;
        if (parsed.AddressFamily == AddressFamily.InterNetwork && !string.Equals(value, parsed.ToString(), StringComparison.Ordinal)) return false;
        if (parsed.AddressFamily == AddressFamily.InterNetworkV6 && value.Contains('.'))
        {
            var suffix = value[(value.LastIndexOf(':') + 1)..];
            if (!IPAddress.TryParse(suffix, out var v4) || !string.Equals(suffix, v4.ToString(), StringComparison.Ordinal)) return false;
        }
        address = parsed;
        return true;
    }

    private static string BaseName(string path) => path[(path.LastIndexOf('\\') + 1)..];

    private static Verdict MatchPath(Parsed input, string candidate)
    {
        if (input.Path is not null) return CompareProcess(input.Path, candidate);
        if (input.Name is not null && CompareProcess(input.Name, BaseName(candidate)) == Verdict.No) return Verdict.No;
        return Verdict.Unknown;
    }

    private static Verdict CompareProcess(string query, string configured)
    {
        if (query.Equals(configured, StringComparison.Ordinal)) return Verdict.Yes;
        if (query.All(char.IsAscii) && configured.All(char.IsAscii))
            return query.Equals(configured, StringComparison.OrdinalIgnoreCase) ? Verdict.Yes : Verdict.No;
        // Exact names are usable. For non-ASCII letter case variants, don't substitute .NET's fold for the core's.
        var x = query.EnumerateRunes().GetEnumerator();
        var y = configured.EnumerateRunes().GetEnumerator();
        var uncertain = false;
        while (x.MoveNext())
        {
            if (!y.MoveNext()) return Verdict.No;
            if (x.Current == y.Current) continue;
            var left = Rune.ToLowerInvariant(Rune.ToUpperInvariant(x.Current));
            var right = Rune.ToLowerInvariant(Rune.ToUpperInvariant(y.Current));
            if (left != right && Rune.ToLowerInvariant(x.Current) != Rune.ToLowerInvariant(y.Current)) return Verdict.No;
            uncertain |= x.Current.Value > 127 || y.Current.Value > 127;
        }
        return y.MoveNext() ? Verdict.No : uncertain ? Verdict.Unknown : Verdict.Yes;
    }

    private static (Verdict Verdict, string Reason) MatchLocal(Parsed input, DomainRoute rule)
    {
        static Verdict When(bool match) => match ? Verdict.Yes : Verdict.No;
        switch (rule.Kind)
        {
            case "DOMAIN":
            case "DOMAIN-SUFFIX":
            case "DOMAIN-KEYWORD":
                if (input.Host is not { } host) return (Verdict.Unknown, "有优先的域名规则。若已知道目标域名，请同时填写；不会尝试反查。");
                if (!rule.Value.All(char.IsAscii)) return (Verdict.Unknown, "规则包含非 ASCII 域名，需由核心确认其实际格式。");
                var lower = rule.Value.ToLowerInvariant();
                bool HostMatch(StringComparison cmp) => rule.Kind switch
                {
                    "DOMAIN" => host.Equals(lower, cmp),
                    "DOMAIN-SUFFIX" => host.Equals(lower, cmp) || host.EndsWith("." + lower, cmp),
                    _ => host.Contains(lower, cmp),
                };
                if (HostMatch(StringComparison.Ordinal)) return (Verdict.Yes, "");
                // The core lowercases the rule but compares RuleHost metadata literally.
                // A typed hostname with a case-fold-only match is not enough to assert which form the core will see.
                return HostMatch(StringComparison.OrdinalIgnoreCase)
                    ? (Verdict.Unknown, "域名大小写会影响此规则；请填写已确认的规范化域名。")
                    : (Verdict.No, "");
            case "IP-CIDR":
            case "IP-CIDR6":
                return input.Address is null
                    ? (Verdict.Unknown, "有优先的 IP 网段规则；请填写已经知道的目标 IP。")
                    : (When(InCidr(input.Address, rule.Value)), "");
            case "NETWORK":
                return input.Protocol is null ? (Verdict.Unknown, "有优先的协议规则；请选择 TCP 或 UDP。") :
                    (When(input.Protocol == rule.Value), "");
            case "DST-PORT":
                return input.Dst is null ? (Verdict.Unknown, "有优先的目标端口规则；请填写目标端口。") :
                    (When(Within(input.Dst.Value, rule.Value)), "");
            case "SRC-PORT":
                return input.Src is null ? (Verdict.Unknown, "有优先的源端口规则；请填写已知道的源端口。") :
                    (When(Within(input.Src.Value, rule.Value)), "");
            default: return (Verdict.Unknown, "此规则类别不能离线判断。");
        }
    }

    private static bool Within(ushort value, string range)
    {
        var parts = range.Split('-');
        return ushort.TryParse(parts[0], NumberStyles.None, CultureInfo.InvariantCulture, out var first) &&
            value >= first && (parts.Length == 1 ? value == first :
                ushort.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out var last) && value <= last);
    }

    private static bool TryPrefix(string cidr, out IPNetwork prefix)
    {
        prefix = default;
        var slash = cidr.LastIndexOf('/');
        if (slash < 0 || !TryAddress(cidr[..slash], out var raw) ||
            !int.TryParse(cidr[(slash + 1)..], NumberStyles.None, CultureInfo.InvariantCulture, out var bits)) return false;
        var bytes = raw.GetAddressBytes();
        if (bits < 0 || bits > bytes.Length * 8) return false;
        // The core accepts valid prefixes with host bits set and masks them for membership.
        for (var i = 0; i < bytes.Length; i++)
            bytes[i] &= (byte)(255 & (255 << (8 - Math.Clamp(bits - i * 8, 0, 8))));
        prefix = new IPNetwork(new IPAddress(bytes), bits);
        return true;
    }

    private static bool InCidr(IPAddress address, string cidr) =>
        TryPrefix(cidr, out var prefix) && address.AddressFamily == prefix.BaseAddress.AddressFamily && prefix.Contains(address);

    private static string LocalTarget(string target, string fallback) => target switch
    {
        "DIRECT" => "直连",
        "REJECT" => "阻止",
        _ => fallback,
    };

    private static string LocalDetail(string kind) => kind switch
    {
        "DOMAIN" => "匹配了精确域名规则。",
        "DOMAIN-SUFFIX" => "匹配了域名后缀规则。",
        "DOMAIN-KEYWORD" => "匹配了域名关键词规则。",
        "IP-CIDR" or "IP-CIDR6" => "匹配了自定义 IP 网段规则。",
        "NETWORK" => "匹配了网络协议规则。",
        _ => "匹配了自定义端口规则。",
    };
}
