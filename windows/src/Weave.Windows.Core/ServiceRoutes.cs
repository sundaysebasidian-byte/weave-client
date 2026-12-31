using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>
/// An exit for a group of websites. <paramref name="Entries"/> is empty for the built-in groups, whose lists come with the app.
/// With a <paramref name="Source"/> they are a <see cref="RuleList"/> downloaded from that address, which the service sees as empty.
/// </summary>
public sealed record ServiceRoute(string Id, string Name, string Entries, RouteTarget Target, string? Source = null, DateTimeOffset? Updated = null)
{
    internal bool FromList => Source is not null;
    internal bool BuiltIn => ServiceCatalog.Ids.Contains(Id);
    internal string DisplayName => BuiltIn ? ServiceCatalog.Name(Id) : Name;

    /// <summary>Places that look for uses of a subscription or node treat this like the rule of an app.</summary>
    internal WindowsAppRoute AsAppRoute() => new() { ProcessName = Id, DisplayName = DisplayName, Target = Target };
}

/// <summary>The websites of each built-in group. The same file as in the Android app.</summary>
internal static class ServiceCatalog
{
    /// <summary>Lists overlap, so the first group in this order wins.</summary>
    internal static readonly string[] Ids = ["ai", "messaging", "streaming", "social", "games", "development"];

    private static readonly Lazy<Dictionary<string, List<string>>> Lists = new(Read);

    internal static string Name(string id) => id switch
    {
        "ai" => "AI", "messaging" => L.T("即时通讯"), "streaming" => L.T("流媒体"), "social" => L.T("社交"), "games" => L.T("游戏"), "development" => L.T("开发"),
        _ => throw new ArgumentOutOfRangeException(nameof(id)),
    };

    internal static IReadOnlyList<string> Domains(string id) => Lists.Value[id];
    internal static IReadOnlyList<string> Networks(string id) => Lists.Value.GetValueOrDefault(id + "/ip") ?? [];

    private static Dictionary<string, List<string>> Read()
    {
        using var stream = typeof(ServiceCatalog).Assembly.GetManifestResourceStream("Weave.Windows.Core.services.txt")!;
        using var reader = new StreamReader(stream);
        if (reader.ReadLine() != "weave-services 1") throw new InvalidDataException("Unknown service catalog.");
        var lists = new Dictionary<string, List<string>>(StringComparer.Ordinal);
        List<string>? section = null;
        reader.ReadLine(); // the date
        while (reader.ReadLine() is { } line)
        {
            if (line.StartsWith('@')) lists[line[1..]] = section = [];
            else if (line.Length > 0) section!.Add(line);
        }
        return lists;
    }
}

internal static partial class ServiceRoutes
{
    internal const int MaxCustom = 32;
    private const int MaxEntries = 512;
    // The service takes at most 40 MiB, most of which may be nodes.
    private const int MaxListCharacters = 12 * 1024 * 1024;

    [GeneratedRegex("^c-[0-9a-f]{12}$")]
    private static partial Regex CustomId();

    internal static string NewId() => "c-" + Guid.NewGuid().ToString("N")[..12];

    /// <summary>One website or network per line. Throws a message for the user, which names the line.</summary>
    internal static string NormalizeEntries(string text)
    {
        var entries = new List<string>();
        foreach (var part in text.Split(['\n', '\r', ',', '，', ' ', '\t'], StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
        {
            var entry = part.Contains('/') && !part.Contains("://", StringComparison.Ordinal) && IPNetwork.TryParse(part, out var network)
                ? network.ToString() : Domain(part) ?? throw new InvalidDataException(L.F($"无法识别“{Shorten(part)}”，请填写域名或 IP 网段。"));
            if (!entries.Contains(entry, StringComparer.Ordinal)) entries.Add(entry);
        }
        if (entries.Count is 0 or > MaxEntries) throw new InvalidDataException(L.F($"请填写 1 到 {MaxEntries} 个域名或 IP 网段。"));
        return string.Join('\n', entries);
    }

    /// <summary>Accepts what people copy: an address with a scheme and path, or a wildcard.</summary>
    private static string? Domain(string text)
    {
        var value = text.IndexOf("://", StringComparison.Ordinal) is >= 0 and var scheme ? text[(scheme + 3)..] : text;
        value = value.Before('/').Before(':').ToLowerInvariant().Trim('.');
        if (value.StartsWith("+.", StringComparison.Ordinal) || value.StartsWith("*.", StringComparison.Ordinal)) value = value[2..];
        try { value = new IdnMapping().GetAscii(value); }
        catch (ArgumentException) { return null; }
        return Uri.CheckHostName(value) == UriHostNameType.Dns && value.All(character => char.IsAsciiLetterOrDigit(character) || character is '.' or '-' or '_') ? value : null;
    }

    private static string Shorten(string text) => text.Length > 40 ? text[..40] + "…" : text;

    /// <summary>Checks what the user interface already guarantees, because the service must not trust it.</summary>
    internal static void Validate(IReadOnlyList<ServiceRoute> routes)
    {
        if (routes.Count > MaxCustom + ServiceCatalog.Ids.Length || routes.Select(route => route.Id).Distinct(StringComparer.Ordinal).Count() != routes.Count ||
            routes.Any(route => route.BuiltIn ? route.Entries.Length != 0 || route.FromList :
                !CustomId().IsMatch(route.Id) || (route.FromList ? !RuleList.IsValid(route.Entries) : NormalizeEntries(route.Entries) != route.Entries)) ||
            routes.Where(route => route.FromList).Sum(route => (long)route.Entries.Length) > MaxListCharacters)
            throw new InvalidDataException(L.T("网站分组无效，请重新保存。"));
    }

    // A group of the user's own is more specific than a built-in list.
    private static IEnumerable<ServiceRoute> Ordered(IReadOnlyList<ServiceRoute> routes) =>
        routes.Where(route => !route.BuiltIn).Concat(ServiceCatalog.Ids.Select(id => routes.FirstOrDefault(route => route.Id == id)).OfType<ServiceRoute>());

    internal static void AppendProviders(StringBuilder builder, IReadOnlyList<ServiceRoute> routes)
    {
        var used = routes.Where(route => route.BuiltIn || route.FromList).ToArray();
        if (used.Length == 0) return;
        builder.AppendLine("rule-providers:");
        foreach (var route in used)
        {
            if (route.FromList)
            {
                foreach (var part in RuleList.Providers(route.Entries)) Append("weave-" + route.Id + part.Suffix, part.Behavior, part.Entries);
                continue;
            }
            Append("weave-" + route.Id, "domain", ServiceCatalog.Domains(route.Id));
            if (ServiceCatalog.Networks(route.Id) is { Count: > 0 } networks) Append("weave-" + route.Id + "-ip", "ipcidr", networks);
        }

        void Append(string name, string behavior, IReadOnlyList<string> entries)
        {
            builder.AppendLine($"  {name}:").AppendLine("    type: inline").AppendLine($"    behavior: {behavior}").AppendLine("    payload:");
            foreach (var entry in entries) builder.AppendLine($"      - '{entry}'");
        }
    }

    internal static IEnumerable<string> Rules(IReadOnlyList<ServiceRoute> routes, IReadOnlyDictionary<string, SubscriptionRecord> subscriptions, IReadOnlySet<string>? namedGroupIds = null)
    {
        foreach (var route in Ordered(routes))
        {
            var exit = ProcessRuleCompiler.CompileTarget(route.Target, subscriptions, route.DisplayName, namedGroupIds);
            // Never resolve a name only to compare its address.
            if (route.BuiltIn)
            {
                yield return $"RULE-SET,weave-{route.Id},{exit}";
                if (ServiceCatalog.Networks(route.Id).Count > 0) yield return $"RULE-SET,weave-{route.Id}-ip,{exit},no-resolve";
            }
            else if (route.FromList)
                foreach (var part in RuleList.Providers(route.Entries))
                    yield return $"RULE-SET,weave-{route.Id}{part.Suffix},{exit}{(part.Behavior == "ipcidr" ? ",no-resolve" : "")}";
            else foreach (var entry in route.Entries.Split('\n'))
                yield return !entry.Contains('/') ? $"DOMAIN-SUFFIX,{entry},{exit}" : $"{(entry.Contains(':') ? "IP-CIDR6" : "IP-CIDR")},{entry},{exit},no-resolve";
        }
    }
}

/// <summary>Lines of "name = address" for a private host, or "name = encrypted DNS" for a zone with its own resolver.</summary>
internal sealed record NameRules(IReadOnlyList<(string Name, string[] Addresses)> Hosts, IReadOnlyList<(string Name, string Resolver)> Resolvers)
{
    internal static readonly NameRules None = new([], []);

    /// <summary>Throws a message for the user, which names the line.</summary>
    internal static NameRules Parse(string? text)
    {
        if (string.IsNullOrWhiteSpace(text)) return None;
        var (hosts, resolvers) = (new List<(string, string[])>(), new List<(string, string)>());
        var names = new HashSet<string>(StringComparer.Ordinal);
        var number = 0;
        foreach (var raw in text.Split('\n'))
        {
            number++;
            var line = raw.Trim();
            if (line.Length == 0 || line[0] == '#') continue;
            var (name, value) = (line.Before('=').Trim().ToLowerInvariant(), line.After('=').Trim());
            var plain = name.StartsWith("*.", StringComparison.Ordinal) || name.StartsWith("+.", StringComparison.Ordinal) ? name[2..] : name;
            if (Uri.CheckHostName(plain) != UriHostNameType.Dns || !plain.All(character => char.IsAsciiLetterOrDigit(character) || character is '.' or '-' or '_') || !names.Add(name))
                throw new InvalidDataException(L.F($"第 {number} 行：域名无效或重复。"));
            if (MihomoConfigBuilder.IsSupportedCustomDnsEndpoint(value)) resolvers.Add((name == plain ? "+." + name : name, value));
            else if (value.StartsWith("udp://", StringComparison.Ordinal) && IPAddress.TryParse(value[6..].Trim('[', ']'), out var server) && server.ScopeIdOrNone() == 0)
                resolvers.Add((name == plain ? "+." + name : name, server.AddressFamily == AddressFamily.InterNetworkV6 ? $"[{server}]:53" : server.ToString()));
            else
            {
                var addresses = value.Split(',', StringSplitOptions.TrimEntries);
                if (addresses.Length > 8 || !addresses.All(item => IPAddress.TryParse(item, out var address) && address.ToString() == item.ToLowerInvariant() && address.ScopeIdOrNone() == 0))
                    throw new InvalidDataException(L.F($"第 {number} 行：等号后面填 IP、加密 DNS 地址或 udp://IP。"));
                hosts.Add((name, addresses.Select(item => item.ToLowerInvariant()).ToArray()));
            }
            if (names.Count > 256) throw new InvalidDataException(L.T("域名解析最多 256 条。"));
        }
        return new(hosts, resolvers);
    }
}

file static class AddressExtensions
{
    internal static long ScopeIdOrNone(this IPAddress address) => address.AddressFamily == AddressFamily.InterNetworkV6 ? address.ScopeId : 0;
}
