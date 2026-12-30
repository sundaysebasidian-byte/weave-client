using Weave.Windows.Core;
using Xunit;

namespace Weave.Windows.Core.Tests;

public class RouteProcessDraftOwnerTests
{
    [Fact] public void CurrentExactRouteOwnerOnly()
    {
        var pages = new PageVisitMemory();
        Assert.Null(RouteProcessDraftOwner.Capture(pages,"2",0,"app.exe"));
        pages.Begin("0","2",0);
        var owner=RouteProcessDraftOwner.Capture(pages,"2",4,"app.exe")!;
        Assert.True(owner.Owns(pages,"2",4,"app.exe",true));
        Assert.False(owner.Owns(pages,"2",3,"app.exe",true));
        Assert.False(owner.Owns(pages,"2",4,"App.exe",true));
        Assert.False(owner.Owns(pages,"2",4," app.exe",true));
        Assert.False(owner.Owns(pages,"2",4,"app.exe",false));
        Assert.False(owner.Owns(pages,"1",4,"app.exe",true));
        Assert.Null(RouteProcessDraftOwner.Capture(pages,"1",4,"app.exe"));
    }
    [Fact] public void AwayAndBackSameDraftDoesNotReviveConsentOrFocus()
    {
        var pages=new PageVisitMemory();
        pages.Begin("0","2",0);
        var old=RouteProcessDraftOwner.Capture(pages,"2",5,"same.exe")!;
        pages.Begin("2","1",0);
        Assert.False(old.Owns(pages,"1",5,"same.exe",true));
        pages.Begin("1","2",0);
        // Old page-string-and-draft-value guard would return true.
        Assert.True("2"=="2" && "same.exe"=="same.exe");
        Assert.False(old.Owns(pages,"2",5,"same.exe",true));
        Assert.True(RouteProcessDraftOwner.Capture(pages,"2",5,"same.exe")!.Owns(pages,"2",5,"same.exe",true));
    }
    [Fact] public void EditThenRestoreExactTextRetiresOldRevision()
    {
        var pages=new PageVisitMemory();pages.Begin("0","2",0);
        var old=RouteProcessDraftOwner.Capture(pages,"2",5,"same.exe")!;
        Assert.False(old.Owns(pages,"2",6,"other.exe",true));
        Assert.False(old.Owns(pages,"2",7,"same.exe",true));
    }
    [Fact] public void CapturedNewFilledDraftGetsNewOwnerOnly()
    {
        var pages=new PageVisitMemory();pages.Begin("0","2",0);
        var before=RouteProcessDraftOwner.Capture(pages,"2",5,"")!;
        var after=RouteProcessDraftOwner.Capture(pages,"2",6,"app.exe")!;
        Assert.False(before.Owns(pages,"2",6,"app.exe",true));Assert.True(after.Owns(pages,"2",6,"app.exe",true));
        // A next draft edit is separate even if text later equals the filled value.
        Assert.False(after.Owns(pages,"2",8,"app.exe",true));
    }
    [Fact] public void EqualPageAndViewportInOtherMemoryNeverGuardsThisDraft()
    {
        var left=new PageVisitMemory();var right=new PageVisitMemory();
        left.Begin("0","2",0);right.Begin("0","2",0);
        var owner=RouteProcessDraftOwner.Capture(left,"2",0,"app.exe")!;
        Assert.False(owner.Owns(right,"2",0,"app.exe",true));
    }
}
