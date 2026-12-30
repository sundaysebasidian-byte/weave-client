import CryptoKit
import Foundation
import Security

public enum BrokerIdentity {
    public static let serviceName = "io.weave.client.macos.core-service"
    public static let appIdentifier = "io.weave.client.macos"

    /// Peers must be signed by the same signer as this executable: the same Developer ID team,
    /// or, for a build signed with a certificate of the project's own, exactly that leaf
    /// certificate. Ad-hoc builds have neither and are always refused.
    public static func productionRequirement(peerIdentifier: String, ownIdentifier: String) throws -> String {
        var code: SecCode?
        guard SecCodeCopySelf([], &code) == errSecSuccess, let code else { throw BrokerFailure.unauthorized }
        var staticCode: SecStaticCode?
        guard SecCodeCopyStaticCode(code, [], &staticCode) == errSecSuccess, let staticCode else { throw BrokerFailure.unauthorized }
        var info: CFDictionary?
        guard SecCodeCopySigningInformation(staticCode, SecCSFlags(rawValue: kSecCSSigningInformation), &info) == errSecSuccess,
              let info = info as? [String: Any] else { throw BrokerFailure.unauthorized }
        let requirement: (String) throws -> String
        if let team = info[kSecCodeInfoTeamIdentifier as String] as? String {
            requirement = { try developerIDRequirement(team: team, identifier: $0) }
        } else if let leaf = (info[kSecCodeInfoCertificates as String] as? [SecCertificate])?.first {
            let digest = Insecure.SHA1.hash(data: SecCertificateCopyData(leaf) as Data)
                .map { String(format: "%02x", $0) }.joined()
            requirement = { try pinnedCertificateRequirement(sha1: digest, identifier: $0) }
        } else {
            throw BrokerFailure.unauthorized
        }
        let own = try requirement(ownIdentifier)
        var parsed: SecRequirement?
        guard SecRequirementCreateWithString(own as CFString, [], &parsed) == errSecSuccess, let parsed,
              SecCodeCheckValidity(code, SecCSFlags(rawValue: kSecCSStrictValidate), parsed) == errSecSuccess else { throw BrokerFailure.unauthorized }
        return try requirement(peerIdentifier)
    }

    static func developerIDRequirement(team: String, identifier: String) throws -> String {
        guard team.utf8.count == 10, team.utf8.allSatisfy({ (65...90).contains($0) || (48...57).contains($0) }),
              isIdentifier(identifier) else {
            throw BrokerFailure.unauthorized
        }
        let requirement = "anchor apple generic and certificate leaf[field.1.2.840.113635.100.6.1.13] exists and certificate leaf[subject.OU] = \"\(team)\" and identifier \"\(identifier)\" and ! entitlement[\"com.apple.security.get-task-allow\"] exists"
        try validate(requirement)
        return requirement
    }

    static func pinnedCertificateRequirement(sha1: String, identifier: String) throws -> String {
        guard sha1.utf8.count == 40, sha1.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }),
              isIdentifier(identifier) else { throw BrokerFailure.unauthorized }
        let requirement = "certificate leaf = H\"\(sha1)\" and identifier \"\(identifier)\" and ! entitlement[\"com.apple.security.get-task-allow\"] exists"
        try validate(requirement)
        return requirement
    }

    private static func isIdentifier(_ identifier: String) -> Bool {
        !identifier.isEmpty && identifier.utf8.count <= 128 &&
            identifier.utf8.allSatisfy { (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 46 || $0 == 45 }
    }

    static func validate(_ requirement: String) throws {
        var parsed: SecRequirement?
        guard !requirement.isEmpty, SecRequirementCreateWithString(requirement as CFString, [], &parsed) == errSecSuccess else { throw BrokerFailure.unauthorized }
    }
}
