import Darwin
import Foundation
import Security
import SystemConfiguration

private struct Failure: Error {
    let stage: String
    let code: Int32
}
private func require(_ condition: Bool, _ stage: String) throws {
    guard condition else { throw Failure(stage: stage, code: SCError()) }
}
private func equal(_ a: [String: Any], _ b: [String: Any]) -> Bool {
    (a as NSDictionary).isEqual(b as NSDictionary)
}
private func read(_ prefs: SCPreferences, id: String) throws -> (SCNetworkProtocol, [String: Any]) {
    guard let service = SCNetworkServiceCopy(prefs, id as CFString),
          let proto = SCNetworkServiceCopyProtocol(service, kSCNetworkProtocolTypeProxies),
          let config = SCNetworkProtocolGetConfiguration(proto) as? [String: Any] else {
        throw Failure(stage: "read-existing-service-proxy-dictionary", code: SCError())
    }
    return (proto, config)
}
private func current(_ id: String) throws -> [String: Any] {
    guard let prefs = SCPreferencesCreate(nil, "Weave disposable probe read" as CFString, nil) else {
        throw Failure(stage: "plain-read-session", code: SCError())
    }
    return try read(prefs, id: id).1
}
private func mutate(_ id: String, expected: [String: Any], desired: [String: Any], authorized: Bool) throws {
    var reference: AuthorizationRef?
    if authorized {
        // No interactionAllowed flag, no requested additional right, no sudo.
        let status = AuthorizationCreate(nil, nil, [], &reference)
        guard status == errAuthorizationSuccess, reference != nil else {
            throw Failure(stage: "noninteractive-authorization-create", code: status)
        }
    }
    defer { if let reference { AuthorizationFree(reference, []) } }
    let prefs = authorized
        ? SCPreferencesCreateWithAuthorization(nil, "Weave disposable probe" as CFString, nil, reference)
        : SCPreferencesCreate(nil, "Weave disposable probe" as CFString, nil)
    guard let prefs else { throw Failure(stage: "create-write-session", code: SCError()) }
    try require(SCPreferencesLock(prefs, false), "nonblocking-lock")
    defer { _ = SCPreferencesUnlock(prefs) }
    let (proto, observed) = try read(prefs, id: id)
    guard equal(observed, expected) else { throw Failure(stage: "concurrent-state-not-owned", code: -1) }
    try require(SCNetworkProtocolSetConfiguration(proto, desired as CFDictionary), "set-owned-dictionary")
    try require(SCPreferencesCommitChanges(prefs), "commit-under-lock")
    try require(SCPreferencesApplyChanges(prefs), "apply-under-lock")
}
private func active(_ config: [String: Any]) -> Bool {
    ["HTTPEnable","HTTPSEnable","SOCKSEnable","ProxyAutoConfigEnable","ProxyAutoDiscoveryEnable"].contains {
        guard let value = config[$0] else { return false }
        guard let number = value as? NSNumber else { return true }
        return number.intValue != 0
    }
}
private func write(_ value: [String: Any]) {
    let data = try! JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
    print(String(decoding: data, as: UTF8.self))
}

let env = ProcessInfo.processInfo.environment
guard env["GITHUB_ACTIONS"] == "true", env["RUNNER_ENVIRONMENT"] == "github-hosted",
      env["GITHUB_REPOSITORY_ID"] == "1335945585",
      env["GITHUB_REF"] == "refs/heads/qa/macos-044-proxy-ownership-probe-0101",
      getuid() != 0 else { exit(64) }
do {
    guard let global = SCDynamicStoreCopyValue(nil, "State:/Network/Global/IPv4" as CFString) as? [String: Any],
          let id = global["PrimaryService"] as? String else { throw Failure(stage: "no-primary-service", code: -1) }
    let original = try current(id)
    guard !active(original), original["HTTPProxy"] == nil, original["HTTPPort"] == nil,
          original["HTTPEnable"] == nil else {
        throw Failure(stage: "probe-requires-fresh-disabled-absent-http-fixture", code: -1)
    }
    var desired = original
    desired["HTTPEnable"] = 0
    desired["HTTPProxy"] = "127.0.0.1"
    desired["HTTPPort"] = 18430
    guard !active(desired) else { throw Failure(stage: "would-enable-traffic", code: -1) }
    var attempts: [[String: Any]] = []
    for authorization in [false, true] {
        do {
            try mutate(id, expected: original, desired: desired, authorized: authorization)
            let inserted = try current(id)
            guard equal(inserted, desired), !active(inserted) else {
                throw Failure(stage: "inserted-readback-not-exact", code: -1)
            }
            try mutate(id, expected: desired, desired: original, authorized: authorization)
            let restored = try current(id)
            guard equal(restored, original) else { throw Failure(stage: "absent-keys-not-restored", code: -1) }
            attempts.append(["access":authorization ? "noninteractive-system-authorization" : "plain-user",
                             "insertedExactly":true,"restoredExactly":true,"trafficEnabled":false])
            write(["successful":true,"attempts":attempts,"originalKeyCount":original.count,
                   "ownedAddedKeyCount":3,"finalDictionaryExact":true,"userID":getuid(),
                   "scope":"disposable hosted current-user API; no sudo, no additional right or personal device"])
            exit(0)
        } catch let failure as Failure {
            let observed = try current(id)
            var restored = equal(observed, original)
            if !restored && equal(observed, desired) {
                // Only restore our exact three-key inactive fixture, never an
                // unexpected new owner or an externally changed configuration.
                try mutate(id, expected: desired, desired: original, authorized: authorization)
                restored = equal(try current(id), original)
            }
            attempts.append(["access":authorization ? "noninteractive-system-authorization" : "plain-user",
                             "failure":failure.stage,"errorCode":failure.code,"restoredExactly":restored])
            guard restored else {
                write(["successful":false,"attempts":attempts,"finalDictionaryExact":false])
                exit(66)
            }
            // Do not try another path following an ownership/concurrency error,
            // or following a write that changed State unexpectedly.
            guard ["noninteractive-authorization-create","create-write-session","nonblocking-lock",
                   "set-owned-dictionary","commit-under-lock"].contains(failure.stage) else {
                write(["successful":false,"attempts":attempts,"finalDictionaryExact":true])
                exit(67)
            }
        }
    }
    write(["successful":false,"attempts":attempts,"finalDictionaryExact":true,
           "scope":"official native API unavailable under current user; no sudo fallback for production feasibility"])
    exit(68)
} catch let failure as Failure {
    write(["successful":false,"failure":failure.stage,"errorCode":failure.code])
    exit(69)
} catch {
    write(["successful":false,"failure":"unexpected","errorType":String(describing:type(of:error))])
    exit(70)
}
