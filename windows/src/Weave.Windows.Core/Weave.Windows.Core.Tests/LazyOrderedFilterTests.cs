using System.Collections.ObjectModel;
using System.Collections.Specialized;

namespace Weave.Windows.Core.Tests;

public sealed class LazyOrderedFilterTests
{
    // Equal-by-value rows still have unique reference identity.
    private sealed record Row(string Title);

    [Fact]
    public void AllSixRowTransitionsMaterializeOnlyMatchedViewsAndPreserveReferenceOrder()
    {
        for (int before = 0; before < 64; before++)
        for (int after = 0; after < 64; after++)
        {
            var calls = new int[6];
            var source = Enumerable.Range(0, 6).Select(i =>
                (Model: 1 << i, View: new Lazy<Row>(() => { calls[i]++; return new("same"); }, false))).ToArray();
            var visible = new ObservableCollection<object>();
            OrderedFilter.ApplyLazy(source, visible, model => (before & model) != 0);
            var previous = visible.Cast<Row>().ToArray();
            var removed = new List<Row>();
            int additions = 0, removals = 0;
            visible.CollectionChanged += (_, e) =>
            {
                if (e.Action == NotifyCollectionChangedAction.Add) additions++;
                else if (e.Action == NotifyCollectionChangedAction.Remove) removals++;
                else Assert.Fail("Filter must not reset, move or replace unchanged rows");
            };
            OrderedFilter.ApplyLazy(source, visible, model => (after & model) != 0, removed.Add);
            var expected = source.Where(x => (after & x.Model) != 0).ToArray();
            Assert.Equal(expected.Length, visible.Count);
            for (int i = 0; i < expected.Length; i++) Assert.Same(expected[i].View.Value, visible[i]);
            var leaving = source.Where(x => (before & ~after & x.Model) != 0).ToArray();
            Assert.Equal(leaving.Length, removals);
            Assert.Equal(leaving.Length, removed.Count);
            for (int i = 0; i < leaving.Length; i++) Assert.Same(leaving[i].View.Value, removed[i]);
            Assert.Equal(source.Count(x => (after & ~before & x.Model) != 0), additions);
            foreach (var view in previous.Where(v => !removed.Any(r => ReferenceEquals(v, r))))
                Assert.Contains(visible, item => ReferenceEquals(item, view));
            for (int i = 0; i < calls.Length; i++)
                Assert.Equal(((before | after) & (1 << i)) != 0 ? 1 : 0, calls[i]);
        }
    }

    [Fact]
    public void HiddenRowsAreNeverBuiltUntilRevealedAndRevealAgainReusesTheSameViews()
    {
        int calls = 0;
        var source = Enumerable.Range(0, 100).Select(i =>
            (Model: i, View: new Lazy<Row>(() => { calls++; return new(i.ToString()); }, false))).ToArray();
        var visible = new List<object>();
        OrderedFilter.ApplyLazy(source, visible, model => model < 10);
        Assert.Equal(10, calls);
        var selected = visible[5];
        OrderedFilter.ApplyLazy(source, visible, _ => true);
        Assert.Equal(100, calls);
        OrderedFilter.ApplyLazy(source, visible, _ => false);
        Assert.Empty(visible);
        OrderedFilter.ApplyLazy(source, visible, model => model < 10);
        Assert.Equal(100, calls);
        Assert.Same(selected, visible[5]);
    }

    [Fact]
    public void ConnectionOrderingDoesNotMaterializeHiddenViews()
    {
        int calls = 0;
        var source = Enumerable.Range(0, 100).Select(i =>
            (Model: new LiveConnection(new Guid(i + 1, 0, 0, new byte[8]), "fixture", "TCP", "", i, 0, 3),
             View: new Lazy<Row>(() => { calls++; return new(i.ToString()); }, false))).ToArray();
        var ordered = LiveConnectionOrdering.Order(source, LiveConnectionOrder.Download);
        Assert.Equal(0, calls);
        var visible = new List<object>();
        OrderedFilter.ApplyLazy(ordered, visible, model => model.Download < 10);
        Assert.Equal(10, calls);
        Assert.Equal(Enumerable.Range(0, 10).Reverse().Select(i => i.ToString()),
            visible.Cast<Row>().Select(row => row.Title));
    }

    [Fact]
    public void AHiddenFaultingFactoryIsNotInvokedAndARequestedErrorIsObservable()
    {
        var safe = new Lazy<Row>(() => new("safe"), false);
        int failures = 0;
        var fault = new Lazy<Row>(() => { failures++; throw new InvalidOperationException("fixture"); }, false);
        var source = new[] { (Model: 0, View: safe), (Model: 1, View: fault) };
        var visible = new List<object>();
        OrderedFilter.ApplyLazy(source, visible, model => model == 0);
        Assert.Equal(0, failures);
        Assert.Same(safe.Value, Assert.Single(visible));
        Assert.Throws<InvalidOperationException>(() => OrderedFilter.ApplyLazy(source, visible, _ => true));
        Assert.Equal(1, failures);
    }
}
