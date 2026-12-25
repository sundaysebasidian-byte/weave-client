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

    private async Task<bool> ChangeAsync(string name, WindowsAppRoute? replacement)
    {
        requireReady?.Invoke(); // reject now; never queue an action based on a failed or partial initial read
        await _gate.WaitAsync();
        try
        {
            var next = routes.ToList();
            var index = next.FindIndex(r => string.Equals(r.ProcessName, name, StringComparison.OrdinalIgnoreCase));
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
