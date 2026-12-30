import Foundation
final class Service: NSObject, ProbeAPI, NSXPCListenerDelegate {
    func whoami(_ reply: @escaping (UInt32, Int32) -> Void) { reply(geteuid(), getpid()) }
    func listener(_ l: NSXPCListener, shouldAcceptNewConnection c: NSXPCConnection) -> Bool {
        c.exportedInterface = NSXPCInterface(with: ProbeAPI.self); c.exportedObject = self; c.resume(); return true
    }
}
@main struct Main { static func main() {
    let service = Service()
    let listener = NSXPCListener(machServiceName: serviceName)
    listener.setConnectionCodeSigningRequirement(CommandLine.arguments[1])
    listener.delegate = service
    listener.resume()
    RunLoop.main.run()
} }
