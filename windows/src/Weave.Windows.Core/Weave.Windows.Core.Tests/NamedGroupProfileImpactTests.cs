namespace Weave.Windows.Core.Tests;

public sealed class NamedGroupProfileImpactTests
{
    [Fact]
    public void UnattendedRefreshCannotDiscardOrChangeNamedMember()
    {
        var group = new NamedExitGroup(NamedExitGroupGraph.NewId(),"Policy",NamedExitStrategy.Failover,
            [NamedExitMember.Node("p","a"),NamedExitMember.Node("q","b")]);
        var unchanged=new ProfileReviewDiff("p","P",4,4,true,true,[],[],[],false,false,false,false,false);
        Assert.True(NamedGroupProfileImpact.Inspect([group],unchanged).SafeUnattended);
        Assert.False(NamedGroupProfileImpact.Inspect(null,unchanged).SafeUnattended);
        var removed=unchanged with {Removed=[new("a","A")]};
        Assert.Equal(1,NamedGroupProfileImpact.Inspect([group],removed).Removed);
        Assert.False(NamedGroupProfileImpact.Inspect([group],removed).SafeUnattended);
        var modified=unchanged with {Modified=[new("a","A")]};
        Assert.False(NamedGroupProfileImpact.Inspect([group],modified).SafeUnattended);
        Assert.True(NamedGroupProfileImpact.Inspect([group],unchanged with {Removed=[new("other","Other")]}).SafeUnattended);
        Assert.False(NamedGroupProfileImpact.Inspect([group],unchanged with {ConfigurationVerified=false}).SafeUnattended);
    }
}
