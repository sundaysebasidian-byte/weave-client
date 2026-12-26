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
}
