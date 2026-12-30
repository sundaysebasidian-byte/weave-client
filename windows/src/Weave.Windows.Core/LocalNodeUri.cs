using System.Diagnostics.CodeAnalysis;
using System.Globalization;
using System.Net;
using System.Text;
using YamlDotNet.Core;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>Converts one locally pasted link using the original provider validation path.</summary>
internal static class LocalNodeUri
{
    private const int MaxLinkLength = 4096;
    private static readonly UTF8Encoding Utf8 = new(false, true);
    private static readonly HashSet<string> ShadowsocksCiphers = new(StringComparer.Ordinal)
    {
        "aes-128-gcm", "aes-192-gcm", "aes-256-gcm", "chacha20-ietf-poly1305",
        "xchacha20-ietf-poly1305", "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305"
    };

    internal static bool TryParse(string payload, [NotNullWhen(true)] out YamlMappingNode? document)
    {
        document = null;
        var link = payload.Trim();
        var split = link.IndexOf("://", StringComparison.Ordinal);
        if (split is < 2 or > 6) return false;
        var scheme = link[..split].ToLowerInvariant();
        if (scheme is not ("ss" or "trojan" or "socks5")) return false;
        try
        {
            document = Parse(link, split + 3, scheme);
            return true;
        }
        catch (Exception error) when (error is FormatException or ArgumentException)
        {
            throw Invalid();
        }
    }

    private static YamlMappingNode Parse(string link, int authorityStart, string scheme)
    {
        if (link.Length > MaxLinkLength || link.Any(char.IsControl) || link.Contains('\\') ||
            !Uri.TryCreate(link, UriKind.Absolute, out var uri) || uri.Scheme != scheme ||
            uri.HostNameType is not (UriHostNameType.Dns or UriHostNameType.IPv4 or UriHostNameType.IPv6))
            throw Invalid();

        var end = link.IndexOfAny(['/', '?', '#'], authorityStart);
        if (end < 0) end = link.Length;
        if (end < link.Length && link[end] == '/' && end + 1 < link.Length && link[end + 1] is not ('?' or '#'))
            throw Invalid();

        var authority = link[authorityStart..end];
        var at = authority.LastIndexOf('@');
        var userInfo = at < 0 ? "" : authority[..at];
        if (userInfo.Contains('@')) throw Invalid();

        var address = authority[(at + 1)..];
        var colon = address.LastIndexOf(':');
        if (colon <= 0 ||
            !int.TryParse(address[(colon + 1)..], NumberStyles.None, CultureInfo.InvariantCulture, out var port) ||
            port is < 1 or > 65535 || uri.Port != port)
            throw Invalid();

        var host = address[..colon];
        if (host.Contains('%') || host.Any(char.IsWhiteSpace)) throw Invalid();
        string server;
        if (uri.HostNameType == UriHostNameType.IPv6)
        {
            if (!host.StartsWith('[') || !host.EndsWith(']') || !IPAddress.TryParse(host[1..^1], out var ipv6))
                throw Invalid();
            server = ipv6.ToString();
        }
        else
        {
            if (host.Contains(':')) throw Invalid();
            server = uri.IdnHost;
        }
        if (server.Length is 0 or > 253) throw Invalid();

        var fragmentAt = link.IndexOf('#', end);
        var queryAt = link.IndexOf('?', end);
        if (fragmentAt >= 0 && queryAt > fragmentAt) queryAt = -1;
        var fragment = fragmentAt < 0 ? "" : Decode(link[(fragmentAt + 1)..]).Trim();
        if (fragment.Length > 160) throw Invalid();
        var name = fragment.Length == 0 ? server : fragment;
        var node = new YamlMappingNode();
        AddString(node, "name", name);
        AddString(node, "type", scheme);
        AddString(node, "server", server);
        node.Add("port", new YamlScalarNode(port.ToString(CultureInfo.InvariantCulture)) { Style = ScalarStyle.Plain });

        if (queryAt >= 0)
        {
            if (scheme != "trojan") throw Invalid();
            var query = link[(queryAt + 1)..(fragmentAt < 0 ? link.Length : fragmentAt)];
            if (!query.StartsWith("sni=", StringComparison.Ordinal) || query.Contains('&')) throw Invalid();
            var sni = new IdnMapping().GetAscii(Decode(query[4..]));
            if (sni.Length is 0 or > 253 || Uri.CheckHostName(sni) != UriHostNameType.Dns)
                throw Invalid();
            AddString(node, "sni", sni);
        }

        switch (scheme)
        {
            case "ss":
                var credential = Decode(userInfo, requireNonEmpty: true);
                if (!credential.Contains(':'))
                {
                    if (!credential.All(c => char.IsAsciiLetterOrDigit(c) || c is '+' or '/' or '-' or '_' or '='))
                        throw Invalid();
                    var encoded = credential.Replace('-', '+').Replace('_', '/');
                    credential = CheckedText(Utf8.GetString(Convert.FromBase64String(
                        encoded.PadRight(encoded.Length + (4 - encoded.Length % 4) % 4, '='))));
                }
                var cipherEnd = credential.IndexOf(':');
                if (cipherEnd <= 0 || !ShadowsocksCiphers.Contains(credential[..cipherEnd]) || cipherEnd + 1 == credential.Length)
                    throw Invalid();
                AddString(node, "cipher", credential[..cipherEnd]);
                AddString(node, "password", credential[(cipherEnd + 1)..]);
                break;
            case "trojan":
                AddString(node, "password", Decode(userInfo, requireNonEmpty: true));
                break;
            case "socks5":
                if (at >= 0)
                {
                    var separator = userInfo.IndexOf(':');
                    if (separator <= 0) throw Invalid();
                    AddString(node, "username", Decode(userInfo[..separator], requireNonEmpty: true));
                    AddString(node, "password", Decode(userInfo[(separator + 1)..], requireNonEmpty: true));
                }
                break;
        }
        return new YamlMappingNode(new YamlScalarNode("proxies"), new YamlSequenceNode(node));
    }

    private static void AddString(YamlMappingNode node, string key, string value) =>
        node.Add(key, new YamlScalarNode(value) { Style = ScalarStyle.DoubleQuoted });

    private static string Decode(string value, bool requireNonEmpty = false)
    {
        if (requireNonEmpty && value.Length == 0) throw Invalid();
        using var bytes = new MemoryStream();
        var start = 0;
        for (var cursor = 0; cursor < value.Length; cursor++)
        {
            if (value[cursor] != '%') continue;
            bytes.Write(Utf8.GetBytes(value[start..cursor]));
            if (cursor + 2 >= value.Length || !byte.TryParse(value.AsSpan(cursor + 1, 2),
                    NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out var b))
                throw Invalid();
            bytes.WriteByte(b);
            cursor += 2;
            start = cursor + 1;
        }
        bytes.Write(Utf8.GetBytes(value[start..]));
        return CheckedText(Utf8.GetString(bytes.GetBuffer(), 0, (int)bytes.Length));
    }

    private static string CheckedText(string value)
    {
        if (value.Any(char.IsControl)) throw Invalid();
        return value;
    }

    private static InvalidDataException Invalid() => new(L.T(
        "节点链接不受支持或格式无效；请粘贴一个 Shadowsocks、Trojan 或 SOCKS5 节点链接。"));
}
