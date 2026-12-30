using System.Text;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core.Tests;

public sealed class LocalNodeUriImportTests
{
    private const string Source = "clipboard://manual";
    private const string ExamplePassword = "sample:password";

    [Theory]
    [InlineData("trojan", "trojan://sample%3Apassword@example.test:443#Example%20TLS", "Example TLS", 443)]
    [InlineData("socks5", "socks5://sample:sample%3Apassword@example.test:1080#Example", "Example", 1080)]
    [InlineData("ss", "ss://aes-128-gcm:sample%3Apassword@example.test:8388/#Example", "Example", 8388)]
    public async Task ExistingPasteWorkflowConvertsOneNode(string protocol, string link, string name, int port)
    {
        using var importer = new SubscriptionImporter();
        var record = await importer.ImportTextAsync("Manual", Source, link);
        var node = Assert.Single(record.Nodes);
        Assert.Equal(protocol, node.Protocol);
        Assert.Equal(name, node.RawName);
        Assert.Equal(Source, record.Source);
        Assert.DoesNotContain("://", record.Source["clipboard://".Length..]);
        var proxy = ReadFirstProxy(record);
        Assert.Equal("example.test", ClashPayloadParser.Scalar(proxy, "server"));
        Assert.Equal(port.ToString(), ClashPayloadParser.Scalar(proxy, "port"));
        Assert.Equal(ExamplePassword, ClashPayloadParser.Scalar(proxy, "password"));
        ProxyProviderSecurity.Validate(record);
    }

    [Fact]
    public void Sip002Base64KeepsPercentDecodedPasswordAndIpv6()
    {
        using var importer = new SubscriptionImporter();
        var encoded = Convert.ToBase64String(Encoding.UTF8.GetBytes("aes-256-gcm:" + ExamplePassword))
            .TrimEnd('=').Replace('+', '-').Replace('/', '_');
        var record = importer.ImportText("Manual", Source, $"ss://{encoded}@[2001:db8::1]:8443#Example");
        var proxy = ReadFirstProxy(record);
        Assert.Equal("2001:db8::1", ClashPayloadParser.Scalar(proxy, "server"));
        Assert.Equal(ExamplePassword, ClashPayloadParser.Scalar(proxy, "password"));
        Assert.Equal("aes-256-gcm", ClashPayloadParser.Scalar(proxy, "cipher"));
    }

    [Fact]
    public void TrojanSniRetainsVerifiedTlsDefaults()
    {
        using var importer = new SubscriptionImporter();
        var record = importer.ImportText("Manual", Source, "trojan://sample@example.test:443?sni=example.org#Example");
        var proxy = ReadFirstProxy(record);
        Assert.Equal("example.org", ClashPayloadParser.Scalar(proxy, "sni"));
        Assert.Null(ClashPayloadParser.Scalar(proxy, "skip-cert-verify"));
    }

    [Theory]
    [InlineData("trojan://sample@example.test:443?allowInsecure=1")]
    [InlineData("trojan://sample@example.test:443?sni=example.org&sni=other.example.org")]
    [InlineData("trojan://sample@example.test:443/cannot-drop-this")]
    [InlineData("trojan://sample@example.test")]
    [InlineData("ss://aes-128-gcm:sample@example.test:8388?plugin=unknown")]
    [InlineData("ss://unsupported:sample@example.test:8388")]
    [InlineData("trojan://sample%0a@example.test:443")]
    [InlineData("trojan://sample%FF@example.test:443")]
    [InlineData("socks5://sample@example.test:1080")]
    [InlineData("trojan://sample@example.test:443\nsocks5://example.test:1080")]
    public void RejectsUnsupportedOrAmbiguousValuesWithoutEchoingInput(string link)
    {
        using var importer = new SubscriptionImporter();
        var error = Assert.Throws<InvalidDataException>(() => importer.ImportText("Manual", Source, link));
        Assert.DoesNotContain("sample", error.Message);
        Assert.DoesNotContain(link, error.Message);
    }

    [Fact]
    public async Task RemoteFlowStillRequiresHttpsAndNoEmbeddedCredentials()
    {
        using var importer = new SubscriptionImporter();
        await Assert.ThrowsAsync<InvalidDataException>(() => importer.ImportUrlAsync("Remote", "http://example.test/sub"));
        await Assert.ThrowsAsync<InvalidDataException>(() => importer.ImportUrlAsync("Remote", "https://sample@example.test/sub"));
    }

    private static YamlMappingNode ReadFirstProxy(SubscriptionRecord record)
    {
        var root = ClashPayloadParser.Read(record.ProviderYaml);
        var proxies = Assert.IsType<YamlSequenceNode>(ClashPayloadParser.Find(root, "proxies"));
        return Assert.IsType<YamlMappingNode>(Assert.Single(proxies.Children));
    }
}
