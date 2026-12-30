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

    private static PageVisitMemory.Viewport Measured(double span, double viewport = 600, double padding = 32)
        => new(span + viewport, span + viewport, span + viewport, viewport, span, padding);

    private static (PageVisitMemory memory, PageVisitMemory.Visit settings) SeedActualSettingsReturn()
    {
        var m = new PageVisitMemory();
        var initial = m.Begin("1", "2", 0); m.Complete(initial);
        var setting = m.Begin("2", "3", 173.4); m.Complete(setting);
        var route = m.Begin("3", "2", 410.8); m.Complete(route);
        return (m, m.Begin("2", "3", 173.4));
    }

    [Fact] public void ActualMeasuredSettingsReturnDoesNotClampToPreviousRoute()
    {
        // #279 observed settings desired 410.8, old route scroll span 289,
        // final settings actual span 1027. 600 DIP viewport is synthetic for
        // this closed measure fixture, not a claim about the hosted frame.
        var (m, visit) = SeedActualSettingsReturn();
        Assert.Equal(410.8, visit.Offset);
        var stale = Measured(289) with { PageHeight = 1627 };
        Assert.False(m.TryPlanRestore(visit, stale, out _));
        Assert.True(m.OwnsRestore(visit));
        var ready = Measured(1027);
        Assert.True(m.TryPlanRestore(visit, ready, out var target));
        Assert.Equal(410.8, target);
        Assert.False(m.TryCompleteRestore(visit, target, 289));
        Assert.True(m.TryCompleteRestore(visit, target, 410.8));
        Assert.False(m.OwnsRestore(visit));
    }

    [Fact] public void ExistingPageContentActuallyShrankClampsToNewCoherentRange()
    {
        var (m, visit) = SeedActualSettingsReturn();
        Assert.True(m.TryPlanRestore(visit, Measured(120), out var target));
        Assert.Equal(120, target);
        Assert.True(m.TryCompleteRestore(visit, target, 120));
    }

    [Fact] public void CoherentZeroScrollableExtentRestoresTop()
    {
        var (m, visit) = SeedActualSettingsReturn();
        Assert.True(m.TryPlanRestore(visit, new(400,400,400,600,0,32), out var target));
        Assert.Equal(0, target);
        Assert.True(m.TryCompleteRestore(visit, target, 0));
    }

    [Fact] public void ViewportStretchedShortContentAndOwnPaddingAreValid()
    {
        var (m, visit) = SeedActualSettingsReturn();
        Assert.True(m.TryPlanRestore(visit, new(400,400,600,600,0,32), out var top));
        Assert.Equal(0, top);
        Assert.True(m.TryPlanRestore(visit, new(800,800,832,600,232,32), out var clipped));
        Assert.Equal(232, clipped);
    }

    [Fact] public void StaleExtentWithAlreadyUpdatedStackCannotAuthorizeRestore()
    {
        var (m, visit) = SeedActualSettingsReturn();
        Assert.False(m.TryPlanRestore(visit, new(1627,1627,889,600,289,32), out _));
        Assert.False(m.TryPlanRestore(visit, new(889,889,1627,600,1027,32), out _));
        Assert.False(m.TryPlanRestore(visit, new(1627,1627,1627,600,289,32), out _));
        Assert.True(m.OwnsRestore(visit));
    }

    [Theory]
    [InlineData(0)] [InlineData(1)] [InlineData(2)] [InlineData(3)] [InlineData(4)] [InlineData(5)]
    public void InvalidMeasuredComponentNeverAuthorizes(int member)
    {
        var (m, visit) = SeedActualSettingsReturn();
        var v = Measured(1027);
        v = member switch { 0 => v with { PageHeight = double.NaN }, 1 => v with { StackHeight = 0 },
            2 => v with { ExtentHeight = double.PositiveInfinity }, 3 => v with { ViewportHeight = 0 },
            4 => v with { ScrollableHeight = -1 }, _ => v with { VerticalPadding = -1 } };
        Assert.False(m.TryPlanRestore(visit, v, out _));
        Assert.True(m.OwnsRestore(visit));
    }

    [Fact] public void RapidOvertakenRestoreCannotPlanOrCompleteEvenSamePageName()
    {
        var (m, old) = SeedActualSettingsReturn();
        m.Begin("3", "2", 289);
        var current = m.Begin("2", "3", 0);
        Assert.Equal(old, current); Assert.NotSame(old, current);
        Assert.False(m.TryPlanRestore(old, Measured(1027), out _));
        Assert.False(m.TryCompleteRestore(old, 410.8, 410.8));
        Assert.True(m.OwnsRestore(current));
        Assert.True(m.TryPlanRestore(current, Measured(1027), out var desired));
        Assert.Equal(410.8, desired);
    }

    [Fact] public void DeliberateUserInputCancelsPendingAndNextVisitRemembersLiveUserViewport()
    {
        var (m, visit) = SeedActualSettingsReturn();
        m.TakeViewportForUser();
        Assert.True(m.IsCurrent(visit));
        Assert.False(m.OwnsRestore(visit));
        Assert.False(m.TryPlanRestore(visit, Measured(1027), out _));
        Assert.False(m.TryCompleteRestore(visit, 410.8, 410.8));
        var route = m.Begin("3","2",739); m.Complete(route);
        Assert.Equal(739, m.Begin("2","3",173.4).Offset);
    }

    [Fact] public void AbandonedUnmeasuredViewportNeverBecomesOutgoingMemory()
    {
        var (m, visit) = SeedActualSettingsReturn();
        m.AbandonRestore(visit);
        Assert.True(m.IsCurrent(visit));
        Assert.False(m.OwnsRestore(visit));
        Assert.False(m.TryPlanRestore(visit, Measured(1027), out _));
        m.Complete(visit); // late old callback cannot grant ownership
        var route=m.Begin("3","2",289);m.Complete(route);
        Assert.Equal(410.8,m.Begin("2","3",173.4).Offset);
    }

    [Fact] public void UserCanTakePreviouslyAbandonedViewport()
    {
        var (m, visit) = SeedActualSettingsReturn();
        m.AbandonRestore(visit); m.TakeViewportForUser();
        var route=m.Begin("3","2",502);m.Complete(route);
        Assert.Equal(502,m.Begin("2","3",173.4).Offset);
    }

    [Fact] public void UnknownAndIgnoredOrMismatchedOffsetRemainUnowned()
    {
        var (m, visit) = SeedActualSettingsReturn();
        Assert.False(m.TryCompleteRestore(visit,410.8,double.NaN));
        Assert.False(m.TryCompleteRestore(visit,410.8,289));
        Assert.False(m.TryCompleteRestore(visit,double.NaN,410.8));
        Assert.True(m.OwnsRestore(visit));
        Assert.True(m.TryCompleteRestore(visit,410.8,410.6)); // DIP rounding
        Assert.False(m.OwnsRestore(visit));
    }

    [Fact] public void InvalidOutgoingOffsetCannotEraseLastKnownPosition()
    {
        var (m, visit) = SeedActualSettingsReturn(); m.Complete(visit);
        var route = m.Begin("3","2",double.NaN); m.Complete(route);
        Assert.Equal(410.8,m.Begin("2","3",173.4).Offset);
    }

    [Fact] public void StaleTallerPriorStackAndExtentCannotAuthorizeSmallerActivePage()
    {
        var (m, visit) = SeedActualSettingsReturn();
        // New active page 889; previous taller stack/extent 1627 and
        // span1027 are internally coherent, but are not this page's geometry.
        Assert.False(m.TryPlanRestore(visit, new(889,1627,1627,600,1027,32), out _));
        Assert.True(m.OwnsRestore(visit));
        Assert.True(m.TryPlanRestore(visit, new(889,889,889,600,289,32), out var target));
        Assert.Equal(289,target);
    }
}
