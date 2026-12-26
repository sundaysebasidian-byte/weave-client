namespace Weave.Windows.Core;

/// <summary>Update an ordered, reference-unique subset of the current snapshot in place.</summary>
internal static class OrderedFilter
{
    // Both lists start empty on a new snapshot. Between reads, visible contains a subset
    // of source in source order. Its first unprocessed item can only be the current view
    // or one later in source, so no probing, moves or resets are needed.
    internal static void Apply<TModel,TView>(IReadOnlyList<(TModel Model,TView View)> source,
        IList<object> visible, Func<TModel,bool> matches, Action<TView>? beforeRemove = null) where TView : class
    {
        int write = 0;
        for (int i = 0; i < source.Count; i++)
        {
            var (model, view) = source[i];
            bool present = write < visible.Count && ReferenceEquals(visible[write], view);
            if (matches(model))
            {
                if (!present) visible.Insert(write, view);
                write++;
            }
            else if (present)
            {
                beforeRemove?.Invoke(view);
                visible.RemoveAt(write);
            }
        }
    }

    // The caller owns one lazy cache per snapshot. Nonmatching, never-created rows
    // remain unmaterialized; previously-created rows keep their reference identity.
    internal static void ApplyLazy<TModel,TView>(IReadOnlyList<(TModel Model,Lazy<TView> View)> source,
        IList<object> visible, Func<TModel,bool> matches, Action<TView>? beforeRemove = null) where TView : class
    {
        int write = 0;
        for (int i = 0; i < source.Count; i++)
        {
            var (model, lazy) = source[i];
            bool present = write < visible.Count && lazy.IsValueCreated &&
                ReferenceEquals(visible[write], lazy.Value);
            if (matches(model))
            {
                if (!present) visible.Insert(write, lazy.Value);
                write++;
            }
            else if (present)
            {
                beforeRemove?.Invoke(lazy.Value);
                visible.RemoveAt(write);
            }
        }
    }
}
