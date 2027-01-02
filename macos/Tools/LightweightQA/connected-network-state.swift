import Foundation
import SystemConfiguration
import CryptoKit
import Darwin
guard ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] == "true",
      ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted",
      ProcessInfo.processInfo.environment["GITHUB_REPOSITORY_ID"] == "1335945585",
      ProcessInfo.processInfo.environment["GITHUB_WORKFLOW"] == "macOS integrity",
      ProcessInfo.processInfo.environment["GITHUB_JOB"] == "test-and-build",
      ProcessInfo.processInfo.environment["WEAVE_MAIN_HOST_CONNECTED_COMPARISON"] == "1",
      getuid() != 0, geteuid() == getuid() else { exit(64) }
func digest(_ bytes: Data) -> String { SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined() }
func safe(_ value: Any) -> Any {
    if let dict = value as? [String: Any] { return dict.mapValues(safe) }
    if let list = value as? [Any] { return list.map(safe) }
    if let number = value as? NSNumber { return number }
    if let text = value as? String {
        if ["127.0.0.1","localhost","::1",""].contains(text) { return text }
        return ["sha256": digest(Data(text.utf8)), "characters": text.count]
    }
    if let data = value as? Data { return ["sha256": digest(data), "bytes": data.count] }
    return ["type": String(describing: type(of: value)), "sha256": digest(Data(String(describing: value).utf8))]
}
guard let dynamic = SCDynamicStoreCopyProxies(nil) as? [String: Any] else { exit(65) }
guard let prefs = SCPreferencesCreate(nil, "Weave-Hosted-QA-State" as CFString, nil),
      let services = SCNetworkServiceCopyAll(prefs) as? [SCNetworkService] else { exit(65) }
var rows: [[String: Any]] = []
for service in services {
    guard let id = SCNetworkServiceGetServiceID(service) as String? else { exit(65) }
    let proxy = SCNetworkServiceCopyProtocol(service, kSCNetworkProtocolTypeProxies)
    let dns = SCNetworkServiceCopyProtocol(service, kSCNetworkProtocolTypeDNS)
    rows.append([
        "id": digest(Data(id.utf8)), "enabled": SCNetworkServiceGetEnabled(service),
        "proxyProtocolPresent": proxy != nil, "proxyProtocolEnabled": proxy.map(SCNetworkProtocolGetEnabled) ?? false,
        "proxyConfigPresent": proxy.flatMap { SCNetworkProtocolGetConfiguration($0) } != nil,
        "proxies": safe(proxy.flatMap { SCNetworkProtocolGetConfiguration($0) as? [String: Any] } ?? [:]),
        "dnsProtocolPresent": dns != nil, "dnsProtocolEnabled": dns.map(SCNetworkProtocolGetEnabled) ?? false,
        "dnsConfigPresent": dns.flatMap { SCNetworkProtocolGetConfiguration($0) } != nil,
        "dns": safe(dns.flatMap { SCNetworkProtocolGetConfiguration($0) as? [String: Any] } ?? [:])
    ])
}
rows.sort { ($0["id"] as! String) < ($1["id"] as! String) }
let route = Process(); route.executableURL = URL(fileURLWithPath: "/sbin/route")
route.arguments = ["-n","get","203.0.113.77"]
let pipe = Pipe(); route.standardOutput = pipe; route.standardError = FileHandle.nullDevice
try route.run()
let routeData = pipe.fileHandleForReading.readDataToEndOfFile(); route.waitUntilExit()
guard route.terminationStatus == 0 else { exit(66) }
let routeText = String(decoding: routeData, as: UTF8.self)
guard let interface = routeText.split(separator: "\n").first(where: { $0.contains("interface:") })?.split(separator: ":").last?.trimmingCharacters(in: .whitespaces) else { exit(66) }
let result: [String: Any] = ["dynamicProxies": safe(dynamic), "services": rows, "routeInterface": interface]
let data = try JSONSerialization.data(withJSONObject: result, options: [.sortedKeys])
print(String(decoding: data, as: UTF8.self))
