using System.Globalization;
using System.Net;
using System.Net.Sockets;

namespace Weave.Windows.Core;

// Offline evaluation of custom draft rules only. Runtime may have earlier
// STUN/application rules, sniffing or DNS metadata, or a non-rule mode.
internal sealed class DomainRulePreview
{
    internal enum Missing
    {
        None, Host, Address, Process, Network, SourcePort, DestinationPort,
        UnicodeRule, UnicodeProcessComparison
    }
    internal enum Outcome { NoInput, NoMatch, Match, Possible }
    internal readonly record struct Input(string? HostOrIp, string? DestinationIp,
        string? ProcessPath, string? Network, string? SourcePort, string? DestinationPort);
    internal readonly record struct Result(Outcome Outcome, DomainRoute.Located? First,
        Missing Missing, DomainRoute.Located? LaterMatch);
    private sealed record Metadata(string? Host, IPAddress? Address, string? Process, string? Network,
        ushort? SourcePort, ushort? DestinationPort)
    {
        internal bool HasAny => Host is not null || Address is not null || Process is not null ||
            Network is not null || SourcePort.HasValue || DestinationPort.HasValue;
    }
    private readonly IReadOnlyList<DomainRoute.Located> _rules;
    private DomainRulePreview(IReadOnlyList<DomainRoute.Located> rules) => _rules = rules;
    internal static DomainRulePreview Parse(string draft) =>
        new(DomainRoute.ParseLocated(draft).OrderBy(x => x.Rule.Kind == "PROCESS-PATH" ? 0 : 1).ToArray());

    internal Result Evaluate(Input input)
    {
        var m = ParseInput(input);
        if (!m.HasAny) return new(Outcome.NoInput, null, Missing.None, null);
        DomainRoute.Located? possible = null;
        Missing missing = Missing.None;
        foreach (var located in _rules)
        {
            var (matched, unknown) = Match(located.Rule, m);
            if (matched)
                return possible is null
                    ? new(Outcome.Match, located, Missing.None, null)
                    : new(Outcome.Possible, possible, missing, located);
            if (unknown != Missing.None && possible is null) { possible = located; missing = unknown; }
        }
        return possible is null
            ? new(Outcome.NoMatch, null, Missing.None, null)
            : new(Outcome.Possible, possible, missing, null);
    }

    private static Metadata ParseInput(Input input)
    {
        static string? Clean(string? value) => string.IsNullOrWhiteSpace(value) ? null : value.Trim();
        string? host = null, process = null, net = Clean(input.Network)?.ToLowerInvariant();
        IPAddress? address = null;
        if (Clean(input.HostOrIp) is { } destination)
        {
            if (IPAddress.TryParse(destination, out _)) address = StrictAddress(destination);
            else
            {
                if (destination.Length > 253 || destination.Any(c => char.IsControl(c) || char.IsWhiteSpace(c)) ||
                    Uri.CheckHostName(destination) != UriHostNameType.Dns)
                    throw new InvalidDataException(L.T("请输入域名或完整 IP，不要输入网址、端口或路径。"));
                try
                {
                    // Define the simulated host explicitly; no resolver,
                    // filesystem lookup or actual sniffed host is involved.
                    host = new IdnMapping().GetAscii(destination).ToLowerInvariant();
                    if (host.Length > 253 || host.Any(c => !char.IsAscii(c))) throw new ArgumentException();
                }
                catch (ArgumentException error)
                { throw new InvalidDataException(L.T("请输入有效的域名。"), error); }
            }
        }
        if (Clean(input.DestinationIp) is { } ip)
        {
            var explicitIp = StrictAddress(ip);
            if (address is not null && !address.Equals(explicitIp))
                throw new InvalidDataException(L.T("目标 IP 与上方输入的 IP 不一致。"));
            address = explicitIp;
        }
        if (Clean(input.ProcessPath) is { } path)
        {
            if (path.Contains(',') || path.Any(char.IsControl))
                throw new InvalidDataException(L.T("请输入本机 .exe 文件的完整路径，不支持相对路径或通配符"));
            var rule = DomainRoute.Parse("PROCESS-PATH," + path + ",DIRECT");
            process = rule.Single().Value;
        }
        if (net is not null && net is not ("tcp" or "udp"))
            throw new InvalidDataException(L.T("网络类型必须是 TCP 或 UDP"));
        return new(host, address, process, net, Port(Clean(input.SourcePort)), Port(Clean(input.DestinationPort)));
    }
    private static ushort? Port(string? s)
    {
        if (s is null) return null;
        if (ushort.TryParse(s, NumberStyles.None, CultureInfo.InvariantCulture, out var n) && n > 0) return n;
        throw new InvalidDataException(L.T("请输入 1–65535 的端口号。"));
    }
    private static IPAddress StrictAddress(string s)
    {
        if (s.Any(c => !char.IsAsciiHexDigit(c) && c is not (':' or '.')) ||
            !IPAddress.TryParse(s, out var address))
            throw new InvalidDataException(L.T("请输入完整且有效的 IPv4 或 IPv6 地址。"));
        if (address.AddressFamily == AddressFamily.InterNetwork && s != address.ToString())
            throw new InvalidDataException(L.T("请输入完整且有效的 IPv4 或 IPv6 地址。"));
        if (address.AddressFamily == AddressFamily.InterNetworkV6 && s.Contains('.'))
        {
            var tail = s[(s.LastIndexOf(':') + 1)..];
            if (!IPAddress.TryParse(tail, out var embedded) || embedded.AddressFamily != AddressFamily.InterNetwork ||
                tail != embedded.ToString())
                throw new InvalidDataException(L.T("请输入完整且有效的 IPv4 或 IPv6 地址。"));
        }
        // The simulated destination follows Mihomo Metadata.SetRemoteAddr
        // and SetRemoteAddress: both unmap an IPv4-mapped IPv6 destination
        // before custom rules see DstIP. Validate lexical input first, then
        // normalize so the direct and explicit-IP representations agree.
        return address.IsIPv4MappedToIPv6 ? address.MapToIPv4() : address;
    }
    private static (bool, Missing) Match(DomainRoute rule, Metadata m)
    {
        switch (rule.Kind)
        {
            case "DOMAIN":
            case "DOMAIN-SUFFIX":
            case "DOMAIN-KEYWORD":
                if (m.Host is null) return (false, Missing.Host);
                // Go lowercases Unicode rule payloads; the preview's normalized
                // ASCII/Punycode metadata cannot safely emulate all Unicode
                // folding from a raw Unicode rule.
                if (rule.Value.Any(c => !char.IsAscii(c))) return (false, Missing.UnicodeRule);
                var domain = rule.Value.ToLowerInvariant();
                return (rule.Kind switch
                {
                    "DOMAIN" => m.Host == domain,
                    "DOMAIN-SUFFIX" => m.Host == domain || m.Host.EndsWith("." + domain, StringComparison.Ordinal),
                    _ => m.Host.Contains(domain, StringComparison.Ordinal)
                }, Missing.None);
            case "PROCESS-PATH":
                if (m.Process is null) return (false, Missing.Process);
                if (m.Process == rule.Value) return (true, Missing.None);
                if (m.Process.Any(c => !char.IsAscii(c)) || rule.Value.Any(c => !char.IsAscii(c)))
                    return (false, Missing.UnicodeProcessComparison);
                return (m.Process.Equals(rule.Value, StringComparison.OrdinalIgnoreCase), Missing.None);
            case "NETWORK":
                return m.Network is null ? (false, Missing.Network) : (m.Network == rule.Value, Missing.None);
            case "SRC-PORT":
            case "DST-PORT":
                var source = rule.Kind == "SRC-PORT";
                var port = source ? m.SourcePort : m.DestinationPort;
                if (!port.HasValue) return (false, source ? Missing.SourcePort : Missing.DestinationPort);
                var parts = rule.Value.Split('-');
                var low = ushort.Parse(parts[0], CultureInfo.InvariantCulture);
                var high = parts.Length == 1 ? low : ushort.Parse(parts[1], CultureInfo.InvariantCulture);
                return (port >= low && port <= high, Missing.None);
            case "IP-CIDR":
            case "IP-CIDR6":
                // Every current user IP-CIDR rule compiles with no-resolve.
                // An omitted destination IP is unknown, never a DNS lookup.
                return m.Address is null ? (false, Missing.Address)
                    : (Contains(rule.Value, m.Address), Missing.None);
            default:
                throw new InvalidOperationException("Unexpected validated custom route kind.");
        }
    }
    private static bool Contains(string cidr, IPAddress address)
    {
        var fields = cidr.Split('/');
        var net = IPAddress.Parse(fields[0]);
        if (net.AddressFamily != address.AddressFamily) return false;
        int bits = int.Parse(fields[1], CultureInfo.InvariantCulture);
        var left = net.GetAddressBytes(); var right = address.GetAddressBytes();
        for (int i = 0; i < bits / 8; i++) if (left[i] != right[i]) return false;
        if ((bits & 7) == 0) return true;
        int mask = 0xff << (8 - (bits & 7));
        int next = bits / 8;
        return (left[next] & mask) == (right[next] & mask);
    }
}
