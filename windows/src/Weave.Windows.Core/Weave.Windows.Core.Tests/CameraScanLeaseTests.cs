namespace Weave.Windows.Core.Tests;

public sealed class CameraScanLeaseTests
{
    private const string Qr="https://synthetic.invalid/subscription";
    private const string Other="weave://lan/v1/synthetic";
    [Fact]
    public void FirstFrameCannotAcceptBeforeActualOpened()
    {
        var owner=new CameraScanLease();
        Assert.False(owner.CanCapture);
        Assert.False(owner.TryAccept(Qr));
        Assert.True(owner.TryOpen());
        Assert.True(owner.CanCapture);
    }
    [Fact]
    public void UserDismissalBeforeQueuedFoundRejectsWithoutHandoff()
    {
        var owner=new CameraScanLease();
        Assert.True(owner.TryOpen());owner.Closing();
        Assert.False(owner.CanCapture);
        Assert.False(owner.TryAccept(Qr));
        Assert.Null(owner.CompleteAfterCleanup(true,true));
    }
    [Fact]
    public void ValidActualOpenFoundAndProgrammaticCloseReturnsExactlyOnce()
    {
        var owner=new CameraScanLease();
        Assert.True(owner.TryOpen());
        Assert.True(owner.TryAccept(Qr));
        Assert.False(owner.CanCapture);
        Assert.False(owner.TryAccept(Other));
        owner.Closing();
        Assert.Equal(Qr,owner.CompleteAfterCleanup(true,true));
        Assert.Null(owner.CompleteAfterCleanup(true,true));
        Assert.False(owner.TryAccept(Qr));
    }
    [Fact]
    public void HideFailureOrShutdownCancelsProvisionalResult()
    {
        var owner=new CameraScanLease();
        Assert.True(owner.TryOpen());Assert.True(owner.TryAccept(Qr));
        // No actual closing receipt; cancellation invalidates the provisional result.
        owner.Cancel();
        Assert.Null(owner.CompleteAfterCleanup(true,true));
    }
    [Fact]
    public void AcceptedResultWithoutActualClosingIsNotAnAuthorizedHandoff()
    {
        var owner=new CameraScanLease();
        Assert.True(owner.TryOpen());Assert.True(owner.TryAccept(Qr));
        Assert.Null(owner.CompleteAfterCleanup(true,true));
    }
    [Theory]
    [InlineData(false,true)]
    [InlineData(true,false)]
    [InlineData(false,false)]
    public void ResultRequiresSettledCleanupAndCurrentWindow(bool cleanup,bool current)
    {
        var owner=new CameraScanLease();
        Assert.True(owner.TryOpen());Assert.True(owner.TryAccept(Qr));owner.Closing();
        Assert.Null(owner.CompleteAfterCleanup(cleanup,current));
        Assert.False(owner.CanCapture);
    }
    [Fact]
    public void CloseBeforeOpenCannotBeginCameraOrAcceptLateResult()
    {
        var owner=new CameraScanLease();owner.Closing();
        Assert.False(owner.TryOpen());
        Assert.False(owner.CanCapture);Assert.False(owner.TryAccept(Qr));
        Assert.Null(owner.CompleteAfterCleanup(true,true));
    }
    [Fact]
    public void CancelAfterAcceptedClosingStillPreventsLateHandoff()
    {
        var owner=new CameraScanLease();
        Assert.True(owner.TryOpen());Assert.True(owner.TryAccept(Qr));owner.Closing();
        owner.Cancel();
        Assert.Null(owner.CompleteAfterCleanup(true,true));
    }
    [Fact]
    public void OldQueuedOwnerCannotAffectFreshIndependentScan()
    {
        var old=new CameraScanLease();Assert.True(old.TryOpen());old.Closing();
        Assert.Null(old.CompleteAfterCleanup(true,true));
        var next=new CameraScanLease();Assert.True(next.TryOpen());
        Assert.False(old.TryAccept(Other));Assert.False(old.TryOpen());
        Assert.True(next.TryAccept(Qr));next.Closing();
        Assert.Equal(Qr,next.CompleteAfterCleanup(true,true));
    }
    [Fact]
    public void StartupOrPermissionFailureNeverAuthorizesAnyResult()
    {
        var owner=new CameraScanLease();
        owner.Cancel();Assert.False(owner.TryOpen());
        Assert.False(owner.TryAccept(Qr));Assert.Null(owner.CompleteAfterCleanup(false,true));
    }
}

public sealed class CameraFrameGateTests
{
    [Fact]
    public async Task DisposeMustWaitActualInFlightFrameBeforeReaderRelease()
    {
        var gate=new CameraFrameGate();Assert.True(gate.TryEnter());
        var drain=gate.StopAndDrainAsync();
        try
        {
            Assert.False(drain.IsCompleted);
            Assert.False(gate.CanPublish);
            Assert.False(gate.TryEnter());
            Assert.False(gate.TryRetireForResult());
        }
        finally{gate.Leave();}
        await drain.WaitAsync(TimeSpan.FromSeconds(1));
        Assert.True(drain.IsCompletedSuccessfully);
        Assert.False(gate.TryEnter());
    }
    [Fact]
    public async Task ValidFoundStopsFutureFramesButOwnCurrentCallbackMustDrain()
    {
        var gate=new CameraFrameGate();Assert.True(gate.TryEnter());
        Assert.True(gate.CanPublish);Assert.True(gate.TryRetireForResult());
        Assert.False(gate.CanPublish);Assert.False(gate.TryEnter());
        var drain=gate.StopAndDrainAsync();
        try{Assert.False(drain.IsCompleted);Assert.False(gate.TryRetireForResult());}
        finally{gate.Leave();}
        await drain.WaitAsync(TimeSpan.FromSeconds(1));
    }
    [Fact]
    public async Task EarlyStopWithoutFrameDrainsAndRejectsAllLateWork()
    {
        var gate=new CameraFrameGate();
        await gate.StopAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(1));
        Assert.False(gate.TryEnter());Assert.False(gate.CanPublish);Assert.False(gate.TryRetireForResult());
    }
    [Fact]
    public void ExactlyOneActiveFramePerOwnerWhileLive()
    {
        var gate=new CameraFrameGate();
        Assert.True(gate.TryEnter());Assert.False(gate.TryEnter());
        gate.Leave();Assert.True(gate.TryEnter());gate.Leave();
    }
    [Fact]
    public async Task FoundCannotRetireWithoutOwningAFrame()
    {
        var gate=new CameraFrameGate();
        Assert.False(gate.TryRetireForResult());
        Assert.True(gate.TryEnter());gate.Leave();
        await gate.StopAndDrainAsync();
    }
}

public sealed class CameraScanSlotTests
{
    [Fact]
    public async Task BusyOwnerAndShutdownDrainRemainUntilActualFrameAndCleanupSettled()
    {
        var slot=new CameraScanSlot();
        var lease=Assert.IsType<CameraScanLease>(slot.TryBegin());
        Assert.True(lease.TryOpen());
        var frame=new CameraFrameGate();Assert.True(frame.TryEnter());
        Assert.True(lease.TryAccept("https://synthetic.invalid/one"));
        lease.Closing();
        var stopped=frame.StopAndDrainAsync();
        var shutdown=slot.Drain;
        Assert.False(stopped.IsCompleted);Assert.False(shutdown.IsCompleted);
        Assert.Null(slot.TryBegin());
        Assert.Throws<InvalidOperationException>(()=>slot.End(lease,true));
        Assert.True(slot.IsOwner(lease));
        frame.Leave();await stopped.WaitAsync(TimeSpan.FromSeconds(1));
        Assert.False(shutdown.IsCompleted);Assert.Null(slot.TryBegin());
        Assert.Equal("https://synthetic.invalid/one",lease.CompleteAfterCleanup(true,true));
        Assert.True(slot.End(lease,true));
        await shutdown.WaitAsync(TimeSpan.FromSeconds(1));
        var next=Assert.IsType<CameraScanLease>(slot.TryBegin());
        Assert.NotSame(lease,next);Assert.False(slot.End(lease,true));
        Assert.True(slot.IsOwner(next));Assert.False(slot.Drain.IsCompleted);
    }

    [Fact]
    public async Task FailedCameraReleaseNeverPermitsAnotherSameProcessOwner()
    {
        var slot=new CameraScanSlot();var lease=Assert.IsType<CameraScanLease>(slot.TryBegin());
        Assert.True(lease.TryOpen());Assert.True(lease.TryAccept("synthetic"));
        lease.Closing();var drain=slot.Drain;
        Assert.Null(lease.CompleteAfterCleanup(false,true));
        Assert.True(slot.End(lease,false));await drain.WaitAsync(TimeSpan.FromSeconds(1));
        Assert.True(slot.CleanupUnconfirmed);Assert.Null(slot.TryBegin());
    }

    [Fact]
    public async Task CloseDuringStartupRetiresResultAndShutdownWaitsForCleanup()
    {
        var slot=new CameraScanSlot();var lease=Assert.IsType<CameraScanLease>(slot.TryBegin());
        Assert.True(lease.TryOpen());
        // Initialization has been requested; user closes before completion.
        var drain=slot.Drain;lease.Closing();
        Assert.False(lease.TryAccept("late first frame"));Assert.False(drain.IsCompleted);
        Assert.Null(slot.TryBegin());
        Assert.Null(lease.CompleteAfterCleanup(true,true));
        Assert.True(slot.End(lease,true));await drain.WaitAsync(TimeSpan.FromSeconds(1));
        Assert.False(slot.CleanupUnconfirmed);
        Assert.NotNull(slot.TryBegin());
    }
}
