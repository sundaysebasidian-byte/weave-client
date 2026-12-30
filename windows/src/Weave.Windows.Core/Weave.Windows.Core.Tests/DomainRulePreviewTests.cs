using Xunit;
using Weave.Windows.Core;
using static Weave.Windows.Core.DomainRulePreview;
namespace Weave.Windows.Core.Tests;

public sealed class DomainRulePreviewTests
{
    private static Input I(string? host=null,string? ip=null,string? process=null,string? network=null,string? source=null,string? dest=null) =>
        new(host,ip,process,network,source,dest);
    private static Result Preview(string draft, Input input) => DomainRulePreview.Parse(draft).Evaluate(input);

    [Fact] public void NoInput_DoesNotGuess() => Assert.Equal(Outcome.NoInput, Preview("NETWORK,tcp,PROXY",I()).Outcome);
    [Fact] public void ExactLineAfterComments_AndLowerAsciiMetadata()
    {
        const string draft="# first\r\n\r\n  DOMAIN,Example.COM,DIRECT\r\nDOMAIN-KEYWORD,ample,REJECT\r\n";
        var r=Preview(draft,I("EXAMPLE.COM"));
        Assert.Equal(Outcome.Match,r.Outcome);Assert.Equal(3,r.First!.Value.Line);Assert.Equal("DIRECT",r.First.Value.Rule.Target);
        Assert.Equal(DomainRoute.Parse(draft),DomainRoute.ParseLocated(draft).Select(x=>x.Rule));
    }
    [Theory]
    [InlineData("example.com","DOMAIN-SUFFIX,example.com,PROXY",true)]
    [InlineData("a.example.com","DOMAIN-SUFFIX,example.com,PROXY",true)]
    [InlineData("notexample.com","DOMAIN-SUFFIX,example.com,PROXY",false)]
    [InlineData("example.com.other","DOMAIN-SUFFIX,example.com,PROXY",false)]
    [InlineData("a.example.com","DOMAIN,example.com,PROXY",false)]
    [InlineData("a.example.com","DOMAIN-KEYWORD,AMPLE,PROXY",true)]
    [InlineData("a.test.example","DOMAIN-KEYWORD,other,PROXY",false)]
    public void DomainPredicates(string host,string rule,bool yes) =>
        Assert.Equal(yes?Outcome.Match:Outcome.NoMatch,Preview(rule,I(host)).Outcome);
    [Fact] public void ProcessPathPriority_IsActualCompilerOrder()
    {
        const string draft="DOMAIN,example.com,DIRECT\nPROCESS-PATH,C:/Apps/Example.exe,REJECT\nPROCESS-PATH,C:/Apps/Example.exe,PROXY";
        var known=Preview(draft,I("example.com",process:@"c:\apps\example.EXE"));
        Assert.Equal(2,known.First!.Value.Line);Assert.Equal("REJECT",known.First.Value.Rule.Target);
        var uncertain=Preview(draft,I("example.com"));
        Assert.Equal(Outcome.Possible,uncertain.Outcome);Assert.Equal(Missing.Process,uncertain.Missing);
        Assert.Equal(2,uncertain.First!.Value.Line);Assert.Equal(1,uncertain.LaterMatch!.Value.Line);
        var different=Preview(draft,I("example.com",process:@"C:\Apps\other.exe"));
        Assert.Equal(1,different.First!.Value.Line);
    }
    [Fact] public void UnicodePath_ExactOrConservativelyUnknown()
    {
        const string draft="PROCESS-PATH,C:\\程序\\应用.exe,PROXY\nNETWORK,tcp,DIRECT";
        Assert.Equal(Outcome.Match,Preview(draft,I(process:@"C:\程序\应用.exe")).Outcome);
        var r=Preview(draft,I(process:@"c:\程序\应用.exe",network:"TCP"));
        Assert.Equal(Outcome.Possible,r.Outcome);Assert.Equal(Missing.UnicodeProcessComparison,r.Missing);Assert.Equal(2,r.LaterMatch!.Value.Line);
    }
    [Fact] public void InternationalDomain_MetadataIsPunycode_UnicodeRuleIsUnknown()
    {
        Assert.Equal(Outcome.Match,Preview("DOMAIN,xn--bcher-kva.example,DIRECT",I("bücher.example")).Outcome);
        var r=Preview("DOMAIN,bücher.example,PROXY\nDOMAIN,xn--bcher-kva.example,DIRECT",I("bücher.example"));
        Assert.Equal(Outcome.Possible,r.Outcome);Assert.Equal(Missing.UnicodeRule,r.Missing);Assert.Equal(1,r.First!.Value.Line);Assert.Equal(2,r.LaterMatch!.Value.Line);
    }
    [Theory]
    [InlineData("10.0.0.1","IP-CIDR,10.0.0.0/24,DIRECT",true)]
    [InlineData("10.0.0.255","IP-CIDR,10.0.0.0/24,DIRECT",true)]
    [InlineData("10.0.1.0","IP-CIDR,10.0.0.0/24,DIRECT",false)]
    [InlineData("10.0.1.0","IP-CIDR,0.0.0.0/0,DIRECT",true)]
    [InlineData("10.0.1.0","IP-CIDR,10.0.1.1/32,DIRECT",false)]
    [InlineData("10.0.1.1","IP-CIDR,10.0.1.1/32,DIRECT",true)]
    [InlineData("192.0.2.129","IP-CIDR,192.0.2.140/25,DIRECT",true)]
    [InlineData("192.0.2.127","IP-CIDR,192.0.2.140/25,DIRECT",false)]
    [InlineData("2001:db8::7","IP-CIDR6,2001:db8::/32,PROXY",true)]
    [InlineData("2001:db9::7","IP-CIDR6,2001:db8::/32,PROXY",false)]
    [InlineData("::1","IP-CIDR6,::/0,PROXY",true)]
    [InlineData("::1","IP-CIDR6,::1/128,PROXY",true)]
    [InlineData("::2","IP-CIDR6,::1/128,PROXY",false)]
    [InlineData("192.0.2.1","IP-CIDR6,::/0,PROXY",false)]
    [InlineData("::ffff:192.0.2.1","IP-CIDR,192.0.2.0/24,PROXY",true)]
    [InlineData("::ffff:192.0.2.1","IP-CIDR6,::ffff:192.0.2.0/120,PROXY",false)]
    [InlineData("::ffff:c000:201","IP-CIDR,192.0.2.0/24,PROXY",true)]
    [InlineData("::ffff:c000:201","IP-CIDR6,::ffff:192.0.2.0/120,PROXY",false)]
    [InlineData("::ffff:192.0.2.1","IP-CIDR6,::/0,PROXY",false)]
    [InlineData("::192.0.2.1","IP-CIDR6,::/0,PROXY",true)]
    [InlineData("::192.0.2.1","IP-CIDR,192.0.2.0/24,PROXY",false)]
    public void ActualNetIpPrefixSemantics(string address,string rule,bool yes) =>
        Assert.Equal(yes?Outcome.Match:Outcome.NoMatch,Preview(rule,I(address)).Outcome);
    [Theory]
    [InlineData("192.0.2.1","::ffff:192.0.2.1")]
    [InlineData("::ffff:192.0.2.1","192.0.2.1")]
    [InlineData("::ffff:c000:201","::ffff:192.0.2.1")]
    [InlineData("::ffff:192.0.2.1","::ffff:c000:201")]
    public void MappedDestinationRepresentationsAgree(string host,string explicitIp)
    {
        const string draft="IP-CIDR6,::/0,REJECT\nIP-CIDR,192.0.2.0/24,DIRECT";
        var value=Preview(draft,I(host,explicitIp));
        Assert.Equal(Outcome.Match,value.Outcome);Assert.Equal(2,value.First!.Value.Line);
        Assert.Equal("DIRECT",value.First.Value.Rule.Target);
    }
    [Theory]
    [InlineData("::ffff:192.0.2.1","192.0.2.2")]
    [InlineData("192.0.2.1","::ffff:c000:202")]
    [InlineData("::192.0.2.1","192.0.2.1")]
    public void DifferentNormalizedDestinationStillRejected(string host,string explicitIp) =>
        Assert.Throws<InvalidDataException>(()=>Preview("IP-CIDR,192.0.2.0/24,DIRECT",I(host,explicitIp)));

    [Fact] public void MissingIpDoesNotResolveOrSkipAnEarlierPossibleRule()
    {
        const string draft="IP-CIDR,192.0.2.0/24,REJECT,no-resolve\nDOMAIN,example.com,DIRECT";
        var r=Preview(draft,I("example.com"));Assert.Equal(Outcome.Possible,r.Outcome);
        Assert.Equal(Missing.Address,r.Missing);Assert.Equal(1,r.First!.Value.Line);Assert.Equal(2,r.LaterMatch!.Value.Line);
        Assert.Equal(1,Preview(draft,I("example.com","192.0.2.1")).First!.Value.Line);
        Assert.Equal(2,Preview(draft,I("example.com","192.0.3.1")).First!.Value.Line);
    }
    [Fact] public void LiteralIpDoesNotInventSniffedHost()
    {
        var r=Preview("DOMAIN,example.com,REJECT\nIP-CIDR,192.0.2.0/24,DIRECT",I("192.0.2.1"));
        Assert.Equal(Outcome.Possible,r.Outcome);Assert.Equal(Missing.Host,r.Missing);Assert.Equal(2,r.LaterMatch!.Value.Line);
    }
    [Theory]
    [InlineData("NETWORK,udp,PROXY",null,null,"UDP",true)]
    [InlineData("NETWORK,tcp,REJECT",null,null,"UDP",false)]
    [InlineData("SRC-PORT,21-22,DIRECT","21","443",null,true)]
    [InlineData("SRC-PORT,21-22,DIRECT","22","443",null,true)]
    [InlineData("SRC-PORT,21-22,DIRECT","23","443",null,false)]
    [InlineData("DST-PORT,443,PROXY","21","443",null,true)]
    [InlineData("DST-PORT,443,PROXY","443","21",null,false)]
    [InlineData("DST-PORT,1-65535,PROXY","1","65535",null,true)]
    public void ExactNetworkAndKnownPort(string draft,string? source,string? dest,string? network,bool yes) =>
        Assert.Equal(yes?Outcome.Match:Outcome.NoMatch,Preview(draft,I(network:network,source:source,dest:dest)).Outcome);
    [Theory]
    [InlineData("NETWORK,udp,PROXY","Network")]
    [InlineData("SRC-PORT,1,DIRECT","SourcePort")]
    [InlineData("DST-PORT,1,DIRECT","DestinationPort")]
    public void MissingMetadataIsNotKnownFalse(string draft,string missing)
    {
        var r=Preview(draft,I("example.com"));Assert.Equal(Outcome.Possible,r.Outcome);Assert.Equal(missing,r.Missing.ToString());Assert.Null(r.LaterMatch);
    }
    [Fact] public void EarliestKnownMatchBeatsLaterUnknown()
    {
        var r=Preview("DOMAIN,example.com,DIRECT\nIP-CIDR,192.0.2.0/24,REJECT",I("example.com"));
        Assert.Equal(Outcome.Match,r.Outcome);Assert.Equal(1,r.First!.Value.Line);Assert.Null(r.LaterMatch);
    }
    [Theory]
    [InlineData("https://example.com",null,null,null,null,null)]
    [InlineData("example.com:443",null,null,null,null,null)]
    [InlineData("example.com/a",null,null,null,null,null)]
    [InlineData("example .com",null,null,null,null,null)]
    [InlineData("127.1",null,null,null,null,null)]
    [InlineData("192.168.001.2",null,null,null,null,null)]
    [InlineData("fe80::1%3",null,null,null,null,null)]
    [InlineData("example.com","::ffff:192.000.2.1",null,null,null,null)]
    [InlineData("192.0.2.1","192.0.2.2",null,null,null,null)]
    [InlineData(null,null,"not-absolute.exe",null,null,null)]
    [InlineData(null,null,"C:\\Apps\\bad.exe,NETWORK",null,null,null)]
    [InlineData(null,null,null,"icmp",null,null)]
    [InlineData(null,null,null,null,"0",null)]
    [InlineData(null,null,null,null,null,"65536")]
    [InlineData(null,null,null,null,null,"+80")]
    public void InvalidInputNeverGuesses(string? host,string? ip,string? process,string? net,string? source,string? dest) =>
        Assert.Throws<InvalidDataException>(()=>Preview("NETWORK,tcp,PROXY",I(host,ip,process,net,source,dest)));
    [Fact] public void WholeDraftValidationAndExactLineAreUnchanged()
    {
        const string invalid="# first\n\nDOMAIN,example.com,DIRECT\nNETWORK,icmp,PROXY";
        var a=Assert.Throws<InvalidDataException>(()=>DomainRoute.Parse(invalid));
        var b=Assert.Throws<InvalidDataException>(()=>DomainRulePreview.Parse(invalid));
        Assert.Equal(a.Message,b.Message);
        const string valid="DOMAIN,example.com,PROXY\nIP-CIDR,192.0.2.0/24,REJECT";
        Assert.Equal(DomainRoute.Parse(valid).Select(x=>x.Compile()),DomainRoute.ParseLocated(valid).Select(x=>x.Rule.Compile()));
    }
    [Fact] public void EmptyDraftAnd2000RuleLimit()
    {
        Assert.Equal(Outcome.NoMatch,Preview("# comment\n\n",I("example.com")).Outcome);
        string draft=string.Join("\n",Enumerable.Repeat("DOMAIN,example.com,DIRECT",2000));
        Assert.Equal(1,Preview(draft,I("example.com")).First!.Value.Line);
        Assert.Throws<InvalidDataException>(()=>DomainRulePreview.Parse(draft+"\nDOMAIN,other.com,PROXY"));
    }
}
