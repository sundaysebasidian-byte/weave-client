namespace Weave.Windows.Core;

internal static class ConnectionAttemptText
{
    internal static string Format(ConnectionAttemptSnapshot s)
    {
        var fields = new List<string>
        {
            L.T("最近一次连接（仅本机、无访问目标）"),
            s.Updated.ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss"),
            L.T(s.Mode switch { RoutingMode.Global => "全局模式", RoutingMode.Direct => "直连模式", _ => "规则模式" }) + " · " +
                L.T(new ConnectionCapture(s.Tun, s.SystemProxy).ScopeKey),
            L.T(s.Phase switch
            {
                ConnectionAttemptPhase.Preflight => "连接检查", ConnectionAttemptPhase.RetirePrevious => "清理上一连接",
                ConnectionAttemptPhase.ScreenNodes => "筛选节点配置", ConnectionAttemptPhase.ServiceAdmission => "验证核心服务",
                ConnectionAttemptPhase.ServiceStart => "启动核心服务会话", ConnectionAttemptPhase.LocalValidate => "校验本地配置",
                ConnectionAttemptPhase.LocalStart => "启动本地核心", ConnectionAttemptPhase.SystemProxy => "应用系统代理",
                _ => "验证网络路径"
            }) + " · " + L.F($"用时 {s.ElapsedMs} ms"),
            L.T(s.Outcome switch
            {
                ConnectionAttemptOutcome.Running => "进行中或上次中断", ConnectionAttemptOutcome.Reachable => "HTTPS 已确认",
                ConnectionAttemptOutcome.ProxyUnconfirmed => "代理出口待确认", ConnectionAttemptOutcome.TunUnconfirmed => "Windows 选路待确认",
                ConnectionAttemptOutcome.NetworkUnconfirmed => "内核运行，网络尚未确认",
                ConnectionAttemptOutcome.CancelledOrDeadline => "连接取消或到期", _ => "连接尝试失败"
            })
        };
        if (s.Failure != ConnectionFailureKind.None) fields.Add(L.T(s.Failure switch
        {
            ConnectionFailureKind.Configuration => "配置校验失败", ConnectionFailureKind.Access => "访问权限失败",
            ConnectionFailureKind.MissingCore => "核心文件缺失", ConnectionFailureKind.Timeout => "达到等待时限",
            ConnectionFailureKind.Io => "本地读写或系统操作失败", ConnectionFailureKind.ServiceProfile => "服务拒绝配置",
            ConnectionFailureKind.ServiceTimeout => "服务启动超时", ConnectionFailureKind.ServiceQuery => "服务查询失败",
            ConnectionFailureKind.ServiceUnavailable => "核心服务未完成请求", ConnectionFailureKind.Network => "网络请求失败",
            _ => "未知异常类型"
        }));
        if (s.Readiness != CoreReadinessStage.Unknown) fields.Add(L.T(s.Readiness switch
        {
            CoreReadinessStage.Controller => "核心控制器", CoreReadinessStage.TunAdapter => "TUN 适配器",
            CoreReadinessStage.ControllerConfiguration => "控制器/网卡配置", CoreReadinessStage.TunIpv4Address => "TUN IPv4 地址",
            CoreReadinessStage.TunIpv6Address => "TUN IPv6 地址", CoreReadinessStage.TunConfiguration => "TUN 配置",
            CoreReadinessStage.ForwardingTunnel => "内部转发探针", CoreReadinessStage.MixedProxy => "本地代理握手",
            _ => "TUN 适配器身份变化"
        }));
        if (s.Recovery != ConnectionRecoveryKind.NotNeeded) fields.Add(L.T(s.Recovery switch
        {
            ConnectionRecoveryKind.Complete => "已完成恢复", ConnectionRecoveryKind.ProxyPending => "系统代理恢复待确认",
            _ => "核心停止待确认"
        }));
        return string.Join("\n", fields);
    }
}
