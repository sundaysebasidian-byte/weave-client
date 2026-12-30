using Weave.Windows.Core;
using Xunit;
namespace Weave.Windows.Core.Tests;

public sealed class KnotColorAllocationTests
{
    // A normal 160px render needs one float RGBA canvas (16 bytes/pixel),
    // one BGRA result (4 bytes/pixel), and two quarter-size shadow buffers.
    // Keep a modest constant overhead, not a noisy elapsed-time machine test.
    private const int Size=160;
    private const long Ceiling=Size*Size*20L+2L*(Size/4)*(Size/4)*4+32*1024;

    [Fact]
    public void ConnectedColorMixDoesNotAllocatePerPixel()
    {
        var theme=Appearance.Themes[0].Dark;
        var palette=new KnotPalette(theme.Knot[0],theme.Knot[1],theme.Knot[2],theme.Ink,theme.Sun,theme.Muted,true);
        _=KnotRenderer.Render(Size,palette,KnotState.Connected,1);
        long start=GC.GetAllocatedBytesForCurrentThread();
        var result=KnotRenderer.Render(Size,palette,KnotState.Connected,1);
        var allocated=GC.GetAllocatedBytesForCurrentThread()-start;
        Assert.Equal(Size*Size*4,result.Length);
        Assert.True(result.Any(x=>x!=0));
        Assert.InRange(allocated,Size*Size*20L,Ceiling);
    }

    [Fact]
    public void ConnectingColorMixDoesNotAllocatePerRibbonStroke()
    {
        var theme=Appearance.Themes[0].Light;
        var palette=new KnotPalette(theme.Knot[0],theme.Knot[1],theme.Knot[2],theme.Ink,theme.Sun,theme.Muted,false);
        _=KnotRenderer.Render(Size,palette,KnotState.Connecting,0.85);
        long start=GC.GetAllocatedBytesForCurrentThread();
        var result=KnotRenderer.Render(Size,palette,KnotState.Connecting,0.85);
        var allocated=GC.GetAllocatedBytesForCurrentThread()-start;
        Assert.Equal(Size*Size*4,result.Length);
        Assert.True(result.Any(x=>x!=0));
        Assert.InRange(allocated,Size*Size*20L,Ceiling);
    }
}
