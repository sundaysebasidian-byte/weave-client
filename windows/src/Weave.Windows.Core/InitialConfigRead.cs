namespace Weave.Windows.Core;

// A completed attempt is not a successful read. No writer or connection may assume
// that a failed/pending initial read means an empty routing table.
internal sealed class InitialConfigRead
{
    private readonly SemaphoreSlim _gate = new(1, 1);
    private int _ready;
    internal bool IsReady => Volatile.Read(ref _ready) == 1;

    internal async Task EnsureLoadedAsync(Func<Task> readAndPublish, CancellationToken token = default)
    {
        await _gate.WaitAsync(token);
        try
        {
            if (IsReady) return;
            await readAndPublish();
            Volatile.Write(ref _ready, 1);
        }
        finally { _gate.Release(); }
    }

    internal void RequireReady()
    {
        if (!IsReady) throw new InvalidOperationException(L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。"));
    }
}
