namespace Weave.Windows.Core.Tests;

public sealed class DomainRuleDraftTests
{
    [Fact] public void InvalidOrFailedSaveNeverChangesCommittedRules()
    {
        var s=new DomainRuleDraft(); s.Restore("DOMAIN-SUFFIX,old.example,DIRECT");
        int writes=0;
        Assert.Throws<InvalidDataException>(()=>s.ValidateAndSave("invalid",_=>{writes++;return true;}));
        Assert.Equal(0,writes); Assert.Null(s.ValidateAndSave("DOMAIN,new.example,REJECT",_=>{writes++;return false;}));
        Assert.Equal(1,writes); Assert.Equal("DOMAIN-SUFFIX,old.example,DIRECT",s.Committed);
        Assert.True(s.Differs("DOMAIN,new.example,REJECT"));
    }

    [Fact] public void SuccessfulExplicitSaveAlonePublishesOrClearsRules()
    {
        var s=new DomainRuleDraft();s.Restore(null);
        var text="DOMAIN,a.example,DIRECT\nDOMAIN,b.example,REJECT";
        Assert.Equal(2,s.ValidateAndSave(text,x=>x==text));
        Assert.Equal(text,s.Committed);Assert.False(s.Differs(text.Replace("\n","\r\n")));Assert.True(s.Differs(""));
        Assert.Null(s.ValidateAndSave("",_=>false));Assert.Equal(text,s.Committed);
        Assert.Equal(0,s.ValidateAndSave("",_=>true));Assert.Equal("",s.Committed);
    }

    [Fact] public void CidrRulesRejectCoreIncompatibleSpellingsBeforeAnyPersistence()
    {
        var draft = new DomainRuleDraft();
        const string previous = "DOMAIN-SUFFIX,old.example,DIRECT";
        draft.Restore(previous);
        var writes = 0;
        string[] unsupported =
        [
            "IP-CIDR,127.1/8,REJECT",
            "IP-CIDR,0x7f000001/32,REJECT",
            "IP-CIDR,2130706433/32,REJECT",
            "IP-CIDR,0177.0.0.1/8,REJECT",
            "IP-CIDR,192.168.001.1/24,REJECT",
            "IP-CIDR,192.000.002.1/24,REJECT",
            "IP-CIDR,192.0.2/24,REJECT",
            "IP-CIDR,192.0.2.1/+24,REJECT",
            "IP-CIDR,192.0.2.1/-0,REJECT",
            "IP-CIDR,192.0.2.1/024,REJECT",
            "IP-CIDR,192.0.2.1/ 24,REJECT",
            "IP-CIDR,192.0.2.1/00,REJECT",
            "IP-CIDR6,[2001:db8::1]/64,REJECT",
            "IP-CIDR6,fe80::1%0/64,REJECT",
            "IP-CIDR6,fe80::1%7/64,REJECT",
            "IP-CIDR6,fe80::1%eth0/64,REJECT",
            "IP-CIDR6,2001:db8::1%25/64,REJECT",
            "IP-CIDR6,[::ffff:192.0.2.1]/120,REJECT",
            "IP-CIDR6,2001:db8::1/+64,REJECT",
            "IP-CIDR6,2001:db8::1/064,REJECT",
            "IP-CIDR6,2001:db8::1/-0,REJECT",
            "IP-CIDR6,2001:db8::1/ 64,REJECT",
            "IP-CIDR6,2001:db8::1/0128,REJECT",
            "IP-CIDR6,::ffff:192.000.2.1/120,REJECT",
            "IP-CIDR6,::ffff:192.0.2.001/120,REJECT",
            "IP-CIDR6,::ffff:192.0.2/120,REJECT",
            "IP-CIDR,192.0.2.1/33,REJECT",
            "IP-CIDR6,2001:db8::1/129,REJECT",
            "IP-CIDR,::1/32,REJECT",
            "IP-CIDR6,192.0.2.1/24,REJECT",
        ];
        foreach (var rule in unsupported)
        {
            var error = Assert.Throws<InvalidDataException>(() =>
                draft.ValidateAndSave(previous + "\n" + rule, _ => { writes++; return true; }));
            Assert.True(error.Message.Contains("第 2 行：", StringComparison.Ordinal) ||
                        error.Message.Contains("Line 2:", StringComparison.Ordinal), error.Message);
            Assert.Equal(previous, draft.Committed);
        }
        Assert.Equal(0, writes);
    }

    [Fact] public void ValidCoreCidrRulesPreserveUnmaskedTextAndSaveSemantics()
    {
        string[] valid =
        [
            "IP-CIDR,192.0.2.123/24,PROXY",
            "IP-CIDR,0.0.0.0/0,PROXY",
            "IP-CIDR,255.255.255.255/32,PROXY",
            "IP-CIDR,10.20.30.40/8,PROXY",
            "IP-CIDR,127.0.0.1/32,PROXY",
            "IP-CIDR,198.51.100.2/31,PROXY",
            "IP-CIDR,203.0.113.7/1,PROXY",
            "IP-CIDR,192.0.2.1/24,PROXY",
            "IP-CIDR,192.0.2.1/0,PROXY",
            "IP-CIDR,192.0.2.1/24,PROXY",
            "IP-CIDR6,::/0,PROXY",
            "IP-CIDR6,::1/128,PROXY",
            "IP-CIDR6,2001:db8::ABCD/48,PROXY",
            "IP-CIDR6,2001:0DB8:0000:0000:0000:0000:0000:0001/64,PROXY",
            "IP-CIDR6,fd57:6561:7665:0::1/126,PROXY",
            "IP-CIDR6,::ffff:192.0.2.1/120,PROXY",
            "IP-CIDR6,64:ff9b::192.0.2.1/96,PROXY",
            "IP-CIDR6,2001:db8:1:2:3:4:5:6/127,PROXY",
            "IP-CIDR6,FE80::1/64,PROXY",
            "IP-CIDR6,2001:db8::1/0,PROXY",
        ];
        foreach (var rule in valid)
        {
            var parsed = Assert.Single(DomainRoute.Parse(rule + ",no-resolve"));
            Assert.Equal(rule[..rule.LastIndexOf(',')] + ",DEFAULT,no-resolve", parsed.Compile());
            Assert.Equal(rule.Split(',')[1], parsed.Value);
        }
        var draft = new DomainRuleDraft();
        var text = string.Join("\n", valid);
        var writes = 0;
        Assert.Equal(valid.Length, draft.ValidateAndSave(text, value => { writes++; return value == text; }));
        Assert.Equal(1, writes);
        Assert.Equal(text, draft.Committed);
        Assert.Equal("Invalid rule IP subnet.", L.Translate("规则 IP 网段无效", "en"));
        Assert.Equal("规则 IP 网段无效", L.Translate("规则 IP 网段无效", "zh-CN"));
    }
}
