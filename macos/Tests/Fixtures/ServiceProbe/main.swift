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
        guard ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted" && ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] == "true" &&
              ProcessInfo.processInfo.environment["GITHUB_REPOSITORY_ID"] == "1335945585" &&
              ProcessInfo.processInfo.environment["GITHUB_REF"] == "refs/heads/qa/macos-044-resource-tun-r3-0101" else { exit(64) }
        print(CoreServiceInstallation.uninstallScript())
    case "comparison-install":
        guard ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted" && ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] == "true" &&
              ProcessInfo.processInfo.environment["GITHUB_REPOSITORY_ID"] == "1335945585" &&
              ProcessInfo.processInfo.environment["GITHUB_REF"] == "refs/heads/qa/macos-044-resource-tun-r3-0101", arguments.count == 3,
              arguments[2].count == 40, arguments[2].allSatisfy({ $0.isHexDigit }),
              let runnerTemp = ProcessInfo.processInfo.environment["RUNNER_TEMP"],
              [runnerTemp + "/old/Weave.app", runnerTemp + "/new/Weave.app"].contains(arguments[1]) else { exit(64) }
        let oldPath = runnerTemp + "/old/Weave.app"
        let expected = arguments[1] == oldPath ? "b084291fcb0cb32612587dae7c7f4e21b7aef099"
            : ProcessInfo.processInfo.environment["QA_TRIAL_LEAF"]
        guard let expected, arguments[2].lowercased() == expected.lowercased(),
              expected.count == 40, expected.allSatisfy({ $0.isHexDigit }) else { exit(64) }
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
        var plan = RoutingPlan()
        for option in arguments.dropFirst(4) {
            let parts = option.split(separator: "=", maxSplits: 1).map(String.init)
            switch parts[0] {
            case "guard": plan.killSwitch = true
            case "port": plan.mixedPort = UInt16(parts[1])!
            case "exclude": plan.tunExclusions = parts[1].split(separator: ",").map(String.init)
            default: exit(64)
            }
        }
        print("start \(try await client.send(.start(provider: provider, node: arguments[2], plan: plan)))")
        while !FileManager.default.fileExists(atPath: control.appendingPathComponent("stop").path) {
            try await Task.sleep(for: .milliseconds(200))
            if FileManager.default.fileExists(atPath: control.appendingPathComponent("query").path) {
                try FileManager.default.removeItem(at: control.appendingPathComponent("query"))
                print("status \(try await client.send(.status))")
            }
            // Holds a domain to refuse from now on, in the session that is already running.
            let reload = control.appendingPathComponent("reload")
            if let domain = try? String(contentsOf: reload, encoding: .utf8), !domain.isEmpty {
                try FileManager.default.removeItem(at: reload)
                plan.rules = [.init(.suffix, domain, .reject)]
                print("reload \(try await client.send(.reload(provider: provider, node: arguments[2], plan: plan)))")
                if case .snapshot = try await client.send(.snapshot) { print("snapshot received") }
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
