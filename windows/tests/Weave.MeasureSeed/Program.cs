using System.Text;
using System.Text.Json;
using Weave.Windows;
using Weave.Windows.Core;

// Fills an isolated data folder with 150 nodes that all lead to a local upstream, for Measure-Resources.ps1.
// Arguments: data folder, upstream port, routing mode (0 rule, 2 direct), "tun" or "proxy", "connect" or "idle".
var (folder, port, mode, tun, connect) = (Path.GetFullPath(args[0]), int.Parse(args[1]), int.Parse(args[2]), args[3] == "tun", args[4] == "connect");
Directory.CreateDirectory(folder);
var regions = new[] { "香港", "日本", "新加坡", "美国", "台湾", "韩国", "英国", "德国" };
var yaml = new StringBuilder("proxies:\n");
for (var index = 0; index < 150; index++)
    yaml.AppendLine($"  - {{name: \"{regions[index % regions.Length]} {index + 1:000}\", type: socks5, server: 127.0.0.1, port: {port}, udp: true}}");
var protector = new WindowsDpapiProtector();
using var importer = new SubscriptionImporter();
var record = importer.ImportText("性能测量", "clipboard:measure", yaml.ToString());
new SubscriptionVault(Path.Combine(folder, "subscriptions.bin"), protector).Upsert(record);
var preferences = JsonSerializer.SerializeToUtf8Bytes(new
{
    SubscriptionId = record.Id, NodeId = (string?)null, Mode = mode, Dns = 0, Ipv6 = false, Stun = false, CustomDns = "",
    Tun = tun, ChinaDirect = true, Chain = false, ChainSubscriptionId = (string?)null, ChainNodeId = (string?)null,
    DomainRules = "", NameRules = "", Strategy = 0,
});
File.WriteAllBytes(Path.Combine(folder, "preferences.bin"), protector.Protect(preferences));
File.WriteAllText(Path.Combine(folder, "auto-connect.txt"), connect ? "1" : "0");
Console.WriteLine($"Seeded {record.Nodes.Count} nodes.");
