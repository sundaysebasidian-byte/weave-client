namespace Weave.Windows.Core.Tests;

public sealed class ClashRuleTextTests
{
    [Fact]
    public void AWholeConfigurationKeepsWhatEachGroupDoesByDefault()
    {
        var converted = ClashRuleText.Convert("""
            proxies: []
            proxy-groups:
              - {name: Main, type: select, proxies: [Auto, DIRECT]}
              - {name: Home, type: select, proxies: [DIRECT, Main]}
              - {name: Ads, type: select, proxies: [REJECT, DIRECT]}
              - {name: Nested, type: select, proxies: [Home]}
            rules:
              - DOMAIN-SUFFIX,example.com,Main
              - "DOMAIN,lan.example,Nested"
              - DOMAIN-KEYWORD,ads,Ads
              - IP-CIDR,10.0.0.0/8,DIRECT,no-resolve
              - RULE-SET,streaming,Main
              - GEOIP,CN,DIRECT
              - DOMAIN-SUFFIX,example.com,Main
              - MATCH,Main
            """)!;
        Assert.Equal("DOMAIN-SUFFIX,example.com,PROXY\nDOMAIN,lan.example,DIRECT\nDOMAIN-KEYWORD,ads,REJECT\nIP-CIDR,10.0.0.0/8,DIRECT", converted.Text);
        Assert.Equal((4, 2), (converted.Kept, converted.Skipped));
        Assert.Equal(4, DomainRoute.Parse(converted.Text).Count);
    }

    [Fact]
    public void CopiedLinesWorkToo()
    {
        var converted = ClashRuleText.Convert("rules:\n  - DOMAIN-SUFFIX,a.example,🚀 节点选择\n  - 'DOMAIN,b.example,REJECT-DROP'\n")!;
        Assert.Equal("DOMAIN-SUFFIX,a.example,PROXY\nDOMAIN,b.example,REJECT", converted.Text);
    }

    [Theory]
    [InlineData("")]
    [InlineData("DOMAIN-SUFFIX,example.com,DIRECT\n# note")]
    [InlineData("hello")]
    public void NothingToConvertChangesNothing(string text) => Assert.Null(ClashRuleText.Convert(text));
}
