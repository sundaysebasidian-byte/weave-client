using System.Collections.ObjectModel;
using System.Collections.Specialized;
using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class OrderedFilterTests
{
    // The rows deliberately compare equal by value: only reference identity identifies a view.
    private sealed record Row(string Title);

    [Fact]
    public void AllSixRowTransitionsPreserveIdentityOrderAndChangeOnlyTheDifference()
    {
        var source = Enumerable.Range(0, 6).Select(i => (Model: 1 << i, View: new Row("same"))).ToArray();
        for (int before = 0; before < 64; before++)
        for (int after = 0; after < 64; after++)
        {
            var visible = new ObservableCollection<object>(source.Where(x => (before & x.Model) != 0).Select(x => x.View));
            var removed = new List<Row>();
            int additions = 0, removals = 0;
            visible.CollectionChanged += (_, e) =>
            {
                if (e.Action == NotifyCollectionChangedAction.Add) additions++;
                else if (e.Action == NotifyCollectionChangedAction.Remove) removals++;
                else Assert.Fail("Filter must not reset, move, or replace unchanged rows");
            };
            OrderedFilter.Apply(source, visible, model => (after & model) != 0, removed.Add);
            var kept = source.Where(x => (after & x.Model) != 0).Select(x => x.View).ToArray();
            Assert.Equal(kept.Length, visible.Count);
            for (int i = 0; i < kept.Length; i++) Assert.Same(kept[i], visible[i]);
            var leaving = source.Where(x => (before & ~after & x.Model) != 0).Select(x => x.View).ToArray();
            Assert.Equal(leaving.Length, removals);
            Assert.Equal(leaving.Length, removed.Count);
            for (int i = 0; i < leaving.Length; i++) Assert.Same(leaving[i], removed[i]);
            Assert.Equal(source.Count(x => (after & ~before & x.Model) != 0), additions);
        }
    }
}
