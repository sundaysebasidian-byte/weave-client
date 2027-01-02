using System.ComponentModel;

namespace Weave.Windows.Core.Tests;

public sealed class UpdateInstallerHandoffTests
{
    private sealed class ProcessStub : IDisposable
    {
        internal int DisposeCalls;
        internal Exception? DisposeError;
        public void Dispose()
        {
            DisposeCalls++;
            if (DisposeError is { } e) throw e;
        }
    }

    [Fact]
    public void InstallerStatusNeverInfersInstallationFromAnIdleLock()
    {
        var cases = new (InstallerProcessState? Owner, MachineMaintenanceState Machine, string Expected)[]
        {
            (null, MachineMaintenanceState.Idle, UpdateInstallerInspection.IdleKey),
            (null, MachineMaintenanceState.Active, UpdateInstallerExit.MaintenanceKey),
            (null, MachineMaintenanceState.Unknown, UpdateInstallerExit.MaintenanceUnknownKey),
            (InstallerProcessState.Running, MachineMaintenanceState.Idle, UpdateInstallerExit.RunningKey),
            (InstallerProcessState.Running, MachineMaintenanceState.Active, UpdateInstallerExit.RunningKey),
            (InstallerProcessState.Unknown, MachineMaintenanceState.Idle, UpdateInstallerExit.UnconfirmedKey),
            (InstallerProcessState.Exited, MachineMaintenanceState.Active, UpdateInstallerExit.MaintenanceKey),
            (InstallerProcessState.Exited, MachineMaintenanceState.Unknown, UpdateInstallerExit.MaintenanceUnknownKey),
            (InstallerProcessState.Exited, MachineMaintenanceState.Idle, UpdateInstallerInspection.ExitedKey)
        };
        foreach (var item in cases)
            Assert.Equal(item.Expected, UpdateInstallerInspection.FeedbackKey(item.Owner, item.Machine));
        Assert.Equal(UpdateInstallerExit.NonzeroKey, UpdateInstallerInspection.FeedbackKey(null,
            MachineMaintenanceState.Idle, UpdateInstallerExit.NonzeroKey));
        Assert.Equal(UpdateInstallerExit.MaintenanceKey, UpdateInstallerInspection.FeedbackKey(null,
            MachineMaintenanceState.Active, UpdateInstallerExit.ZeroKey));
        Assert.Contains("verify the current version", L.Translate(UpdateInstallerInspection.IdleKey, "en"));
    }

    private static Task NoWait(ProcessStub process, CancellationToken token) => Task.CompletedTask;

    [Fact]
    public void BeforeAnyLaunchStageMayBeRemoved()
    {
        var attempt = new UpdateInstallerHandoff<ProcessStub>();
        Assert.False(attempt.HasAcquiredProcess); Assert.False(attempt.ExitObserved);
        Assert.True(attempt.MayRemoveStage); Assert.False(attempt.RequiresReopen);
        attempt.ReleaseHandle();
    }

    [Fact]
    public void SuccessfulLaunchIsOwnedBeforeAnyPostLaunchLeaseRelease()
    {
        var p = new ProcessStub();
        var attempt = new UpdateInstallerHandoff<ProcessStub>();
        attempt.Launch(() => p);
        // This models the boundary before verified stream / pinned directory disposal.
        Assert.True(attempt.HasAcquiredProcess);
        Assert.False(attempt.MayRemoveStage);
        Assert.True(attempt.RequiresReopen);
        Assert.Equal(0, p.DisposeCalls);
    }

    [Fact]
    public void PostLaunchLeaseFaultDoesNotDeleteStageOrLoseHandle()
    {
        var p = new ProcessStub(); var attempt = new UpdateInstallerHandoff<ProcessStub>();
        var failure = new IOException("synthetic pinned lease disposal fault");
        try
        {
            attempt.Launch(() => p);
            throw failure;
        }
        catch (IOException caught) { Assert.Same(failure, caught); }
        finally { attempt.ReleaseHandle(); }
        Assert.False(attempt.MayRemoveStage); Assert.True(attempt.RequiresReopen);
        Assert.Equal(1, p.DisposeCalls);
        attempt.ReleaseHandle(); Assert.Equal(1, p.DisposeCalls);
    }

    [Theory]
    [InlineData(0, false)]
    [InlineData(1, true)]
    [InlineData(2, true)]
    [InlineData(5, true)]
    [InlineData(1223, true)]
    [InlineData(int.MinValue, true)]
    public async Task ExactWaitReadsExitCodeOnceAndChoosesHonestFeedback(int code, bool warning)
    {
        var p = new ProcessStub(); var attempt = new UpdateInstallerHandoff<ProcessStub>(); attempt.Launch(() => p);
        var waits = 0; var reads = 0;
        var result = await attempt.ObserveExitAsync((actual, token) =>
        {
            Assert.Same(p, actual); waits++; Assert.False(attempt.MayRemoveStage);return Task.CompletedTask;
        }, actual =>
        {
            Assert.Same(p, actual); reads++; Assert.True(attempt.ExitObserved); return code;
        }, CancellationToken.None);
        Assert.Equal(1, waits);Assert.Equal(1,reads);
        Assert.Equal(code,result.ExitCode);Assert.Equal(warning,result.IsWarning);
        Assert.Equal(warning ? UpdateInstallerExit.NonzeroKey : UpdateInstallerExit.ZeroKey, result.FeedbackKey);
        Assert.True(attempt.MayRemoveStage);Assert.False(attempt.RequiresReopen);
        attempt.ReleaseHandle();
        Assert.True(attempt.MayRemoveStage);Assert.Equal(1,p.DisposeCalls);
    }

    [Fact]
    public async Task WaitingCancellationDoesNotReadExitOrRemoveStageOrEnableNewAttempt()
    {
        var p=new ProcessStub(); var attempt=new UpdateInstallerHandoff<ProcessStub>(); attempt.Launch(()=>p);
        using var cts=new CancellationTokenSource(); var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int reads=0;
        var waiting=attempt.ObserveExitAsync(async (_,token)=>{entered.SetResult();await Task.Delay(Timeout.Infinite,token);},_=>{reads++;return 0;},cts.Token);
        await entered.Task; cts.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>waiting);
        Assert.False(attempt.ExitObserved);Assert.Equal(0,reads);
        Assert.False(attempt.MayRemoveStage);Assert.True(attempt.RequiresReopen);
        attempt.ReleaseHandle();Assert.Equal(1,p.DisposeCalls);
        Assert.False(attempt.MayRemoveStage);
    }

    [Fact]
    public async Task WaitFailureCannotBecomeSuccessfulExitOrPermitStageDeletion()
    {
        var p=new ProcessStub();var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        var ex=new IOException("synthetic wait fault");int reads=0;
        var observed=await Record.ExceptionAsync(()=>attempt.ObserveExitAsync((_,_)=>Task.FromException(ex),_=>{reads++;return 0;},CancellationToken.None));
        Assert.Same(ex,observed);Assert.Equal(0,reads);Assert.False(attempt.MayRemoveStage);Assert.True(attempt.RequiresReopen);
        attempt.ReleaseHandle();Assert.Equal(1,p.DisposeCalls);
    }

    [Fact]
    public async Task ExitCodeReadFailureAfterSuccessfulWaitRetainsActualExitEvidence()
    {
        var p=new ProcessStub();var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        var ex=new InvalidOperationException("synthetic exit metadata fault");
        var observed=await Record.ExceptionAsync(()=>attempt.ObserveExitAsync(NoWait,_=>throw ex,CancellationToken.None));
        Assert.Same(ex,observed);Assert.True(attempt.ExitObserved);Assert.True(attempt.MayRemoveStage);
        Assert.False(attempt.RequiresReopen);
        attempt.ReleaseHandle();Assert.Equal(1,p.DisposeCalls);
    }

    [Fact]
    public async Task LifetimeCancellationAfterExactWaitSuppressesResultButConfirmsExit()
    {
        var p=new ProcessStub();var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        using var cts=new CancellationTokenSource();int reads=0;
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>attempt.ObserveExitAsync((_,_)=>{cts.Cancel();return Task.CompletedTask;},_=>{reads++;return 0;},cts.Token));
        Assert.Equal(0,reads);Assert.True(attempt.ExitObserved);Assert.True(attempt.MayRemoveStage);Assert.False(attempt.RequiresReopen);
        attempt.ReleaseHandle();Assert.Equal(1,p.DisposeCalls);
    }

    [Fact]
    public async Task LifetimeCancellationDuringResultReadDoesNotPublishLateFeedback()
    {
        var p=new ProcessStub();var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        using var cts=new CancellationTokenSource();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>attempt.ObserveExitAsync(NoWait,_=>{cts.Cancel();return 0;},cts.Token));
        Assert.True(attempt.ExitObserved);Assert.True(attempt.MayRemoveStage);
        attempt.ReleaseHandle();
    }

    [Fact]
    public async Task AlreadyCanceledWaitDoesNotInvokeProcessOrDeleteStage()
    {
        var p=new ProcessStub();var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        using var cts=new CancellationTokenSource();cts.Cancel();int calls=0;
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>attempt.ObserveExitAsync((_,_)=>{calls++;return Task.CompletedTask;},_=>{calls++;return 0;},cts.Token));
        Assert.Equal(0,calls);Assert.False(attempt.MayRemoveStage);Assert.True(attempt.RequiresReopen);
        attempt.ReleaseHandle();Assert.Equal(1,p.DisposeCalls);
    }

    [Fact]
    public void MissingOrCanceledLaunchRetainsNoProcess()
    {
        var attempt=new UpdateInstallerHandoff<ProcessStub>();
        Assert.Throws<IOException>(()=>attempt.Launch(()=>null));
        // A returned-null shell launch is not an identifiable process. Keep
        // its possible stage and prevent a second launch; explicit UAC cancel is distinct.
        Assert.False(attempt.HasAcquiredProcess);Assert.False(attempt.MayRemoveStage);Assert.True(attempt.RequiresReopen);
        attempt.ReleaseHandle(); Assert.True(attempt.RequiresReopen);
        var uac=new UpdateInstallerHandoff<ProcessStub>();var error=new Win32Exception(1223);
        Assert.Same(error,Record.Exception(()=>uac.Launch(()=>throw error)));
        Assert.True(uac.MayRemoveStage);Assert.False(uac.HasAcquiredProcess);Assert.False(uac.RequiresReopen);
    }

    [Fact]
    public async Task ReleaseIsHandleOnlyAndCannotEraseUnconfirmedLaunch()
    {
        var p=new ProcessStub();var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        attempt.ReleaseHandle();attempt.ReleaseHandle();
        Assert.Equal(1,p.DisposeCalls);Assert.True(attempt.HasAcquiredProcess);Assert.False(attempt.ExitObserved);
        Assert.False(attempt.MayRemoveStage);Assert.True(attempt.RequiresReopen);
        await Assert.ThrowsAsync<InvalidOperationException>(()=>attempt.ObserveExitAsync(NoWait,_=>0,CancellationToken.None));
    }

    [Fact]
    public void HandleDisposeFaultCannotTurnUnconfirmedLaunchIntoCleanupEligibility()
    {
        var p=new ProcessStub{DisposeError=new IOException("synthetic handle release fault")};
        var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        Assert.Same(p.DisposeError,Record.Exception(attempt.ReleaseHandle));
        attempt.ReleaseHandle();Assert.Equal(1,p.DisposeCalls);
        Assert.True(attempt.RequiresReopen);Assert.False(attempt.MayRemoveStage);
    }

    [Fact]
    public async Task AttemptCannotLaunchOrObserveAgain()
    {
        var p=new ProcessStub();var attempt=new UpdateInstallerHandoff<ProcessStub>();attempt.Launch(()=>p);
        Assert.Throws<InvalidOperationException>(()=>attempt.Launch(()=>throw new Exception("must not relaunch")));
        await attempt.ObserveExitAsync(NoWait,_=>0,CancellationToken.None);
        await Assert.ThrowsAsync<InvalidOperationException>(()=>attempt.ObserveExitAsync((_,_)=>throw new Exception("must not wait twice"),_=>0,CancellationToken.None));
        attempt.ReleaseHandle();Assert.Equal(1,p.DisposeCalls);
    }

    [Fact]
    public async Task TransientWaitFailureCanBeReconciledOnlyByExactRetainedProcess()
    {
        var p = new ProcessStub();
        var attempt = new UpdateInstallerHandoff<ProcessStub>();
        attempt.Launch(() => p);
        await Assert.ThrowsAsync<IOException>(() => attempt.ObserveExitAsync(
            (_, _) => Task.FromException(new IOException("Transient observation fault")), _ => 0, CancellationToken.None));
        Assert.True(attempt.RequiresReopen);
        Assert.Equal(InstallerProcessState.Unknown, attempt.RecheckExit(actual =>
        { Assert.Same(p, actual); return InstallerProcessState.Unknown; }));
        Assert.True(attempt.RequiresReopen);
        Assert.Equal(InstallerProcessState.Running, attempt.RecheckExit(actual =>
        { Assert.Same(p, actual); return InstallerProcessState.Running; }));
        Assert.False(attempt.MayRemoveStage);
        Assert.Equal(InstallerProcessState.Exited, attempt.RecheckExit(actual =>
        { Assert.Same(p, actual); return InstallerProcessState.Exited; }));
        Assert.True(attempt.MayRemoveStage);
        Assert.False(attempt.RequiresReopen);
        Assert.Equal(InstallerProcessState.Exited, attempt.RecheckExit(_ => throw new Exception("Already confirmed")));
        Assert.Equal(0, p.DisposeCalls);
        attempt.ReleaseHandle();
        Assert.Equal(1, p.DisposeCalls);
    }

    [Fact]
    public void UnidentifiedOrReleasedProcessCannotBeReconciledByOtherProcess()
    {
        var missing = new UpdateInstallerHandoff<ProcessStub>();
        Assert.Throws<IOException>(() => missing.Launch(() => null));
        Assert.Equal(InstallerProcessState.Unknown, missing.RecheckExit(_ => throw new Exception("No actual owned process")));
        Assert.False(missing.MayRemoveStage);
        var released = new UpdateInstallerHandoff<ProcessStub>();
        released.Launch(() => new ProcessStub());
        released.ReleaseHandle();
        Assert.Equal(InstallerProcessState.Unknown, released.RecheckExit(_ => throw new Exception("No retained handle")));
        Assert.False(released.MayRemoveStage);
    }

    [Fact]
    public async Task PendingInitialWaitCanBeInspectedButNotReconciledInParallel()
    {
        var p = new ProcessStub(); var attempt = new UpdateInstallerHandoff<ProcessStub>(); attempt.Launch(() => p);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var waiting = attempt.ObserveExitAsync((_, _) => release.Task, _ => 0, CancellationToken.None);
        Assert.Equal(InstallerProcessState.Running, attempt.InspectProcess(actual =>
        { Assert.Same(p, actual); return InstallerProcessState.Running; }));
        Assert.Equal(InstallerProcessState.Unknown, attempt.RecheckExit(_ => throw new Exception("Do not reconcile active wait")));
        Assert.False(attempt.MayRemoveStage);
        release.SetResult();
        Assert.Equal(0, (await waiting).ExitCode);
        Assert.True(attempt.MayRemoveStage);
        attempt.ReleaseHandle();
    }

    [Fact]
    public void FeedbackEnglishAndChineseDoNotClaimInstalledVersionOrRollback()
    {
        Assert.Equal("The installer process has ended. Reopen Weave from the Start menu to confirm the current version.",
            L.Translate(new UpdateInstallerExit(0).FeedbackKey!, "en"));
        Assert.Equal("Installation did not report success; it may have been canceled or failed. Follow the installer prompts before trying again.",
            L.Translate(new UpdateInstallerExit(1).FeedbackKey!, "en"));
        Assert.Equal("The installer may still be running. Finish or close the open installer, then reopen Weave.",
            L.Translate(UpdateInstallerExit.UnconfirmedKey, "en"));
        foreach (var key in new[] { UpdateInstallerExit.ZeroKey, UpdateInstallerExit.NonzeroKey, UpdateInstallerExit.UnconfirmedKey,
            UpdateInstallerExit.RunningKey, UpdateInstallerExit.MaintenanceKey, UpdateInstallerExit.MaintenanceUnknownKey })
            Assert.Equal(key, L.Translate(key, "zh-CN"));
    }
}
