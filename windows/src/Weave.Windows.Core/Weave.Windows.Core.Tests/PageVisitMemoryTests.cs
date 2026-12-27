namespace Weave.Windows.Core.Tests;

public sealed class PageVisitMemoryTests
{
    [Fact] public void FirstArrivalStartsAtTopAndRemembersOutgoing()
    {
        var m=new PageVisitMemory();var v=m.Begin("home","routes",240);
        Assert.Equal("routes",v.Page);Assert.Equal(0,v.Offset);m.Complete(v);
        Assert.Equal(240,m.Begin("routes","home",120).Offset);
    }

    [Fact] public void VisitedPageRestoresItsOwnOffset()
    {
        var m=new PageVisitMemory();var a=m.Begin("home","routes",850);m.Complete(a);
        var b=m.Begin("routes","home",260);m.Complete(b);
        Assert.Equal(260,m.Begin("home","routes",850).Offset);
    }

    [Fact] public void PendingVisitCannotOverwritePriorPageOffset()
    {
        var m=new PageVisitMemory();var a=m.Begin("0","2",900);m.Complete(a);
        var b=m.Begin("2","0",300);m.Complete(b);
        m.Begin("0","2",900);
        var c=m.Begin("2","3",15);m.Complete(c);
        Assert.Equal(300,m.Begin("3","2",18).Offset);
    }

    [Fact] public void StaleCompletionCannotReleaseCurrentVisit()
    {
        var m=new PageVisitMemory();var a=m.Begin("0","2",700);var b=m.Begin("2","3",123);
        m.Complete(a);Assert.False(m.IsCurrent(a));Assert.True(m.IsCurrent(b));
        var c=m.Begin("3","2",321);Assert.Equal(0,c.Offset);m.Complete(c);
        Assert.Equal(0,m.Begin("2","3",90).Offset);
    }

    [Fact] public void ReturningBeforeFirstRestorePreservesSourceOffset()
    {
        var m=new PageVisitMemory();m.Begin("0","1",900);
        var b=m.Begin("1","0",15);Assert.Equal(900,b.Offset);
    }

    [Fact] public void ValueEqualVisitsAreNotTheSameVisit()
    {
        var m=new PageVisitMemory();var a=m.Begin("0","1",0);m.Begin("1","0",0);
        var b=m.Begin("0","1",0);Assert.Equal(a,b);Assert.False(m.IsCurrent(a));Assert.True(m.IsCurrent(b));
    }

    [Fact] public void FirstPageHasNoSyntheticVisitBeforeNavigation()
    {
        var m=new PageVisitMemory();Assert.Null(m.Current);Assert.True(m.IsCurrent(null));
        m.Begin("0","1",0);Assert.False(m.IsCurrent(null));
    }

    [Fact] public void UnacceptedQueueLeavesOffsetOwnershipPending()
    {
        var m=new PageVisitMemory();m.Begin("0","1",400); // no restoration callback
        var b=m.Begin("1","2",400);m.Complete(b);
        Assert.Equal(0,m.Begin("2","1",40).Offset);
    }

    [Fact] public void AfterCurrentCompletionUserScrollIsRememberedNormally()
    {
        var m=new PageVisitMemory();var a=m.Begin("0","1",400);m.Complete(a);
        var b=m.Begin("1","2",199);m.Complete(b);
        Assert.Equal(199,m.Begin("2","1",12).Offset);
    }

    [Fact] public void BurstRetainsOnlyInitialOutgoingAndLastRestoration()
    {
        var m=new PageVisitMemory();var tickets=new List<PageVisitMemory.Visit>();string page="0";
        for(var i=0;i<1000;i++){var next=i%2==0?"2":"3";tickets.Add(m.Begin(page,next,777));page=next;}
        var last=Assert.Single(tickets,m.IsCurrent);Assert.Same(tickets[^1],last);
        foreach(var old in tickets.Take(tickets.Count-1))m.Complete(old);
        m.Complete(last);Assert.Equal(777,m.Begin("3","0",15).Offset);
    }
}
