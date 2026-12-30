using System.Collections.ObjectModel;

namespace Weave.Windows.Core;

// Called on the UI context. A route is visible to the page and to a subsequent
// Connect only after its private store accepted the corresponding snapshot.
internal sealed class DurableRouteEdits(ObservableCollection<WindowsAppRoute> routes,
    Func<IReadOnlyList<WindowsAppRoute>, Task> persist, Action? requireReady = null)
{
    private readonly SemaphoreSlim _gate = new(1, 1);

    public Task<bool> SetAsync(WindowsAppRoute rule) => ChangeAsync(rule.ProcessName, rule);
    public Task<bool> RemoveAsync(string processName) => ChangeAsync(processName, null);
    internal Task<bool> RemoveExactAsync(WindowsAppRoute expected) => ChangeAsync(expected.ProcessName, null, expected);

    // A reviewed edit must resolve against the exact committed row and target
    // after admission to the durable writer, not against an earlier view.
    internal Task<bool> ReplaceExactAsync(WindowsAppRoute expected,
        Func<IReadOnlyList<WindowsAppRoute>, WindowsAppRoute?> prepare) =>
        ChangeAsync(expected.ProcessName, null, expected, prepare);

    private async Task<bool> ChangeAsync(string name, WindowsAppRoute? replacement, WindowsAppRoute? expected = null,
        Func<IReadOnlyList<WindowsAppRoute>, WindowsAppRoute?>? prepare = null)
    {
        requireReady?.Invoke(); // reject now; never queue an action based on a failed or partial initial read
        await _gate.WaitAsync();
        try
        {
            var next = routes.ToList();
            // A filtered UI may have been replaced while this request awaited
            // the durable gate. Exact deletion never falls back to name matching.
            int index;
            if (expected is not null)
            {
                index = next.FindIndex(row => ReferenceEquals(row, expected));
                if (index < 0 || next.Count(row => ReferenceEquals(row, expected)) != 1) return false;
            }
            else index = next.FindIndex(r => string.Equals(r.ProcessName, name, StringComparison.OrdinalIgnoreCase));
            if (prepare is not null)
            {
                // Distinct same-name legacy records are ambiguous edits even if
                // the selected object still exists. Recheck readiness and the
                // exact selected subscription/node inside the acquired gate.
                if (expected is null || next.Count(row => string.Equals(row.ProcessName, expected.ProcessName,
                    StringComparison.OrdinalIgnoreCase)) != 1) return false;
                requireReady?.Invoke();
                replacement = prepare(next);
                if (replacement is null || !string.Equals(replacement.ProcessName, expected.ProcessName,
                    StringComparison.Ordinal)) return false;
            }
            if (index < 0 && replacement is null) return false;
            if (replacement is null) next.RemoveAt(index);
            else if (index >= 0) next[index] = replacement;
            else next.Add(replacement);

            // Do not suppress an earlier failed save in favor of a later mutation.
            // Each queued request starts from the last actually published list.
            await persist(next);

            if (replacement is null) routes.RemoveAt(index);
            else if (index >= 0) routes[index] = replacement;
            else routes.Add(replacement);
            return true;
        }
        finally { _gate.Release(); }
    }

    public async Task DrainAsync()
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        _gate.Release();
    }
}
