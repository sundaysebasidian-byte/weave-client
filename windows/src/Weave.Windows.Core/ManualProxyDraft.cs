using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;
using YamlDotNet.Core;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

// Intentionally a small verified structured entry surface. Other protocols and
// advanced options remain available through the existing YAML/link importer.
internal enum ManualProxyProtocol { Socks5, Http, Https }
internal enum ManualProxyField { Protocol, Name, Host, Port, Username, Password, ServerName }

internal sealed class ManualProxyValidationException(ManualProxyField field) : ArgumentException(Describe(field, L.Language))
{
    internal ManualProxyField Field { get; } = field;
    internal static string Describe(ManualProxyField field, string language) => (field, language == "en") switch
    {
        (ManualProxyField.Protocol, true) => "Choose SOCKS5, HTTP or HTTPS.",
        (ManualProxyField.Protocol, false) => "请选择 SOCKS5、HTTP 或 HTTPS。",
        (ManualProxyField.Name, true) => "Enter a node name (1–64 characters without control characters).",
        (ManualProxyField.Name, false) => "请输入 1–64 个字符的节点名称，不含控制字符。",
        (ManualProxyField.Host, true) => "Enter a valid hostname or IPv4/IPv6 address, without a scheme or port.",
        (ManualProxyField.Host, false) => "请输入有效域名或 IPv4/IPv6 地址，不含协议或端口。",
        (ManualProxyField.Port, true) => "Enter a port from 1 to 65535 using decimal digits.",
        (ManualProxyField.Port, false) => "请输入 1–65535 的十进制端口。",
        (ManualProxyField.Username, true) => "Enter a valid username with the password, or leave both empty.",
        (ManualProxyField.Username, false) => "请输入有效用户名及密码，或两者都留空。",
        (ManualProxyField.Password, true) => "Enter a valid password with the username, or leave both empty.",
        (ManualProxyField.Password, false) => "请输入有效密码及用户名，或两者都留空。",
        (ManualProxyField.ServerName, true) => "TLS server name is optional for HTTPS; enter a DNS name only.",
        (ManualProxyField.ServerName, false) => "HTTPS 的 TLS 服务器名称可选，仅支持域名。",
        _ => throw new ArgumentOutOfRangeException(nameof(field)),
    };
}

// Not a record: never synthesize ToString() containing credentials or payload.
internal sealed class ManualProxyMaterial(string name, string providerYaml)
{
    internal string Name { get; } = name;
    internal string ProviderYaml { get; } = providerYaml;
}

internal static class ManualProxyDraft
{
    private static readonly UTF8Encoding Utf8 = new(false, true);

    internal static ManualProxyMaterial Build(ManualProxyProtocol protocol, string name, string host,
        string port, string username, string password, string serverName)
    {
        if (protocol is not (ManualProxyProtocol.Socks5 or ManualProxyProtocol.Http or ManualProxyProtocol.Https))
            throw new ManualProxyValidationException(ManualProxyField.Protocol);
        name = CheckedTrim(name, 64, ManualProxyField.Name);
        if (name.Length == 0) throw new ManualProxyValidationException(ManualProxyField.Name);
        host = CanonicalHost(host, ManualProxyField.Host, dnsOnly: false);
        port = CheckedTrim(port, 5, ManualProxyField.Port);
        if (!int.TryParse(port, NumberStyles.None, CultureInfo.InvariantCulture, out var number) ||
            number is < 1 or > 65535 || number.ToString(CultureInfo.InvariantCulture) != port)
            throw new ManualProxyValidationException(ManualProxyField.Port);

        CheckedCredential(username, ManualProxyField.Username);
        CheckedCredential(password, ManualProxyField.Password);
        if (username.Length == 0 && password.Length != 0)
            throw new ManualProxyValidationException(ManualProxyField.Username);
        if (username.Length != 0 && password.Length == 0)
            throw new ManualProxyValidationException(ManualProxyField.Password);
        // An HTTP Basic username cannot contain its wire delimiter ':'.
        if (protocol != ManualProxyProtocol.Socks5 && username.Contains(':'))
            throw new ManualProxyValidationException(ManualProxyField.Username);

        serverName = CheckedTrim(serverName, 253, ManualProxyField.ServerName);
        if (serverName.Length != 0)
        {
            if (protocol != ManualProxyProtocol.Https)
                throw new ManualProxyValidationException(ManualProxyField.ServerName);
            serverName = CanonicalHost(serverName, ManualProxyField.ServerName, dnsOnly: true);
        }

        var proxy = new YamlMappingNode();
        String(proxy, "name", name);
        String(proxy, "type", protocol == ManualProxyProtocol.Socks5 ? "socks5" : "http");
        String(proxy, "server", host);
        Plain(proxy, "port", number.ToString(CultureInfo.InvariantCulture));
        if (protocol == ManualProxyProtocol.Socks5) Plain(proxy, "udp", "false");
        else Plain(proxy, "tls", protocol == ManualProxyProtocol.Https ? "true" : "false");
        if (username.Length != 0)
        {
            String(proxy, "username", username);
            String(proxy, "password", password);
        }
        if (serverName.Length != 0) String(proxy, "sni", serverName);
        // Use the existing real Clash parser and runtime field security gate,
        // not text interpolation or a parallel provider schema.
        var root = new YamlMappingNode(new YamlScalarNode("proxies"), new YamlSequenceNode(proxy));
        var parsed = ClashPayloadParser.Parse(root);
        var preview = new SubscriptionRecord
        {
            Id = "manual-preview", Name = name, Source = AnonymousClipboardImport.ManualSource,
            Payload = parsed.ProviderYaml, ProviderYaml = parsed.ProviderYaml, Nodes = parsed.Nodes,
        };
        return new(name, ProxyProviderSecurity.Validate(preview));
    }

    private static void CheckedCredential(string value, ManualProxyField field)
    {
        if (value is null || value.Length > 255 || !ValidText(value)) throw new ManualProxyValidationException(field);
        try { if (Utf8.GetByteCount(value) > 255) throw new ManualProxyValidationException(field); }
        catch (EncoderFallbackException) { throw new ManualProxyValidationException(field); }
    }

    private static string CheckedTrim(string value, int max, ManualProxyField field)
    {
        if (value is null || value.Length > max || !ValidText(value))
            throw new ManualProxyValidationException(field);
        return value.Trim();
    }

    private static bool ValidText(string value)
    {
        try { _ = Utf8.GetByteCount(value); }
        catch (EncoderFallbackException) { return false; }
        foreach (var rune in value.EnumerateRunes())
            if (Rune.GetUnicodeCategory(rune) is UnicodeCategory.Control or UnicodeCategory.Format)
                return false;
        return true;
    }

    private static string CanonicalHost(string value, ManualProxyField field, bool dnsOnly)
    {
        var host = CheckedTrim(value, 253, field);
        if (host.Length == 0 || host.Contains('%') || host.Any(char.IsWhiteSpace))
            throw new ManualProxyValidationException(field);
        bool brackets = host.StartsWith('[') || host.EndsWith(']');
        if (brackets)
        {
            if (!host.StartsWith('[') || !host.EndsWith(']') || dnsOnly)
                throw new ManualProxyValidationException(field);
            var literal = host[1..^1];
            if (!IPAddress.TryParse(literal, out var ip) || ip.AddressFamily != AddressFamily.InterNetworkV6)
                throw new ManualProxyValidationException(field);
            return ip.ToString();
        }
        if (IPAddress.TryParse(host, out var address))
        {
            if (dnsOnly || address.AddressFamily == AddressFamily.InterNetwork && host != address.ToString())
                throw new ManualProxyValidationException(field);
            return address.ToString();
        }
        if (host.Contains(':') || host.Contains('/') || host.Contains('\\') || host.Contains('@') ||
            host.Contains('?') || host.Contains('#'))
            throw new ManualProxyValidationException(field);
        try
        {
            var dns = new IdnMapping { UseStd3AsciiRules = true }.GetAscii(host).ToLowerInvariant();
            if (dns.Length is 0 or > 253) throw new ManualProxyValidationException(field);
            var labels = dns.Split('.');
            if (labels.Any(part => part.Length is 0 or > 63 || !char.IsAsciiLetterOrDigit(part[0]) ||
                    !char.IsAsciiLetterOrDigit(part[^1]) || part.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '-')) ||
                labels.All(part => part.All(char.IsAsciiDigit)))
                throw new ManualProxyValidationException(field);
            return dns;
        }
        catch (ArgumentException exception) when (exception is not ManualProxyValidationException)
        { throw new ManualProxyValidationException(field); }
    }

    private static void String(YamlMappingNode node, string key, string value) =>
        node.Add(key, new YamlScalarNode(value) { Style = ScalarStyle.DoubleQuoted });
    private static void Plain(YamlMappingNode node, string key, string value) =>
        node.Add(key, new YamlScalarNode(value) { Style = ScalarStyle.Plain });
}
