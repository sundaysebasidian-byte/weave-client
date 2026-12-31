import Darwin
import Foundation
import WeaveCoreBroker

package enum CoreRuntime {
    /// `geodata` is the folder holding the bundled GeoIP.dat and GeoSite.dat.
    package static func prepare(
        provider: String,
        selectedNodeName: String?,
        plan: RoutingPlan = RoutingPlan(),
        geodata: URL? = nil,
        enableTun: Bool,
        root: URL = RuntimeDirectory.defaultRoot,
    ) throws -> MacRuntime {
        let session = try CoreConfiguration(provider: provider, selectedNodeName: selectedNodeName, plan: plan)
        if session.needsGeodata, geodata == nil {
            throw WeaveMacError.message("缺少国内直连所需的数据文件")
        }
        _ = try RuntimeDirectory.reclaimOrphans(root: root)
        let directory = try RuntimeDirectory(root: root)
        var prepared = false
        defer { if !prepared { _ = try? directory.removeAfterCoreExit() } }
        let base = directory.url
        let mixedPort = plan.mixedPort == 0 ? try unusedPort() : plan.mixedPort
        if plan.mixedPort != 0 {
            guard plan.mixedPort >= 1024 else { throw WeaveMacError.message("固定端口应为 1024-65535") }
            try requireFree(plan.mixedPort)
        }
        var controllerPort = try unusedPort()
        while controllerPort == mixedPort { controllerPort = try unusedPort() }
        var readinessListenPort = try unusedPort()
        while [mixedPort, controllerPort].contains(readinessListenPort) { readinessListenPort = try unusedPort() }
        var readinessTargetPort = try unusedPort()
        while [mixedPort, controllerPort, readinessListenPort].contains(readinessTargetPort) { readinessTargetPort = try unusedPort() }
        var runtime = MacRuntime(directory: directory, mixedPort: mixedPort, controllerPort: controllerPort,
                                 secret: UUID().uuidString + UUID().uuidString,
                                 // The core replaces names above Int16.max with one of its own.
                                 tunDevice: "utun\(Int16.random(in: 1_000...Int16.max))",
                                 readinessListenPort: readinessListenPort, readinessTargetPort: readinessTargetPort)
        try session.document.writeMaterials(to: directory)
        if session.needsGeodata, let geodata { try copyGeodata(geodata, to: base) }
        runtime.target = plan.mode == .direct ? "DIRECT" : session.target
        runtime.delayGroups = session.delayGroups
        try write(session.yaml(for: runtime, enableTun: enableTun, geodata: geodata != nil), to: base)
        prepared = true
        return runtime
    }

    private static func write(_ yaml: String, to base: URL) throws {
        let file = base.appendingPathComponent("config.yaml")
        try yaml.write(to: file, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
    }

    private static func copyGeodata(_ geodata: URL, to base: URL) throws {
        for name in ["GeoIP.dat", "GeoSite.dat"] {
            let copy = base.appendingPathComponent(name)
            guard !FileManager.default.fileExists(atPath: copy.path) else { continue }
            try FileManager.default.copyItem(at: geodata.appendingPathComponent(name), to: copy)
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: copy.path)
        }
    }

    /// Gives the running core a new configuration. It reads all of it before changing anything, so a
    /// refused one leaves the session as it was. The tunnel, the ports and open connections stay;
    /// the caller must have checked `RoutingPlan.canReplace`.
    package static func reload(
        _ runtime: MacRuntime,
        provider: String,
        selectedNodeName: String?,
        plan: RoutingPlan,
        geodata: URL? = nil,
        enableTun: Bool,
    ) async throws -> MacRuntime {
        let session = try CoreConfiguration(provider: provider, selectedNodeName: selectedNodeName, plan: plan)
        if session.needsGeodata, geodata == nil {
            throw WeaveMacError.message("缺少国内直连所需的数据文件")
        }
        let base = runtime.directory.url
        try session.document.writeMaterials(to: runtime.directory)
        if session.needsGeodata, let geodata { try copyGeodata(geodata, to: base) }
        var next = runtime
        next.target = plan.mode == .direct ? "DIRECT" : session.target
        next.delayGroups = session.delayGroups
        let yaml = try session.yaml(for: next, enableTun: enableTun, geodata: geodata != nil)
        try Task.checkCancellation()
        try await CoreTelemetry(runtime: next).apply(configuration: yaml)
        try? write(yaml, to: base)
        return next
    }

    package static func waitUntilReady(runtime: MacRuntime, pid: Int32, requireTun: Bool, tunExclusions: [String] = []) async throws {
        let probe = try CoreReadinessProbe(port: runtime.readinessTargetPort)
        do {
            try await probe.start()
            try await waitForForwarding(runtime: runtime, pid: pid, requireTun: requireTun,
                                       exclusions: tunExclusions, probe: probe)
            await probe.stop()
        } catch {
            await probe.stop()
            try Task.checkCancellation()
            throw error
        }
    }

    private static func waitForForwarding(runtime: MacRuntime, pid: Int32, requireTun: Bool, exclusions: [String],
                                          probe: CoreReadinessProbe) async throws {
        let config = URLSessionConfiguration.ephemeral
        config.connectionProxyDictionary = ["HTTPEnable": 0, "HTTPSEnable": 0, "SOCKSEnable": 0]
        config.timeoutIntervalForRequest = 1
        config.timeoutIntervalForResource = 1
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        for _ in 0..<30 {
            try Task.checkCancellation()
            var request = URLRequest(url: URL(string: "http://127.0.0.1:\(runtime.controllerPort)/configs")!)
            request.setValue("Bearer \(runtime.secret)", forHTTPHeaderField: "Authorization")
            if let (data, response) = try? await session.data(for: request),
               (response as? HTTPURLResponse)?.statusCode == 200,
               let values = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               values["mixed-port"] as? Int == Int(runtime.mixedPort),
               listenerBelongsToProcess(port: runtime.mixedPort, pid: pid),
               listenerBelongsToProcess(port: runtime.readinessListenPort, pid: pid),
               (!requireTun || (isTunInterfacePresent(runtime.tunDevice) && hasDualStackRoutes(runtime.tunDevice, excluding: exclusions))) {
                if try await probe.isForwarding(port: runtime.readinessListenPort) { return }
            }
            try await Task.sleep(for: .milliseconds(200))
        }
        throw WeaveMacError.message(requireTun
            ? "本会话内核、代理端口或双栈 TUN 路由未就绪，已拒绝连接"
            : "本会话内核未能就绪，请检查端口与配置")
    }

    package static func listenerBelongsToProcess(port: UInt16, pid: Int32) -> Bool {
        guard let output = commandOutput(executable: "/usr/sbin/lsof", arguments: ["-nP", "-a", "-p", String(pid), "-iTCP:\(port)", "-sTCP:LISTEN", "-Fp"]) else { return false }
        return output.split(separator: "\n").contains("p\(pid)")
    }

    private static func isTunInterfacePresent(_ device: String) -> Bool {
        guard let output = commandOutput(
            executable: "/sbin/ifconfig",
            arguments: [device],
        ) else { return false }
        return output.contains("\(device):")
    }

    /// Both halves of each family must use this exact interface; a private /16 is not a /1.
    private static func hasDualStackRoutes(_ device: String, excluding exclusions: [String]) -> Bool {
        guard
            let ipv4 = commandOutput(
                executable: "/usr/sbin/netstat",
                arguments: ["-rn", "-f", "inet"],
            ),
            let ipv6 = commandOutput(
                executable: "/usr/sbin/netstat",
                arguments: ["-rn", "-f", "inet6"],
            )
        else { return false }

        return TunRouteCoverage.isComplete(ipv4: ipv4, ipv6: ipv6, device: device, excluding: exclusions)
    }

    private static func commandOutput(
        executable: String,
        arguments: [String],
    ) -> String? {
        try? BoundedCommand.run(executable: executable, arguments: arguments, timeout: 2)
    }

    /// The core only logs a port it cannot have, so this asks first.
    private static func requireFree(_ port: UInt16) throws {
        do { _ = try bound(port, reusing: true) } catch { throw BrokerFailure.portInUse }
    }

    private static let handedOut = NSLock()
    nonisolated(unsafe) private static var recentPorts: [UInt16] = []

    /// A port is chosen some time before the core listens on it. One below the range the system uses
    /// for outgoing connections cannot be taken by one meanwhile, nor by another session starting here.
    private static func unusedPort() throws -> UInt16 {
        try handedOut.withLock {
            for _ in 0..<64 {
                let port = UInt16.random(in: 20_000...49_000)
                guard !recentPorts.contains(port), (try? bound(port, reusing: false)) != nil else { continue }
                recentPorts = recentPorts.suffix(255) + [port]
                return port
            }
            throw WeaveMacError.message("无法分配本地代理端口")
        }
    }

    @discardableResult
    private static func bound(_ port: UInt16, reusing: Bool) throws -> UInt16 {
        let descriptor = socket(AF_INET, SOCK_STREAM, 0)
        guard descriptor >= 0 else { throw WeaveMacError.message("无法分配本地代理端口") }
        defer { close(descriptor) }
        // As the core does, so connections still closing from the last session do not count.
        var reuse: Int32 = 1
        if reusing { setsockopt(descriptor, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size)) }
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = port.bigEndian
        address.sin_addr.s_addr = inet_addr("127.0.0.1")
        return try withUnsafeMutablePointer(to: &address) { pointer in
            try pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { sock in
                guard bind(descriptor, sock, socklen_t(MemoryLayout<sockaddr_in>.size)) == 0 else {
                    throw WeaveMacError.message("无法绑定本地代理端口")
                }
                var size = socklen_t(MemoryLayout<sockaddr_in>.size)
                guard getsockname(descriptor, sock, &size) == 0 else { throw WeaveMacError.message("无法读取本地端口") }
                return UInt16(bigEndian: pointer.pointee.sin_port)
            }
        }
    }

}
