namespace Weave.Windows.Core.Tests;

public sealed class SharePublicationTests
{
    [Fact]
    public async Task ASecondDialogCannotStartAndDecliningLeavesThePriorShare()
    {
        var fence = new SharePublication<Fake>();
        var old = new Fake();
        await Publish(fence, old);
        var pending = fence.TryBegin()!;
        Assert.Null(fence.TryBegin());
        // Cancel/Secondary before admission never calls StageAsync or ClearAsync.
        fence.Invalidate();
        fence.Finish(pending);
        Assert.Same(old, fence.Active);
        Assert.Equal(0, old.Disposals);
        await Stop(fence);
        Assert.Equal(1, old.Disposals);
    }

    [Fact]
    public async Task StopDuringConstructionDisposesTheLateResultAndNeverPublishes()
    {
        var fence = new SharePublication<Fake>();
        var created = Signal<Fake>();
        var fresh = new Fake();
        var staged = Run(fence, () => created.Task, _ => throw new InvalidOperationException("rendered stale server"),
            (_, _) => throw new InvalidOperationException("resurrected share"));
        await Stop(fence);
        Assert.Null(fence.Active);
        Assert.Equal(0, fresh.Disposals);
        created.SetResult(fresh);
        await staged;
        Assert.Null(fence.Active);
        Assert.Equal(1, fresh.Disposals);
    }

    [Fact]
    public async Task StopDuringRenderReleasesImmediatelyAndCannotClearTheNextShare()
    {
        var fence = new SharePublication<Fake>();
        var bitmap = Signal<string>();
        var fresh = new Fake();
        var staged = Run(fence, () => Task.FromResult(fresh), _ => bitmap.Task,
            (_, _) => throw new InvalidOperationException("stale QR"));
        await Stop(fence);
        await staged.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.False(bitmap.Task.IsCompleted);
        Assert.Equal(1, fresh.Disposals);
        var next = new Fake();
        await Publish(fence, next);
        bitmap.SetException(new InvalidOperationException("obsolete renderer failed"));
        await fence.ClearIfActiveAsync(fresh, () => throw new InvalidOperationException("stale observer"));
        Assert.Same(next, fence.Active);
        Assert.Equal(0, next.Disposals);
        await Stop(fence);
        Assert.Equal(1, next.Disposals);
    }

    [Fact]
    public async Task StopWhileOldOwnerDisposesPreventsTheNextFactoryAndDisposesOnce()
    {
        var fence = new SharePublication<Fake>();
        var releaseOld = Signal<bool>();
        var old = new Fake(releaseOld.Task);
        await Publish(fence, old);
        var factories = 0;
        var staged = Run(fence, () =>
        {
            factories++;
            return Task.FromResult(new Fake());
        }, _ => Task.FromResult("QR"), (_, _) => throw new InvalidOperationException("published after Stop"));
        Assert.Equal(1, old.Disposals);
        await Stop(fence);
        releaseOld.SetResult(true);
        await staged;
        Assert.Equal(0, factories);
        Assert.Equal(1, old.Disposals);
        Assert.Null(fence.Active);
    }

    [Fact]
    public async Task SelectionChurnAndCloseDrainCannotResurrectPendingSharing()
    {
        var fence = new SharePublication<Fake>();
        var created = Signal<Fake>();
        var fresh = new Fake();
        var choseOriginal = true;
        var staged = Run(fence, () => created.Task, _ => Task.FromResult("QR"),
            (_, _) => throw new InvalidOperationException("outdated share"), () => choseOriginal);
        choseOriginal = false;
        fence.Invalidate();
        choseOriginal = true; // A → B → A must not reinstate consent.
        var drain = fence.InFlight;
        await Stop(fence);
        Assert.False(drain.IsCompleted);
        created.SetResult(fresh);
        await drain.WaitAsync(TimeSpan.FromSeconds(5));
        await staged;
        Assert.Null(fence.Active);
        Assert.Equal(1, fresh.Disposals);
    }

    [Fact]
    public async Task RenderAndPublicationFailuresLeaveNoOrphan()
    {
        var fence = new SharePublication<Fake>();
        var failedRender = new Fake();
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            Run(fence, () => Task.FromResult(failedRender), _ => Task.FromException<string>(new InvalidOperationException("render")),
                (_, _) => throw new Exception("unexpected")));
        Assert.Equal(1, failedRender.Disposals);
        var failedPublish = new Fake();
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            Run(fence, () => Task.FromResult(failedPublish), _ => Task.FromResult("QR"),
                (_, _) => throw new InvalidOperationException("publish")));
        Assert.Equal(1, failedPublish.Disposals);
        Assert.Null(fence.Active);
    }

    [Fact]
    public async Task ServerThatCompletedDuringRenderingIsDisposedWithoutPostingItsLink()
    {
        var fence = new SharePublication<Fake>();
        var mark = Signal<string>();
        var fresh = new Fake();
        var live = true;
        var staged = Run(fence, () => Task.FromResult(fresh), _ => mark.Task,
            (_, _) => throw new InvalidOperationException("expired QR"), alive: _ => live);
        live = false;
        mark.SetResult("late");
        await staged;
        Assert.Equal(1, fresh.Disposals);
        Assert.Null(fence.Active);
    }

    [Fact]
    public Task CloseWaitsForDetachedManualStop() => AssertCloseWaitsForDetachedRetirement(observed: false);

    [Fact]
    public Task CloseWaitsForDetachedObserver() => AssertCloseWaitsForDetachedRetirement(observed: true);

    private static async Task AssertCloseWaitsForDetachedRetirement(bool observed)
    {
        var fence = new SharePublication<Fake>();
        var release = Signal<bool>();
        var owner = new Fake(release.Task);
        var cleared = 0;
        await Publish(fence, owner);
        var retiring = observed ? fence.ClearIfActiveAsync(owner, () => cleared++) : Stop(fence, () => cleared++);
        Assert.Null(fence.Active);
        Assert.Equal(1, cleared);
        Assert.Equal(1, owner.Disposals);
        Assert.False(retiring.IsCompleted);

        var closing = Close(fence);
        var returnedBeforeDisposal = closing.IsCompleted;
        release.SetResult(true);
        await Task.WhenAll(retiring, closing).WaitAsync(TimeSpan.FromSeconds(5));

        Assert.False(returnedBeforeDisposal, "close completed before detached disposal settled");
        Assert.True(owner.Released);
        Assert.Equal(1, owner.Disposals);
        Assert.Equal(1, cleared);
    }

    [Fact]
    public async Task CloseReenteredByClearJoinsRetirementBeforeDisposeStarts()
    {
        var fence = new SharePublication<Fake>();
        var release = Signal<bool>();
        var owner = new Fake(release.Task);
        await Publish(fence, owner);
        Task? closing = null;
        bool returnedBeforeDisposeStarts = true;
        var retiring = Stop(fence, () =>
        {
            Assert.Null(fence.Active);
            Assert.Equal(0, owner.Disposals);
            closing = Close(fence);
            returnedBeforeDisposeStarts = closing.IsCompleted;
        });

        release.SetResult(true);
        await Task.WhenAll(retiring, closing!).WaitAsync(TimeSpan.FromSeconds(5));
        Assert.False(returnedBeforeDisposeStarts);
        Assert.True(owner.Released);
        Assert.Equal(1, owner.Disposals);
    }

    [Fact]
    public async Task CloseJoinsMultipleDetachedOwnersAndLateConstruction()
    {
        var fence = new SharePublication<Fake>();
        var releaseStop = Signal<bool>();
        var releaseObserver = Signal<bool>();
        var first = new Fake(releaseStop.Task);
        var second = new Fake(releaseObserver.Task);
        var late = new Fake();
        var factory = Signal<Fake>();
        await Publish(fence, first);
        var stop = Stop(fence);
        await Publish(fence, second);
        var observing = fence.ClearIfActiveAsync(second, () => { });
        var staged = Run(fence, () => factory.Task, _ => throw new InvalidOperationException("rendered after close"),
            (_, _) => throw new InvalidOperationException("published after close"));

        var closing = Close(fence);
        var returnedBeforeFactory = closing.IsCompleted;
        factory.SetResult(late);
        await staged.WaitAsync(TimeSpan.FromSeconds(5));
        var returnedBeforeEitherDisposal = closing.IsCompleted;
        var newAdmission = fence.TryBegin();
        if (newAdmission is not null) fence.Finish(newAdmission);
        releaseObserver.SetResult(true);
        await observing.WaitAsync(TimeSpan.FromSeconds(5));
        var returnedBeforeFinalDisposal = closing.IsCompleted;
        releaseStop.SetResult(true);
        await Task.WhenAll(stop, closing).WaitAsync(TimeSpan.FromSeconds(5));

        Assert.False(returnedBeforeFactory);
        Assert.False(returnedBeforeEitherDisposal);
        Assert.False(returnedBeforeFinalDisposal);
        Assert.Null(newAdmission);
        Assert.Null(fence.Active);
        Assert.Equal(1, first.Disposals);
        Assert.Equal(1, second.Disposals);
        Assert.Equal(1, late.Disposals);
        Assert.True(first.Released);
        Assert.True(second.Released);
        Assert.True(late.Released);
    }

    [Fact]
    public async Task CloseWaitsForDetachedFaultAndOnlyItsOwnerObservesTheError()
    {
        var fence = new SharePublication<Fake>();
        var release = Signal<bool>();
        var owner = new Fake(release.Task);
        var error = new InvalidOperationException("fake disposal fault");
        await Publish(fence, owner);
        var retiring = fence.ClearIfActiveAsync(owner, () => { });
        var closing = Close(fence);
        var returnedBeforeFault = closing.IsCompleted;
        release.SetException(error);
        var observed = await Assert.ThrowsAsync<InvalidOperationException>(() => retiring);
        await closing.WaitAsync(TimeSpan.FromSeconds(5));

        Assert.False(returnedBeforeFault);
        Assert.Same(error, observed);
        Assert.Equal(1, owner.Disposals);
        Assert.Null(fence.Active);
    }

    [Fact]
    public async Task CloseDetachesItsOwnActiveOwnerWithoutWaitingForAnOuterTask()
    {
        var fence = new SharePublication<Fake>();
        var releaseOld = Signal<bool>();
        var releaseActive = Signal<bool>();
        var old = new Fake(releaseOld.Task);
        var active = new Fake(releaseActive.Task);
        await Publish(fence, old);
        var retiring = Stop(fence);
        await Publish(fence, active);
        var cleared = 0;
        var closing = Close(fence, () => cleared++);
        Assert.Null(fence.Active);
        Assert.Equal(1, active.Disposals);
        Assert.Equal(1, cleared);
        Assert.False(closing.IsCompleted);
        releaseOld.SetResult(true);
        await retiring.WaitAsync(TimeSpan.FromSeconds(5));
        var returnedBeforeActiveReleased = closing.IsCompleted;
        releaseActive.SetResult(true);
        await closing.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.False(returnedBeforeActiveReleased);
        Assert.True(old.Released);
        Assert.True(active.Released);
        Assert.Equal(1, old.Disposals);
        Assert.Equal(1, active.Disposals);
    }

    private static Task Close(SharePublication<Fake> fence, Action? clear = null) =>
        fence.CloseAsync(clear ?? (() => { }));

    private static TaskCompletionSource<T> Signal<T>() => new(TaskCreationOptions.RunContinuationsAsynchronously);

    private static async Task Run(SharePublication<Fake> fence, Func<Task<Fake>> create, Func<Fake, Task<string>> render,
        Action<Fake, string> publish, Func<bool>? eligible = null, Func<Fake, bool>? alive = null)
    {
        var intent = fence.TryBegin()!;
        try { await fence.StageAsync(intent, eligible ?? (() => true), create, render, alive ?? (_ => true), () => { }, publish); }
        finally { fence.Finish(intent); }
    }

    private static Task Publish(SharePublication<Fake> fence, Fake item) =>
        Run(fence, () => Task.FromResult(item), _ => Task.FromResult("QR"), (owner, qr) =>
        {
            Assert.Same(owner, fence.Active);
            Assert.Equal("QR", qr);
        });

    private static Task Stop(SharePublication<Fake> fence, Action? clear = null)
    {
        fence.Invalidate();
        return fence.ClearAsync(clear ?? (() => { }));
    }

    private sealed class Fake(Task? block = null) : IAsyncDisposable
    {
        internal int Disposals { get; private set; }
        internal bool Released { get; private set; }
        public async ValueTask DisposeAsync()
        {
            Disposals++;
            if (block is not null) await block;
            Released = true;
        }
    }
}
