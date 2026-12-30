namespace Weave.Windows.Core.Tests;

public sealed class KnotPresentationTests
{
    [Fact]
    public void HiddenLoadedDashboardSuppressesFramesEvenWithCurrentGeneration()
    {
        var p = new KnotPresentation();
        p.Request(KnotState.Connecting);
        Assert.True(p.CanRender(false,false));
        Assert.True(p.CanPublish(false,false,1,1));
        Assert.True(p.SetVisible(false)); Assert.False(p.SetVisible(false));
        Assert.False(p.CanRender(false,false));
        Assert.False(p.CanPublish(false,false,2,2));
        Assert.Equal(KnotState.Connecting,p.Target);
        Assert.Equal(0.7,p.SettledProgress);
        Assert.True(p.SetVisible(true)); Assert.False(p.SetVisible(true));
        Assert.True(p.CanRender(false,false));
        Assert.False(p.CanPublish(false,false,1,3)); // in-flight pre-hide frame
        Assert.False(p.CanPublish(false,false,2,3)); // late intermediate frame
        Assert.True(p.CanPublish(false,false,3,3));
    }

    [Fact]
    public void DesiredConnectionStateChangesWhileHiddenAndReturnUsesOnlyLatest()
    {
        var p=new KnotPresentation();
        p.Request(KnotState.Connecting);p.SetVisible(false);
        p.Request(KnotState.Connected); // completion while hidden
        Assert.Equal(KnotState.Connected,p.Target);Assert.Equal(1,p.SettledProgress);
        Assert.False(p.CanRender(false,false));
        p.SetVisible(true);Assert.Equal(KnotState.Connected,p.Target);Assert.Equal(1,p.SettledProgress);
        var oldPalette = new KnotPalette("2B3866","7BA3A3","A599C2","27324F","CF6A50","5E657F",false);
        var newPalette = oldPalette with { Dark = true };
        Assert.False(p.CanReusePaint(KnotState.Connecting,oldPalette,oldPalette));
        Assert.False(p.CanReusePaint(KnotState.Connected,oldPalette,newPalette));
        Assert.False(p.CanReusePaint(null,oldPalette,oldPalette));
        Assert.True(p.CanReusePaint(KnotState.Connected,oldPalette,oldPalette));
        p.SetVisible(false);p.Request(KnotState.Idle);p.Request(KnotState.Connecting);p.Request(KnotState.Idle);
        p.SetVisible(true);Assert.Equal(KnotState.Idle,p.Target);Assert.Equal(1,p.SettledProgress);
    }

    [Fact]
    public void UnloadedAndPermanentCloseFenceVisibleAndHiddenWork()
    {
        var p=new KnotPresentation();
        foreach(bool visible in new[]{false,true})
        {
            p.SetVisible(visible);
            Assert.False(p.CanRender(true,false));
            Assert.False(p.CanRender(false,true));
            Assert.False(p.CanPublish(true,false,1,1));
            Assert.False(p.CanPublish(false,true,1,1));
        }
    }

    [Fact]
    public void VisibleCurveMatchesOriginalAndResumeBeginsFromSettledProgress()
    {
        var p=new KnotPresentation();p.Request(KnotState.Connecting);
        foreach(var t in new[]{0d,.033,.2,1d,3d,10d,100d})
        {
            var elapsed=TimeSpan.FromSeconds(t);
            var expected=.85*(1-Math.Exp(-elapsed.TotalSeconds/.75))+.015*Math.Sin(elapsed.TotalSeconds*2.4);
            Assert.Equal(expected,KnotPresentation.ConnectingProgress(0,elapsed),12);
        }
        p.SetVisible(false);p.SetVisible(true);
        Assert.Equal(.7,KnotPresentation.ConnectingProgress(p.SettledProgress,TimeSpan.Zero),12);
        Assert.InRange(KnotPresentation.ConnectingProgress(p.SettledProgress,TimeSpan.FromSeconds(10)),.82,.88);
    }

    [Fact]
    public void CompactCollapsedElementStopsVisibleDashboardAndRejectsOldPublication()
    {
        var state = new KnotPresentation();
        state.Request(KnotState.Connecting);
        Assert.True(state.CanRender(false, false));
        Assert.False(state.SetVisible(true));
        Assert.True(state.SetElementVisible(false));
        Assert.False(state.CanRender(false, false));
        Assert.False(state.CanPublish(false, false, 12, 12));
        state.Request(KnotState.Connected);
        Assert.Equal(KnotState.Connected, state.Target);
        Assert.True(state.SetElementVisible(true));
        Assert.True(state.CanRender(false, false));
        Assert.Equal(1, state.SettledProgress);
        Assert.False(state.CanPublish(false, false, 12, 14));
        Assert.True(state.CanPublish(false, false, 14, 14));
    }

    [Fact]
    public void ExpandingElementWhileDashboardIsAwayDoesNotResumeUntilBothAreVisible()
    {
        var state = new KnotPresentation();
        state.Request(KnotState.Connecting);
        Assert.True(state.SetElementVisible(false));
        Assert.False(state.SetVisible(false)); // effective visibility was already false
        Assert.False(state.SetElementVisible(true));
        Assert.False(state.CanRender(false, false));
        Assert.Equal(0.7, state.SettledProgress);
        Assert.True(state.SetVisible(true));
        Assert.True(state.CanRender(false, false));
        Assert.False(state.SetVisible(true));
        Assert.False(state.SetElementVisible(true));
        Assert.True(state.SetVisible(false));
        Assert.False(state.SetElementVisible(false));
        Assert.False(state.SetVisible(true)); // still collapsed on selected dashboard
        Assert.False(state.CanRender(false, false));
        Assert.True(state.SetElementVisible(true));
        Assert.True(state.CanRender(false, false));
    }

    [Fact]
    public void CompactElementVisibilityCannotBypassUnloadedOrPermanentCloseFence()
    {
        var state = new KnotPresentation();
        Assert.True(state.SetElementVisible(false));
        Assert.True(state.SetElementVisible(true));
        Assert.False(state.CanRender(true, false));
        Assert.False(state.CanPublish(true, false, 1, 1));
        Assert.False(state.CanRender(false, true));
        Assert.False(state.CanPublish(false, true, 1, 1));
    }
}
