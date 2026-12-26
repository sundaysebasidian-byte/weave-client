namespace Weave.Windows.Core.Tests;

public sealed class ProfileEditPhasesTests
{
    private static Exception Fault(string kind) => kind switch
    {
        "network-shaped" => new HttpRequestException("synthetic private marker"),
        "timeout-shaped" => new TaskCanceledException("synthetic private marker"),
        "invalid" => new InvalidDataException("synthetic private marker"),
        "disk" => new IOException("synthetic private marker"),
        _ => throw new ArgumentOutOfRangeException(nameof(kind))
    };

    [Theory]
    [InlineData(false, "network-shaped")]
    [InlineData(false, "timeout-shaped")]
    [InlineData(false, "invalid")]
    [InlineData(false, "disk")]
    [InlineData(true, "network-shaped")]
    [InlineData(true, "timeout-shaped")]
    [InlineData(true, "invalid")]
    [InlineData(true, "disk")]
    public async Task ActualConsumerPhaseWrapperTranslatesExpectedLocalFaultWithoutRemoteException(bool persistence, string kind)
    {
        var phase = persistence ? ProfileEditPhase.Persistence : ProfileEditPhase.Review;
        var fault = Fault(kind);
        var error = await Assert.ThrowsAsync<ProfileEditPhaseFailure>(() =>
            ProfileEditPhases.RunAsync<int>(phase, () => throw fault, default));
        Assert.Equal(phase, error.Phase);
        Assert.Null(error.InnerException);
        Assert.DoesNotContain("synthetic private marker", error.Message);
        // Global language may be switched by unrelated parallel text tests.
        var messages = persistence
            ? new[] { "无法确认本地订阅保存阶段完成。请重新打开 Weave 核对后再继续，不要直接重试。",
                "Could not confirm that the local subscription save completed. Reopen Weave and verify it before continuing; do not retry blindly." }
            : new[] { "订阅更新预览未能完成，尚未开始保存。",
                "The subscription update review could not be completed. Saving has not started." };
        Assert.Contains(error.Message, messages);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task CallerCancellationDuringActualConsumerPhasePropagatesAsCancellation(bool persistence)
    {
        var phase = persistence ? ProfileEditPhase.Persistence : ProfileEditPhase.Review;
        using var caller = new CancellationTokenSource();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            ProfileEditPhases.RunAsync<int>(phase, () =>
            {
                caller.Cancel();
                caller.Token.ThrowIfCancellationRequested();
                return Task.FromResult(1);
            }, caller.Token));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task PrecancelledPhaseNeverStarts(bool persistence)
    {
        var phase = persistence ? ProfileEditPhase.Persistence : ProfileEditPhase.Review;
        using var caller = new CancellationTokenSource();
        caller.Cancel();
        int calls = 0;
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            ProfileEditPhases.RunAsync(phase, () =>
            {
                calls++;
                return Task.FromResult(1);
            }, caller.Token));
        Assert.Equal(0, calls);
    }

    [Fact]
    public async Task AcknowledgedPersistenceResultPropagatesDespiteLaterCancellation()
    {
        var publication = new ArchiveLibraryPublication();
        using var caller = new CancellationTokenSource();
        var durable = new List<int>();
        var visible = new List<int>();
        var outcome = await ProfileEditPhases.RunAsync(ProfileEditPhase.Persistence,
            () => publication.CommitAndPublishAsync(() =>
            {
                durable.Add(1);
                caller.Cancel();
                return Task.FromResult<IReadOnlyList<int>>(new[] { 1 });
            }, visible.Add), caller.Token);
        Assert.True(caller.IsCancellationRequested);
        Assert.Equal(new ArchiveImportOutcome(1, ArchivePresentation.Published), outcome);
        Assert.Single(durable);
        Assert.Single(visible);
        Assert.True(publication.IsUsable);
    }

    [Fact]
    public async Task UnexpectedProgrammerFaultIsNotReclassifiedAsPhaseOrRemote()
    {
        var fault = new ArgumentException("synthetic unexpected error");
        var error = await Assert.ThrowsAsync<ArgumentException>(() =>
            ProfileEditPhases.RunAsync<int>(ProfileEditPhase.Review, () => throw fault, default));
        Assert.Same(fault, error);
    }
}
