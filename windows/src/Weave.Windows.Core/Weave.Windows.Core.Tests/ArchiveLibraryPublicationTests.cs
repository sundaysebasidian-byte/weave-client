using System.Collections.ObjectModel;
using System.Collections.Specialized;

namespace Weave.Windows.Core.Tests;

public sealed class ArchiveLibraryPublicationTests
{
    [Fact]
    public async Task SuccessfulPublicationReturnsDurableCountAndAllowsNextOperation()
    {
        var publication = new ArchiveLibraryPublication();
        var view = new ObservableCollection<int> { 0 };
        var outcome = await publication.CommitAndPublishAsync(() => Task.FromResult<IReadOnlyList<int>>(new[] { 1, 2 }), view.Add);
        Assert.Equal(new ArchiveImportOutcome(2, ArchivePresentation.Published), outcome);
        Assert.Equal(new[] { 0, 1, 2 }, view);
        publication.RequireUsable();
        var duplicate = await publication.CommitAndPublishAsync(() => Task.FromResult<IReadOnlyList<int>>(Array.Empty<int>()),
            _ => throw new InvalidOperationException("nothing to publish"));
        Assert.Equal(new ArchiveImportOutcome(0, ArchivePresentation.Published), duplicate);
    }

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    public async Task ObserverFailureAfterDurableCommitCannotHideCountOrAllowStaleMutations(int failAt)
    {
        var publication = new ArchiveLibraryPublication();
        var durable = new List<int> { 0 };
        var view = new ObservableCollection<int> { 0 };
        var notices = 0;
        view.CollectionChanged += (_, change) =>
        {
            if (change.Action == NotifyCollectionChangedAction.Add && ++notices == failAt)
                throw new InvalidOperationException("injected observer");
        };
        var result = await publication.CommitAndPublishAsync(() =>
        {
            durable.AddRange(new[] { 1, 2 });
            return Task.FromResult<IReadOnlyList<int>>(new[] { 1, 2 });
        }, view.Add);
        Assert.Equal(new ArchiveImportOutcome(2, ArchivePresentation.LibraryReopenRequired), result);
        Assert.Equal(new[] { 0, 1, 2 }, durable);
        Assert.Equal(1 + failAt, view.Count);
        Assert.True(publication.RequiresReopen);
        Assert.False(publication.IsUsable);
        Assert.Throws<InvalidOperationException>(() => publication.RequireUsable());
        var called = false;
        await Assert.ThrowsAsync<InvalidOperationException>(() => publication.CommitAndPublishAsync(() =>
        {
            called = true;
            return Task.FromResult<IReadOnlyList<int>>(Array.Empty<int>());
        }, view.Add));
        Assert.False(called);
        Assert.Equal(result, result.RefreshDetails(() => throw new Exception("must not refresh incomplete library")));
        Assert.True(new ArchiveLibraryPublication().IsUsable); // new app reads the durable library normally
    }

    [Fact]
    public async Task PrecommitCancellationAndIoFailureRemainErrorsWithoutLatchingView()
    {
        var publication = new ArchiveLibraryPublication();
        var view = new List<int> { 0 };
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => publication.CommitAndPublishAsync(
            () => Task.FromCanceled<IReadOnlyList<int>>(new CancellationToken(true)), view.Add));
        publication.RequireUsable();
        await Assert.ThrowsAsync<IOException>(() => publication.CommitAndPublishAsync(
            () => Task.FromException<IReadOnlyList<int>>(new IOException("injected locked vault")), view.Add));
        publication.RequireUsable();
        Assert.Single(view);
        var retry = await publication.CommitAndPublishAsync(() => Task.FromResult<IReadOnlyList<int>>(new[] { 1 }), view.Add);
        Assert.Equal(new ArchiveImportOutcome(1, ArchivePresentation.Published), retry);
    }

    [Fact]
    public async Task InFlightCommitBlocksSelectorUseAndAnotherCommitUntilPublicationFinishes()
    {
        var publication = new ArchiveLibraryPublication();
        var gate = new TaskCompletionSource<IReadOnlyList<int>>(TaskCreationOptions.RunContinuationsAsynchronously);
        var view = new List<int>();
        var first = publication.CommitAndPublishAsync(() => gate.Task, item =>
        {
            Assert.False(publication.IsUsable);
            view.Add(item);
        });
        Assert.False(publication.IsUsable);
        Assert.False(publication.RequiresReopen);
        Assert.Throws<InvalidOperationException>(() => publication.RequireUsable());
        var secondCalled = false;
        await Assert.ThrowsAsync<InvalidOperationException>(() => publication.CommitAndPublishAsync(() =>
        {
            secondCalled = true;
            return Task.FromResult<IReadOnlyList<int>>(Array.Empty<int>());
        }, view.Add));
        Assert.False(secondCalled);
        gate.SetResult(new[] { 1, 2 });
        Assert.Equal(new ArchiveImportOutcome(2, ArchivePresentation.Published), await first);
        Assert.Equal(new[] { 1, 2 }, view);
        publication.RequireUsable();
    }

    [Fact]
    public async Task CancellationAfterAcknowledgedCommitDoesNotSuppressPublication()
    {
        var publication = new ArchiveLibraryPublication();
        using var cancellation = new CancellationTokenSource();
        var view = new List<int>();
        var result = await publication.CommitAndPublishAsync(() =>
        {
            cancellation.Cancel();
            return Task.FromResult<IReadOnlyList<int>>(new[] { 1, 2 });
        }, view.Add);
        Assert.True(cancellation.IsCancellationRequested);
        Assert.Equal(new ArchiveImportOutcome(2, ArchivePresentation.Published), result);
        Assert.Equal(new[] { 1, 2 }, view);
    }

    [Theory]
    [InlineData("http")]
    [InlineData("invalid")]
    [InlineData("timeout")]
    public async Task SingleReviewedReplacementObserverFailureHoldsAcknowledgedCommit(string kind)
    {
        var publication = new ArchiveLibraryPublication();
        var durable = new List<int> { 10, 20 };
        var view = new ObservableCollection<int> { 10, 20 };
        Exception error = kind switch {
            "http" => new HttpRequestException("injected observer"),
            "invalid" => new InvalidDataException("injected observer"),
            _ => new TaskCanceledException("injected observer")
        };
        int commits = 0;
        view.CollectionChanged += (_, args) =>
        {
            if (args.Action == NotifyCollectionChangedAction.Replace) throw error;
        };
        var result = await publication.CommitAndPublishAsync(() =>
        {
            durable[0] = 11;
            commits++;
            return Task.FromResult<IReadOnlyList<int>>(new[] { 11 });
        }, replacement => view[0] = replacement);
        Assert.Equal(new ArchiveImportOutcome(1, ArchivePresentation.LibraryReopenRequired), result);
        Assert.Equal(1, commits);
        Assert.Equal(new[] { 11, 20 }, durable);
        Assert.True(publication.RequiresReopen);
        Assert.False(publication.IsUsable);
        Assert.Throws<InvalidOperationException>(() => publication.RequireUsable());
    }

    [Fact]
    public async Task AuxiliaryRefreshFaultPreservesCommittedCountAndModelUsability()
    {
        var publication = new ArchiveLibraryPublication();
        var view = new List<int>();
        var result = await publication.CommitAndPublishAsync(() => Task.FromResult<IReadOnlyList<int>>(new[] { 1, 2 }), view.Add);
        var details = result.RefreshDetails(() => throw new InvalidOperationException("injected display-only refresh"));
        Assert.Equal(new ArchiveImportOutcome(2, ArchivePresentation.DetailsRefreshFailed), details);
        Assert.Equal(new[] { 1, 2 }, view);
        publication.RequireUsable();
        Assert.Equal(result, result.RefreshDetails(() => { }));
    }
}
