using Weave.Windows.Core;

namespace Weave.Windows;

internal sealed record Preferences(string? SubscriptionId, string? NodeId, int Mode, int Dns, bool Ipv6, bool Stun, string CustomDns,
        bool Tun = true, bool ChinaDirect = true, bool Chain = false, string? ChainSubscriptionId = null, string? ChainNodeId = null, string DomainRules = "",
        string NameRules = "", int Strategy = 0, bool UseSystemProxy = true,
        DnsBootstrapProfile Bootstrap = DnsBootstrapProfile.Balanced, string BootstrapEndpoint = "", string DefaultNodeGroups = "");
