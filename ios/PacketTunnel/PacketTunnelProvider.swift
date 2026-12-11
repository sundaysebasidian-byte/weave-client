import Foundation
@preconcurrency import NetworkExtension
import os
import WeaveCore

final class PacketTunnelProvider: NEPacketTunnelProvider {
    private let core = MobileCoreBridge()
    private let containerURL = OSAllocatedUnfairLock<URL?>(initialState: nil)

    override func startTunnel(
        options: [String: NSObject]?,
        completionHandler: @escaping @Sendable (Error?) -> Void
    ) {
        do {
            guard core.isAvailable else { throw MobileCoreBridgeError.frameworkMissing }
            guard let container = FileManager.default.containerURL(
                forSecurityApplicationGroupIdentifier: "group.io.weave.client"
            ) else {
                throw WeaveError.message("Packet Tunnel 无法访问共享 App Group")
            }
            containerURL.withLock { $0 = container }
            let descriptor = try decodeDescriptor(options: options)
            let runtime = try RuntimeConfigCompiler.validateStagedRuntime(descriptor: descriptor, in: container)
            let core = core
            let flow = packetFlow
            setTunnelNetworkSettings(networkSettings(ipv6Enabled: descriptor.ipv6Enabled)) { error in
                if let error {
                    completionHandler(error)
                    return
                }
                Task {
                    do {
                        try await core.start(configurationDirectory: runtime, packetFlow: flow)
                        completionHandler(nil)
                    } catch {
                        await core.stop()
                        RuntimeConfigCompiler.clearRuntime(in: container)
                        completionHandler(error)
                    }
                }
            }
        } catch {
            completionHandler(error)
        }
    }

    private func networkSettings(ipv6Enabled: Bool) -> NEPacketTunnelNetworkSettings {
        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "198.18.0.1")
        let ipv4 = NEIPv4Settings(
            addresses: ["198.18.0.1"],
            subnetMasks: ["255.255.0.0"]
        )
        ipv4.includedRoutes = [.default()]
        ipv4.excludedRoutes = [
            NEIPv4Route(destinationAddress: "127.0.0.0", subnetMask: "255.0.0.0"),
            NEIPv4Route(destinationAddress: "169.254.0.0", subnetMask: "255.255.0.0"),
        ]
        settings.ipv4Settings = ipv4

        var dnsServers = ["198.18.0.2"]
        if ipv6Enabled {
            let ipv6 = NEIPv6Settings(addresses: ["fdfe:dcba:9876::1"], networkPrefixLengths: [64])
            ipv6.includedRoutes = [.default()]
            settings.ipv6Settings = ipv6
            dnsServers.append("fdfe:dcba:9876::2")
        }
        settings.dnsSettings = NEDNSSettings(servers: dnsServers)
        settings.mtu = 8_500
        return settings
    }

    override func stopTunnel(with reason: NEProviderStopReason) async {
        await core.stop()
        if let container = containerURL.withLock({ $0 }) { RuntimeConfigCompiler.clearRuntime(in: container) }
    }

    override func handleAppMessage(_ messageData: Data) async -> Data? {
        await core.statusData()
    }

    private func decodeDescriptor(options: [String: NSObject]?) throws -> RuntimeLaunchDescriptor {
        let optionData = options?["runtimeDescriptor"] as? Data
        let configuredData = (protocolConfiguration as? NETunnelProviderProtocol)?
            .providerConfiguration?["runtimeDescriptor"] as? Data
        guard let data = optionData ?? configuredData else {
            throw WeaveError.message("Packet Tunnel 缺少运行清单")
        }
        do { return try JSONDecoder().decode(RuntimeLaunchDescriptor.self, from: data) }
        catch { throw WeaveError.message("Packet Tunnel 运行清单无法解析") }
    }
}
