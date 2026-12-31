// Stands in for the app on a disposable runner: it is signed like the app and drives the
// installed root service through the same client the GUI uses.
import Foundation
import ServiceManagement
import WeaveCoreBroker

setvbuf(stdout, nil, _IOLBF, 0)
let arguments = Array(CommandLine.arguments.dropFirst())

func requirement(_ identifier: String) throws -> String {
    try BrokerIdentity.productionRequirement(peerIdentifier: identifier, ownIdentifier: BrokerIdentity.appIdentifier)
}

/// Connects without checking anything, so only the service's own check can refuse it.
func unchecked() async -> Bool {
    let connection = NSXPCConnection(machServiceName: BrokerIdentity.serviceName, options: .privileged)
    connection.remoteObjectInterface = NSXPCInterface(with: BrokerRPC.self)
    connection.resume()
    defer { connection.invalidate() }
    let frame = try! BrokerMessage.encode(BrokerRequest.status)
    return await withCheckedContinuation { continuation in
        let proxy = connection.remoteObjectProxyWithErrorHandler { _ in continuation.resume(returning: false) }
        (proxy as! BrokerRPC).exchange(frame) { _ in continuation.resume(returning: true) }
    }
}

func run() async throws {
    switch arguments.first {
    case "comparison-remove":
        guard ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted" else { exit(64) }
        print(CoreServiceInstallation.uninstallScript())
    case "comparison-install":
        guard ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted", arguments.count == 3,
              arguments[2].count == 40, arguments[2].allSatisfy({ $0.isHexDigit }) else { exit(64) }
        func pin(_ identifier: String) -> String {
            "certificate leaf = H\"\(arguments[2])\" and identifier \"\(identifier)\" and ! entitlement[\"com.apple.security.get-task-allow\"] exists"
        }
        print(CoreServiceInstallation.installScript(sourceBundle: arguments[1],
            appRequirement: pin(BrokerIdentity.appIdentifier), hostRequirement: pin(BrokerIdentity.serviceName)))
    case "install-script":
        // Printed as an AppleScript literal: the test runs it the way the app does.
        print(CoreServiceInstallation.appleScriptLiteral(CoreServiceInstallation.installScript(
            sourceBundle: arguments[1], appRequirement: try requirement(BrokerIdentity.appIdentifier),
            hostRequirement: try requirement(BrokerIdentity.serviceName))))
    case "uninstall-script":
        print(CoreServiceInstallation.appleScriptLiteral(CoreServiceInstallation.uninstallScript()))
    case "status":
        print(CoreServiceInstallation.status(currentBundle: URL(fileURLWithPath: arguments[1])))
    case "blocked-by-system":
        // What the app shows its "switched off in System Settings" guidance from.
        print(SMAppService.statusForLegacyPlist(at: URL(fileURLWithPath: CoreServiceInstallation.launchDaemon)) == .requiresApproval)
    case "raw":
        print(await unchecked() ? "accepted" : "refused")
    case "connect":
        let client = try BrokerClient()
        print(try await client.send(.status))
        client.close()
    case "blocking", "unblock":
        let client = try BrokerClient()
        print(try await client.send(arguments.first == "unblock" ? .unblock : .blocking))
        client.close()
    case "hold":
        let provider = try String(contentsOfFile: arguments[1], encoding: .utf8)
        let control = URL(fileURLWithPath: arguments[3])
        let client = try BrokerClient()
        let plan = RoutingPlan(killSwitch: arguments.count > 4 && arguments[4] == "guard")
        print("start \(try await client.send(.start(provider: provider, node: arguments[2], plan: plan)))")
        while !FileManager.default.fileExists(atPath: control.appendingPathComponent("stop").path) {
            try await Task.sleep(for: .milliseconds(200))
            if FileManager.default.fileExists(atPath: control.appendingPathComponent("query").path) {
                try FileManager.default.removeItem(at: control.appendingPathComponent("query"))
                print("status \(try await client.send(.status))")
            }
        }
        print("stop \(try await client.send(.stop))")
        client.close()
    default:
        exit(64)
    }
}

do { try await run() }
catch {
    print("error \(error)")
    exit(1)
}
