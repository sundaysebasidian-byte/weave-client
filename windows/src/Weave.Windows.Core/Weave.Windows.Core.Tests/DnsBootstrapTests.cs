using System.Text;

namespace Weave.Windows.Core.Tests;

[Collection("Native data path")]
public sealed class DnsBootstrapTests
{
    [Theory]
    [InlineData("https://1.1.1.1/dns-query")]
    [InlineData("tls://8.8.8.8:853")]
    [InlineData("https://[2606:4700:4700::1111]/dns-query")]
    public void OnlyExactPublicLiteralEncryptedBootstrapIsAccepted(string address) =>
        Assert.True(DnsBootstrap.ValidCustom(address));

    [Theory]
    [InlineData("https://dns.google/dns-query")]
    [InlineData("http://1.1.1.1/dns-query")]
    [InlineData("https://127.0.0.1/dns-query")]
    [InlineData("https://10.0.0.1/dns-query")]
    [InlineData("https://192.168.1.1/dns-query")]
    [InlineData("https://[::1]/dns-query")]
    [InlineData("https://[fe80::1%25fake]/dns-query")]
    [InlineData("https://001.001.001.001/dns-query")]
    [InlineData("https://1.1.1.1/dns-query#skip-cert-verify=true")]
    [InlineData("https://user@1.1.1.1/dns-query")]
    [InlineData("https://1.1.1.1:0/dns-query")]
    public void InvalidBootstrapCannotEnterEitherLocalOrPrivilegedBuilder(string address)
    {
        Assert.False(DnsBootstrap.ValidCustom(address));
        var opt=new WindowsNetworkOptions { RoutingMode=RoutingMode.Direct,DnsBootstrap=DnsBootstrapProfile.Custom,CustomBootstrapDns=address };
        Assert.Throws<InvalidDataException>(()=>BrokerProfile.FromLocal([],[],null,null,opt));
        var profile = new BrokerProfile([],[],null,null,new(RoutingMode.Direct,false,false,false,DnsProfile.Privacy,null,"",null,null,
            DnsBootstrap:DnsBootstrapProfile.Custom,CustomBootstrapDns:address));
        var path=Path.Combine(Path.GetTempPath(),"weave-invalid-bootstrap-"+Guid.NewGuid().ToString("N"));
        Assert.Throws<InvalidDataException>(()=>profile.Build(path,""));
        Assert.False(Directory.Exists(path));
    }

    [Fact]
    public async Task DefaultWireRemainsOldAndExactChosenEndpointOnlyEntersBothBootstrapRoles()
    {
        var defaults=new WindowsNetworkOptions { RoutingMode=RoutingMode.Direct,EnableTun=false };
        var old=BrokerProfile.FromLocal([],[],null,null,defaults);
        using var stream=new MemoryStream();
        await BrokerWire.WriteAsync(stream,old,default);
        var wire=Encoding.UTF8.GetString(stream.ToArray()[8..]);
        Assert.DoesNotContain("dnsBootstrap",wire); Assert.DoesNotContain("customBootstrapDns",wire);
        foreach (var mode in Enum.GetValues<DnsBootstrapProfile>())
        {
            const string custom="https://8.8.8.8/dns-query";
            var options=defaults with { DnsBootstrap=mode,CustomBootstrapDns=mode==DnsBootstrapProfile.Custom?custom:null };
            var profile=BrokerProfile.FromLocal([],[],null,null,options);
            using var encoded=new MemoryStream();await BrokerWire.WriteAsync(encoded,profile,default);encoded.Position=0;
            var decoded=Assert.IsType<BrokerProfile>(await BrokerWire.ReadAsync<BrokerProfile>(encoded,default));
            Assert.Equal(mode,decoded.Settings.DnsBootstrap);
            var dir=Path.Combine(Path.GetTempPath(),"weave-bootstrap-"+Guid.NewGuid().ToString("N"));
            try
            {
                var local=new MihomoConfigBuilder().Build([],[],null,null,options,Path.Combine(dir,"local"));
                var broker=decoded.Build(Path.Combine(dir,"broker"),"");
                var expected=DnsBootstrap.Endpoints(mode,options.CustomBootstrapDns);
                foreach (var bundle in new[]{local,broker})
                {
                    var yaml=File.ReadAllText(bundle.ConfigPath);
                    Assert.Contains("  default-nameserver: ["+string.Join(", ",expected.Select(e=>"'"+e+"'"))+"]",yaml);
                    var lines=yaml.Split('\n').Select(line=>line.TrimEnd('\r')).ToArray();
                    var from=Array.IndexOf(lines,"  proxy-server-nameserver:")+1;
                    Assert.True(from>0);
                    Assert.Equal(expected.Select(e=>"    - '"+e+"'"), lines.Skip(from).TakeWhile(l=>l.StartsWith("    - ")));
                    Assert.Contains("    - 'https://dns.alidns.com/dns-query'",yaml); // ordinary DNS profile unchanged
                    Assert.DoesNotContain("skip-cert-verify",yaml);
                    if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is { Length: > 0 } executable)
                    {
                        await using var process=new MihomoProcess(executable);
                        var checkedConfig=await process.ValidateConfigAsync(bundle,default);
                        Assert.True(checkedConfig.IsValid,checkedConfig.Diagnostics);
                    }
                }
            }
            finally { await NativeSessionCleanup.DeleteAsync(dir); }
        }
    }
}
