namespace Weave.Windows.Core;

internal readonly record struct ConnectionCapture(bool Tun, bool SystemProxy)
{
    // Stable UI indices: retain both old choices, add opt-in scopes.
    internal int Index => (Tun, SystemProxy) switch { (true, true) => 0, (false, true) => 1, (true, false) => 2, _ => 3 };
    internal static ConnectionCapture FromIndex(int index) => index switch
    {
        0 => new(true, true), 1 => new(false, true), 2 => new(true, false), 3 => new(false, false),
        _ => throw new ArgumentOutOfRangeException(nameof(index))
    };
    internal string ShortKey => Index switch { 0 => "TUN", 1 => "系统代理", 2 => "仅 TUN", _ => "本地代理" };
    internal string ScopeKey => Index switch {
        0 => "TUN + 系统代理", 1 => "系统代理", 2 => "仅 TUN", _ => "仅本地代理"
    };
    internal string ChoiceKey => Index switch
    {
        0 => "TUN 全设备接管", 1 => "系统代理 · 仅支持代理的应用",
        2 => "仅 TUN · 保留 Windows 代理设置", _ => "仅本地代理 · 应用手动配置"
    };
    internal string DetailKey => Index switch
    {
        0 => "TUN + 系统代理；浏览器仍可能受自身策略影响。",
        1 => "系统代理 · 仅支持代理的应用",
        2 => "仅 TUN；不修改 Windows 代理，浏览器可能仍使用其他代理。",
        _ => "仅本地代理；不修改 Windows 代理，不启用 TUN。需在应用内手动配置入口。"
    };
    internal string StartupKey => Tun ? "正在启动 TUN" : SystemProxy ? "正在启动系统代理" : "正在启动本地代理";
    internal string ConnectedKey => Index switch
    {
        0 => "已连接 · TUN + 系统代理", 1 => "已连接 · 系统代理", 2 => "已连接 · 仅 TUN", _ => "已连接 · 仅本地代理"
    };

    // Do not acquire, reconfigure, or overwrite an existing OS proxy when the
    // user did not select it. Recovery of *owned previous* settings is a
    // separate lifecycle action, not conditional on a new desired mode.
    internal void ApplySystemProxy(int port, Action<int> enable)
    {
        if (port is <= 0 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        if (SystemProxy) enable(port);
    }
}
