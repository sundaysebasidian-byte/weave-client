using System.Text;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core.Tests;

public sealed class ManualProxyDraftTests
{
    private sealed class NoTransport : HttpMessageHandler
    {
        internal int Requests;
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        { Requests++; throw new InvalidOperationException("Unexpected network request."); }
    }

    private static YamlMappingNode Proxy(ManualProxyMaterial material)
    {
        var root = ClashPayloadParser.Read(material.ProviderYaml);
        Assert.Single(root.Children);
        var sequence = Assert.IsType<YamlSequenceNode>(ClashPayloadParser.Find(root, "proxies"));
        return Assert.IsType<YamlMappingNode>(Assert.Single(sequence.Children));
    }

    [Theory]
    [InlineData("socks5", "SOCKS5", "example.COM", "example.com", "1", "", "", "", false)]
    [InlineData("socks5", "测试节点", "[2001:0db8:0:0::1]", "2001:db8::1", "65535", "a:b", "u:@/?#%123 ", "", false)]
    [InlineData("socks5", "IP", "203.0.113.8", "203.0.113.8", "1080", "", "", "", false)]
    [InlineData("http", "HTTP", "proxy.example.com", "proxy.example.com", "8080", "user", " :@/?#%|\" ", "", false)]
    [InlineData("https", "TLS", "例子.com", "xn--fsqu00a.com", "443", "", "", "EXAMPLE.COM", true)]
    [InlineData("https", "IPv6", "2001:db8::2", "2001:db8::2", "443", "用户名", "密码", "", true)]
    [InlineData("https", "  Spaces  ", "  proxy.example.com  ", "proxy.example.com", " 443 ", "", "", "", true)]
    public async Task ActualImporterRoundTripUsesOnlyClosedProviderFields(string protocol, string name, string host,
        string canonical, string port, string user, string password, string sni, bool tls)
    {
        var kind = Enum.Parse<ManualProxyProtocol>(protocol, true);
        var material = ManualProxyDraft.Build(kind, name, host, port, user, password, sni);
        var proxy = Proxy(material);
        string? Field(string key) => ClashPayloadParser.Scalar(proxy, key);
        Assert.Equal(name.Trim(), material.Name);
        Assert.Equal(name.Trim(), Field("name"));
        Assert.Equal(canonical, Field("server"));
        Assert.Equal(port.Trim(), Field("port"));
        Assert.Equal(kind == ManualProxyProtocol.Socks5 ? "socks5" : "http", Field("type"));
        Assert.Equal(kind == ManualProxyProtocol.Socks5 ? "false" : null, Field("udp"));
        Assert.Equal(kind == ManualProxyProtocol.Socks5 ? null : tls ? "true" : "false", Field("tls"));
        Assert.Equal(user.Length == 0 ? null : user, Field("username"));
        Assert.Equal(password.Length == 0 ? null : password, Field("password"));
        Assert.Equal(sni.Length == 0 ? null : sni.ToLowerInvariant(), Field("sni"));
        Assert.Null(Field("skip-cert-verify"));
        var expectedCount = 5 + (user.Length > 0 ? 2 : 0) + (sni.Length > 0 ? 1 : 0);
        Assert.Equal(expectedCount, proxy.Children.Count);
        Assert.DoesNotContain(password.Length == 0 ? "unused-secret" : password, material.ToString());
        using var handler = new NoTransport();
        using var client = new HttpClient(handler);
        using var importer = new SubscriptionImporter(client);
        var record = await importer.ImportTextAsync(material.Name, AnonymousClipboardImport.ManualSource, material.ProviderYaml);
        Assert.Equal(material.Name, record.Name);
        Assert.Equal(material.Name, Assert.Single(record.Nodes).RawName);
        Assert.Equal(material.ProviderYaml, ProxyProviderSecurity.Validate(record));
        Assert.Equal(0, handler.Requests);
    }

    [Theory]
    [InlineData("")]
    [InlineData(" ")]
    [InlineData("http://example.com")]
    [InlineData("example.com:80")]
    [InlineData("example.com/path")]
    [InlineData("user@example.com")]
    [InlineData("example.com?x")]
    [InlineData("example.com#x")]
    [InlineData("127.1")]
    [InlineData("0177.0.0.1")]
    [InlineData("0x7f000001")]
    [InlineData("2130706433")]
    [InlineData("256.0.0.1")]
    [InlineData("1.2.3.04")]
    [InlineData("fe80::1%25en0")]
    [InlineData("fe80::1%3")]
    [InlineData("[192.0.2.1]")]
    [InlineData("[2001:db8::1]x")]
    [InlineData("2001:db8::1]")]
    [InlineData("-a.example")]
    [InlineData("a-.example")]
    [InlineData("a..example")]
    [InlineData("a.example.")]
    [InlineData("a_b.example")]
    [InlineData("a\tb.example")]
    [InlineData("a\u200db.example")]
    [InlineData("a\\b.example")]
    public void InvalidHostFailsBeforeMaterialization(string host)
        => Reject(ManualProxyField.Host, host: host);

    [Theory]
    [InlineData("")]
    [InlineData("0")]
    [InlineData("65536")]
    [InlineData("01")]
    [InlineData("+80")]
    [InlineData("-1")]
    [InlineData("8a")]
    [InlineData("1.0")]
    [InlineData("１２３")]
    [InlineData("80\n")]
    public void InvalidPortFailsBeforeMaterialization(string port)
        => Reject(ManualProxyField.Port, port: port);

    [Theory]
    [InlineData("socks5", "", "private-credential", "", (int)ManualProxyField.Username)]
    [InlineData("socks5", "private-credential", "", "", (int)ManualProxyField.Password)]
    [InlineData("http", "private-credential:", "fixture", "", (int)ManualProxyField.Username)]
    [InlineData("https", "fixture", "private-credential\r\n", "", (int)ManualProxyField.Password)]
    [InlineData("socks5", "private-credential\u202e", "fixture", "", (int)ManualProxyField.Username)]
    [InlineData("http", "", "", "example.com", (int)ManualProxyField.ServerName)]
    [InlineData("socks5", "", "", "example.com", (int)ManualProxyField.ServerName)]
    [InlineData("https", "", "", "192.0.2.8", (int)ManualProxyField.ServerName)]
    [InlineData("https", "", "", "2001:db8::8", (int)ManualProxyField.ServerName)]
    [InlineData("https", "", "", "[2001:db8::8]", (int)ManualProxyField.ServerName)]
    [InlineData("https", "", "", "example.com:443", (int)ManualProxyField.ServerName)]
    public void InvalidAuthOrSniFailsSafely(string protocol, string user, string password, string sni, int field)
        => Reject((ManualProxyField)field, Enum.Parse<ManualProxyProtocol>(protocol, true), user: user, password: password, sni: sni);

    [Fact]
    public void UnicodeAndFieldBoundsAreStrict()
    {
        Reject(ManualProxyField.Protocol, (ManualProxyProtocol)99);
        Reject(ManualProxyField.Name, name: "");
        Reject(ManualProxyField.Name, name: " ");
        Reject(ManualProxyField.Name, name: new string('x', 65));
        Reject(ManualProxyField.Name, name: "x\u200dy");
        Reject(ManualProxyField.Name, name: "\uD800");
        Reject(ManualProxyField.Host, host: new string('a', 64) + ".com");
        Reject(ManualProxyField.Host, host: "\uD800");
        Reject(ManualProxyField.Username, user: new string('ü', 128), password: "x");
        Reject(ManualProxyField.Password, user: "x", password: new string('ü', 128));
        Reject(ManualProxyField.Password, user: "x", password: "\uD800");
        var accepted = ManualProxyDraft.Build(ManualProxyProtocol.Socks5, new string('n',64), new string('a',63)+".com",
            "65535", new string('u',255), new string('ü',127)+"x", "");
        Assert.Equal(255, Encoding.UTF8.GetByteCount(ClashPayloadParser.Scalar(Proxy(accepted), "password")!));
    }

    [Fact]
    public void CredentialYamlInjectionIsDataNotAdditionalFields()
    {
        const string name = "node: {x}";
        const string user = "#:[a]";
        const string pass = "true # '}, proxies: [{server: x}]";
        var material = ManualProxyDraft.Build(ManualProxyProtocol.Socks5, name, "proxy.example.com", "1080", user, pass, "");
        var mapping = Proxy(material);
        Assert.Equal(7, mapping.Children.Count);
        Assert.Equal(name, ClashPayloadParser.Scalar(mapping,"name"));
        Assert.Equal(user, ClashPayloadParser.Scalar(mapping,"username"));
        Assert.Equal(pass, ClashPayloadParser.Scalar(mapping,"password"));
        Assert.Null(ClashPayloadParser.Find(mapping,"proxies"));
        Assert.Null(ClashPayloadParser.Find(mapping,"dialer-proxy"));
        Assert.DoesNotContain(pass, material.ToString());
    }

    [Fact]
    public async Task LegacyUriAndYamlContractsRemainDistinct()
    {
        Assert.False(ShareLinkReader.LooksLikeList("http://proxy.example.com:8080"));
        Assert.False(ShareLinkReader.LooksLikeList("https://proxy.example.com:443"));
        Assert.True(ShareLinkReader.LooksLikeList("socks5://proxy.example.com:1080#test"));
        using var handler = new NoTransport();
        using var client = new HttpClient(handler);
        using var importer = new SubscriptionImporter(client);
        const string yaml = "proxies:\n  - {name: legacy, type: http, server: proxy.example.com, port: 8080}\n";
        var existing = await importer.ImportTextAsync("legacy", AnonymousClipboardImport.ManualSource, yaml);
        Assert.Single(existing.Nodes);
        Assert.Equal("HTTP", existing.Nodes[0].Protocol.ToUpperInvariant());
        Assert.Equal(0, handler.Requests);
    }

    private static void Reject(ManualProxyField field, ManualProxyProtocol protocol = ManualProxyProtocol.Socks5,
        string name = "Fixture", string host = "proxy.example.com", string port = "1080",
        string user = "", string password = "", string sni = "")
    {
        var error = Assert.Throws<ManualProxyValidationException>(() =>
            ManualProxyDraft.Build(protocol, name, host, port, user, password, sni));
        Assert.Equal(field, error.Field);
        Assert.DoesNotContain("private-credential", error.Message);
        Assert.NotEqual(ManualProxyValidationException.Describe(field, "en"), ManualProxyValidationException.Describe(field, "zh"));
    }
}
