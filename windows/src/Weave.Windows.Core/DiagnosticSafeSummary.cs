using System.Text;

namespace Weave.Windows.Core;

public enum DiagnosticRunState { NotRun, Running, Incomplete, Completed }

/// <summary>Only typed, allowlisted evidence is exported. Never copy raw Result or error text.</summary>
public static class DiagnosticSafeSummary
{
    public static string Build(IEnumerable<ProbeResult> evidence, bool historical) => Build(evidence, historical, null);

    // A new network path invalidates prior results. A stopped test can still belong to the current path.
    public static string Build(IEnumerable<ProbeResult> evidence, bool historical, DiagnosticRunState? runState)
    {
        static string Duration(long? value) => value is >= 0 and <= 60_000
            ? value.Value.ToString(System.Globalization.CultureInfo.InvariantCulture) : "unknown";
        var rows = evidence.Take(64).Where(row => !row.Pending).ToArray();
        var text = new StringBuilder("Weave Windows · diagnostic summary v1\n")
            .Append("historical=").Append(historical).AppendLine();
        if (runState is { } state) text.Append("run_state=").Append(state).AppendLine();
        text.AppendLine("probe_path=shared_local_proxy; independent_system_ipv4_ipv6_test=False");
        foreach (var (name, ipv6) in new[] { ("代理出口 IPv4", false), ("代理出口 IPv6", true) })
        {
            var row = rows.FirstOrDefault(item => item.Name == name);
            text.Append(ipv6 ? "ipv6" : "ipv4").Append("_measured=").Append(row is not null).Append("; present=")
                .Append(row?.ExitVerified == true).Append("; failure=").Append(row?.Failure?.ToString() ?? "none")
                .Append("; ms=").Append(Duration(row?.Milliseconds)).AppendLine();
        }
        foreach (var target in NetworkDiagnostics.Targets)
        {
            var row = rows.FirstOrDefault(item => item.Name == target.Name);
            if (row is null) continue;
            text.Append(target.Name).Append(": ").Append(row.EndpointVerified ? "VERIFIED" : "UNCONFIRMED")
                .Append("; http=").Append(row.HttpStatus is >= 100 and <= 599 ? row.HttpStatus.Value.ToString() : "unknown")
                .Append("; ms=").Append(Duration(row.Milliseconds))
                .Append("; failure=").Append(row.Failure?.ToString() ?? "none").AppendLine();
        }
        return text.Append("Snapshot only. No IP addresses, node/subscription names, credentials, fingerprints or raw errors. Not proof of leak-free networking.").ToString();
    }
}
