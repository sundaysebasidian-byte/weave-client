using System.Reflection;
namespace Weave.Windows.Core.Tests;

public sealed class CustomDnsOptionsTests
{
    private static string[] Endpoints(WindowsNetworkOptions options)
    {
        var method = typeof(MihomoConfigBuilder).GetMethod("DnsEndpoints", BindingFlags.NonPublic | BindingFlags.Static)!;
        return ((IEnumerable<string>)method.Invoke(null, [options])!).ToArray();
    }

    // Exact Go 1.26.12 URL/host-port oracle for bracketed scope bytes:
    // octets encoded in a zone, raw ASCII, and encoded bytes before %25.
    // No DNS request, interface selection or actual sockets.
    private static IEnumerable<(string Endpoint, bool Accepted)> ZoneByteCases()
    {
        var escapedAllowed = Convert.FromHexString("2021222425262728292a2b2c2d2e303132333435363738393a3b3c3d3e4142434445464748494a4b4c4d4e4f505152535455565758595a5f6162636465666768696a6b6c6d6e6f707172737475767778797a7e");
        var rawAllowed = Convert.FromHexString("212224262728292a2b2c2d2e303132333435363738393a3b3c3d3e4142434445464748494a4b4c4d4e4f505152535455565758595a5f6162636465666768696a6b6c6d6e6f707172737475767778797a7e");
        for (var i = 0; i <= 255; i++)
        {
            foreach (var format in new[] { "X2", "x2" })
            {
                var escape = "%" + i.ToString(format, System.Globalization.CultureInfo.InvariantCulture);
                var allowed = escapedAllowed.Contains((byte)i);
                yield return ($"https://[fe80::1%25pre{escape}post]:8443/dns%3Fquery", allowed);
                yield return ($"tls://[fe80::1%25pre{escape}post]:853/", allowed);
                yield return ($"https://[fe80::{escape}1]/dns-query", i == 0x25);
            }
        }
        for (var i = 0; i < 128; i++)
            yield return ($"https://[fe80::1%25pre{(char)i}post]:8443/dns-query", rawAllowed.Contains((byte)i));
    }

    [Fact]
    public void UnsupportedDnsIsRejectedBeforeLocalConfigAndBrokerStart()
    {
        string[] rejected =
        [
            "https://resolver.example/dns-query#DIRECT",
            "https://resolver.example/dns-query#interface=Ethernet",
            "tls://resolver.example#foo=bar",
            "https://resolver.example/dns-query#",
            "tls://resolver.example/file",
            "tls://resolver.example?mode=fixture",
            "tls://resolver.example/?mode=fixture",
            "https://resolver.example/dns-query?client=fixture",
            "https://resolver.example/dns-query?",
            "https://resolver.example/dns-query?client=fixture#DIRECT",
            "https://resolver.example/dns/\nquery",
            "https://fixture:fixture@resolver.example/dns-query",
            "file:///synthetic",
            "https:///dns-query",
            "https://resolver.example:65536/dns-query",
            "https://resolver.example/dns%zzquery",
            "https://resolver.example\\dns-query",
            " https://resolver.example/dns-query",
            "https://resolver.example/dns-query ",
            "tls://2001:db8::1",
            "tls://resolver.example/./",
            "tls://resolver.example/a/../",
            "https://resolver.example/dns%",
            "https://resolver.example/dns%a",
            "https://resolver.example/dns\tquery",
            "",
            "https://[::1]foo",
            "https://[::1]foo/dns-query",
            "HTTPS://[::1]foo/dns%3Fquery",
            "tls://[::1]foo",
            "https://[fe80::1%25fixture]foo/dns-query",
            "https://[::1]]/dns-query",
            "https://[::1]:abc/dns-query",
            "https://[::1]:/dns-query",
            "tls://[2001:db8::1]:65536",
            "https://[::1]:+443/dns-query",
            "https://@[::1]/dns-query",
            "https://[::1]\\dns-query",
            "https://[::1%25]/dns-query",
            "https://[::1%25foo%2fbar]/dns-query",
            "tls://[::1%25foo%5Cbar]/",
            "https://[::1%25foo%5dbar]/dns-query",
            "https://[::1%25foo%5bbar]/dns-query",
            "https://[::1%25foo%40bar]/dns-query",
            "https://[::1%25foo%00bar]/dns-query",
            "https://[::1%25foo%FFbar]/dns-query",
            "https://[::1%25%C3%A9]/dns-query",
            "https://[::1%25foo bar]/dns-query",
            "https://[::1%25foo^bar]/dns-query",
            "https://[::1%25foo[bar]/dns-query",
            "https://[::1%41]/dns-query",
            "https://[::1%01]/dns-query",
            "https://[::ffff:192.0.2.01]/dns-query",
            "tls://[::ffff:192.000.2.1%25en0]/",
            "https://resolver.example/" + new string('a', 2050),
        ];
        foreach (var input in rejected.Concat(ZoneByteCases().Where(x => !x.Accepted).Select(x => x.Endpoint)))
        {
            var options = new WindowsNetworkOptions
            {
                DnsProfile = DnsProfile.Custom, CustomDnsEndpoint = input,
                RoutingMode = RoutingMode.Direct
            };
            // Exact local endpoint generation used in both direct and rule modes, no sockets.
            var local = Assert.Throws<TargetInvocationException>(() => Endpoints(options));
            Assert.IsType<InvalidDataException>(local.InnerException);
            Assert.Throws<InvalidDataException>(() => BrokerProfile.FromLocal([], [], null, null, options));
            // An invalid caller-supplied service profile must fail before any runtime directory or port.
            var settings = new BrokerSettings(RoutingMode.Direct, false, false, false,
                DnsProfile.Custom, input, "", null, null);
            var profile = new BrokerProfile([], [], null, null, settings);
            var path = Path.Combine(Path.GetTempPath(), "weave-invalid-dns-" + Guid.NewGuid().ToString("N"));
            Assert.Equal("Invalid service connection profile.",
                Assert.Throws<InvalidDataException>(() => profile.Build(path, "unused")).Message);
            Assert.False(Directory.Exists(path));
        }
    }

    [Fact]
    public void ValidDnsTextIsPreservedAndUnusedCustomInputIgnored()
    {
        string[] accepted =
        [
            "https://resolver.example/dns-query",
            "https://resolver.example:8443/dns-query",
            "https://192.0.2.1/dns-query",
            "https://[2001:db8::1]:443/dns-query",
            "tls://resolver.example",
            "tls://resolver.example:853/",
            "tls://[2001:db8::1]:853",
            "https://resolver.example/dns%23query",
            "https://resolver.example/dns%3Fquery",
            "https://[fe80::1%25fixture]/dns-query",
            "https://resolver.example/",
            "https://resolver.example",
            "HTTPS://resolver.example/dns-query",
            "https://resolver.example/dns%3f%23%25",
            "https://[2001:db8::2]:8443/dns-query",
            "https://[fe80::1%25fixture]:8443/dns%3Fquery",
            "tls://[2001:db8::2]:853/",
            "https://[::ffff:192.0.2.1]:443/dns%23query",
            "https://[2001:db8::2]:443/a@b\\c",
            "https://resolver.example/a@b",
            "https://[fe80::1%25en0]/dns-query",
            "https://[fe80::1%25Local%20Area%20Connection]:8443/dns%3Fquery",
            "tls://[fe80::1%25with%25percent]:853/",
            "tls://[fe80::1%25percent%2525inside]/",
            "https://[fe80::1%25foo%3Abar]/dns-query",
            "https://[fe80::1%25v6%2bzone]/dns-query",
            "https://[fe80::1%25中文]/dns-query",
            "https://[fe80::1%25é]/dns-query",
            "https://[fe80::1%25😀]/dns-query",
            "https://[::ffff:192.0.2.1%25en0]/dns-query",
            "https://resolver.example/" + new string('a', 2048 - "https://resolver.example/".Length),
        ];
        foreach (var input in accepted.Concat(ZoneByteCases().Where(x => x.Accepted).Select(x => x.Endpoint)))
        {
            var options = new WindowsNetworkOptions
            {
                DnsProfile = DnsProfile.Custom, CustomDnsEndpoint = input,
                RoutingMode = RoutingMode.Direct
            };
            Assert.Equal(input, Assert.Single(Endpoints(options)));
            Assert.Equal(input, BrokerProfile.FromLocal([], [], null, null, options).Settings.CustomDnsEndpoint);
        }
        var ignored = new WindowsNetworkOptions
        {
            DnsProfile = DnsProfile.Privacy, CustomDnsEndpoint = "malformed?#",
            RoutingMode = RoutingMode.Direct
        };
        Assert.Equal(["https://dns.alidns.com/dns-query", "https://doh.pub/dns-query"], Endpoints(ignored));
        Assert.Null(BrokerProfile.FromLocal([], [], null, null, ignored).Settings.CustomDnsEndpoint);
        Assert.Equal("Custom DNS must be a valid HTTPS or TLS address.",
            L.Translate("自订 DNS 必须是有效的 HTTPS 或 TLS 地址", "en"));
    }
}
