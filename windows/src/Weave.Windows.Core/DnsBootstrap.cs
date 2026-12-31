using System.Net;

namespace Weave.Windows.Core;

public enum DnsBootstrapProfile { Balanced, Cloudflare, AliDns, Custom }

internal static class DnsBootstrap
{
    internal const string CloudflareAddress = "https://1.1.1.1/dns-query";
    internal const string AliAddress = "https://223.5.5.5/dns-query";
    internal static string[] Endpoints(DnsBootstrapProfile profile, string? custom) => profile switch
    {
        DnsBootstrapProfile.Balanced => [AliAddress, CloudflareAddress],
        DnsBootstrapProfile.Cloudflare => [CloudflareAddress],
        DnsBootstrapProfile.AliDns => [AliAddress],
        DnsBootstrapProfile.Custom when ValidCustom(custom) => [custom!],
        _ => throw new InvalidDataException(L.T("节点解析必须使用有效公网 IP 的 HTTPS 或 TLS 地址"))
    };

    // Mihomo default-nameserver resolves resolver hostnames. A hostname here
    // can create recursion; a private/normalizing address can reach an
    // unintended destination when used by the privileged service.
    // Keep the original HTTPS/TLS check and no certificate-verification flags.
    internal static bool ValidCustom(string? input)
    {
        if (!MihomoConfigBuilder.IsSupportedCustomDnsEndpoint(input) ||
            !Uri.TryCreate(input, UriKind.Absolute, out var uri) ||
            uri.HostNameType is not (UriHostNameType.IPv4 or UriHostNameType.IPv6) || uri.Port == 0) return false;
        var from = input!.IndexOf("://", StringComparison.Ordinal) + 3;
        var slash = input.IndexOf('/', from);
        var authority = input[from..(slash < 0 ? input.Length : slash)];
        string literal;
        if (uri.HostNameType == UriHostNameType.IPv6)
        {
            var close = authority.IndexOf(']');
            if (!authority.StartsWith('[') || close <= 1) return false;
            literal = authority[1..close];
        }
        else literal = authority.Split(':', 2)[0];
        if (literal.Contains('%') || !IPAddress.TryParse(literal, out var address) ||
            !address.ToString().Equals(literal, StringComparison.OrdinalIgnoreCase) ||
            !PublicSubscriptionAddress.IsPublic(address)) return false;
        return true;
    }

    internal static string LabelKey(DnsBootstrapProfile profile) => profile switch
    {
        DnsBootstrapProfile.Balanced => "双解析器 · 默认",
        DnsBootstrapProfile.Cloudflare => "Cloudflare",
        DnsBootstrapProfile.AliDns => "AliDNS",
        DnsBootstrapProfile.Custom => "自订加密节点解析",
        _ => "节点解析待检查"
    };
}
