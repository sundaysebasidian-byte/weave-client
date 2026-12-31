namespace Weave.Windows.Core;

public sealed record WindowsSessionEvent(DateTimeOffset At, string MessageKey);

/// <summary>Session lifecycle events only. Never accepts target names, source URLs, path or arbitrary core log text.</summary>
public sealed class SessionEventJournal
{
    private static readonly HashSet<string> Allowed = new(StringComparer.Ordinal)
    {
        "正在启动 TUN", "正在启动系统代理", "正在核验网络", "内核运行中 · 网络待确认", "直连 · 不经过代理节点",
        "已连接 · TUN + 系统代理", "已连接 · 系统代理", "正在启动本地代理", "已连接 · 仅 TUN", "已连接 · 仅本地代理", "启动失败", "核心已停止", "核心已停止；系统代理恢复失败，请在 Windows 设置中检查",
        "核心停止尚未确认，请检查服务状态", "未连接", "网络已变化，等待重新确认", "网络连通性已确认",
    };
    private readonly Queue<WindowsSessionEvent> _rows = new(64);
    private readonly object _gate = new();
    private string? _last;
    public event EventHandler? Changed;
    public void Record(string messageKey)
    {
        if (!Allowed.Contains(messageKey)) return;
        lock (_gate)
        {
            if (_last == messageKey) return;
            if (_rows.Count == 64) _rows.Dequeue();
            _rows.Enqueue(new(DateTimeOffset.UtcNow, messageKey));
            _last = messageKey;
        }
        NotifyChanged();
    }
    public IReadOnlyList<WindowsSessionEvent> Latest()
    {
        lock (_gate) return _rows.Reverse().ToArray();
    }
    public void Clear()
    {
        bool changed;
        lock (_gate)
        {
            changed = _rows.Count != 0;
            _rows.Clear();
            _last = null;
        }
        if (changed) NotifyChanged();
    }

    // A view notification never owns or changes the journal. Notify outside
    // the journal lock, and isolate each observer so it cannot break lifecycle.
    private void NotifyChanged()
    {
        var observers = Changed;
        if (observers is null) return;
        foreach (EventHandler observer in observers.GetInvocationList())
        {
            try { observer(this, EventArgs.Empty); }
            catch (Exception error) { System.Diagnostics.Debug.WriteLine("Session event observer failed: " + error.GetType().Name); }
        }
    }
}
