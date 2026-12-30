import Foundation
import Security
import ServiceManagement
@main struct Main { static func main() {
    let a = CommandLine.arguments
    switch a[1] {
    case "xpc":
        let c = NSXPCConnection(machServiceName: serviceName, options: .privileged)
        c.setCodeSigningRequirement(a[2])
        c.remoteObjectInterface = NSXPCInterface(with: ProbeAPI.self); c.resume()
        let done = DispatchSemaphore(value: 0); var result = "timeout"
        let p = c.remoteObjectProxyWithErrorHandler { e in result = "refused: \((e as NSError).domain) \((e as NSError).code)"; done.signal() } as! ProbeAPI
        p.whoami { uid, _ in result = "accepted: service euid=\(uid), client uid=\(getuid())"; done.signal() }
        _ = done.wait(timeout: .now() + 8); print(result)
    case "register":
        let s = SMAppService.daemon(plistName: "io.weave.probe.sm.plist")
        print("status before:", s.status.rawValue)
        do { try s.register(); print("register: ok") } catch { let e = error as NSError; print("register: \(e.domain) \(e.code) \(e.localizedDescription)") }
        print("status after:", s.status.rawValue, "(0 notRegistered, 1 enabled, 2 requiresApproval, 3 notFound)")
        try? s.unregister()
    case "kcadd", "kcget":
        SecKeychainSetUserInteractionAllowed(false)
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: a[2], kSecAttrAccount as String: "probe"]
        if a[1] == "kcadd" { q[kSecValueData as String] = Data("secret".utf8); print("add:", SecItemAdd(q as CFDictionary, nil)) }
        else { q[kSecReturnData as String] = true; var r: CFTypeRef?; print("read:", SecItemCopyMatching(q as CFDictionary, &r), VERSION) }
    default: exit(64)
    }
} }
