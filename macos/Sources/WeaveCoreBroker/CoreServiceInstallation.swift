import Foundation
import Security

/// Installs the root core service with the administrator password. SMAppService would need an
/// Apple Developer ID, which this project does not have.
public enum CoreServiceInstallation {
    public static let hostDirectory = "/Library/PrivilegedHelperTools/io.weave.client.macos.host"
    public static let installedBundle = hostDirectory + "/Weave.app"
    public static let storeDirectory = "/Library/PrivilegedHelperTools/io.weave.client.macos"
    public static let launchDaemon = "/Library/LaunchDaemons/" + BrokerIdentity.serviceName + ".plist"
    /// System DNS while TUN is on, and the record of what it replaced.
    public static let tunResolver = "223.5.5.5"
    public static let dnsRecordName = "dns-before"
    /// The kill switch's rules, under the anchor point every stock pf.conf already has.
    public static let blockAnchor = "com.apple/000.io.weave.client"
    public static let blockRecordName = "block"

    public enum Status: Equatable, Sendable { case notInstalled, enabled, outdated }
    public enum Failure: Error, LocalizedError, Equatable {
        case cancelled, unsignedBundle, failed(String)
        public var errorDescription: String? {
            switch self {
            case .cancelled: "已取消授权"
            case .unsignedBundle: "当前应用不是用证书签名的完整应用包"
            case let .failed(detail): detail
            }
        }
    }

    public static func status(currentBundle: URL) -> Status {
        guard FileManager.default.fileExists(atPath: launchDaemon) else { return .notInstalled }
        guard let installed = uniqueIdentifier(URL(fileURLWithPath: installedBundle)),
              installed == uniqueIdentifier(currentBundle) else { return .outdated }
        return .enabled
    }

    public static func install(bundle: URL) async throws {
        guard bundle.pathExtension == "app" else { throw Failure.unsignedBundle }
        let script = installScript(
            sourceBundle: bundle.path,
            appRequirement: try BrokerIdentity.productionRequirement(peerIdentifier: BrokerIdentity.appIdentifier,
                                                                     ownIdentifier: BrokerIdentity.appIdentifier),
            hostRequirement: try BrokerIdentity.productionRequirement(peerIdentifier: BrokerIdentity.serviceName,
                                                                      ownIdentifier: BrokerIdentity.appIdentifier))
        try await runAsAdministrator(script)
    }

    public static func uninstall() async throws {
        try await runAsAdministrator(uninstallScript())
    }

    /// The checks run on the root-owned copy, so the source cannot change under them.
    package static func installScript(sourceBundle: String, appRequirement: String, hostRequirement: String) -> String {
        let label = BrokerIdentity.serviceName
        return """
        set -euf
        umask 022
        PATH=/usr/bin:/bin:/usr/sbin:/sbin
        directory=\(quoted(hostDirectory))
        stage="$directory.new"
        plist=\(quoted(launchDaemon))
        mkdir -p /Library/PrivilegedHelperTools
        rm -rf "$stage"
        mkdir -m 755 "$stage"
        trap 'rm -rf "$stage"' EXIT
        ditto --noqtn --norsrc --noextattr --noacl \(quoted(sourceBundle)) "$stage/Weave.app"
        test -z "$(find "$stage" ! -type f ! -type d)"
        chown -R root:wheel "$stage"
        chmod -R a+rX,go-w,ug-s "$stage"
        codesign --verify --strict --deep -R \(quoted("=" + appRequirement)) "$stage/Weave.app"
        codesign --verify --strict -R \(quoted("=" + hostRequirement)) "$stage/Weave.app/Contents/MacOS/WeaveCoreServiceHost"
        \(stopService)
        \(liftBlock)
        rm -rf "$directory"
        mv "$stage" "$directory"
        cat > "$plist" <<'PLIST'
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0"><dict>
        <key>Label</key><string>\(label)</string>
        <key>ProgramArguments</key><array><string>\(installedBundle)/Contents/MacOS/WeaveCoreServiceHost</string></array>
        <key>MachServices</key><dict><key>\(label)</key><true/></dict>
        <key>UserName</key><string>root</string>
        <key>RunAtLoad</key><true/>
        <key>KeepAlive</key><false/>
        <key>AbandonProcessGroup</key><false/>
        <key>ExitTimeOut</key><integer>5</integer>
        <key>ProcessType</key><string>Interactive</string>
        </dict></plist>
        PLIST
        chown root:wheel "$plist"
        chmod 644 "$plist"
        launchctl enable system/\(label)
        launchctl bootstrap system "$plist"
        """
    }

    package static func uninstallScript() -> String {
        """
        set -euf
        PATH=/usr/bin:/bin:/usr/sbin:/sbin
        \(stopService)
        \(liftBlock)
        record=\(quoted(storeDirectory + "/" + dnsRecordName))
        if test -f "$record"; then
          while IFS="$(printf '\\t')" read -r service servers; do
            if test "$(networksetup -getdnsservers "$service" 2>/dev/null)" = \(quoted(tunResolver)); then
              networksetup -setdnsservers "$service" $servers || true
            fi
          done < "$record"
        fi
        rm -f \(quoted(launchDaemon))
        rm -rf \(quoted(hostDirectory)) \(quoted(storeDirectory))
        """
    }

    /// Replacing or removing the service must not leave the Mac cut off.
    private static var liftBlock: String {
        """
        pfctl -a \(quoted(blockAnchor)) -F rules >/dev/null 2>&1 || true
        block=\(quoted(storeDirectory + "/" + blockRecordName))
        if test -f "$block"; then
          boot="$(sysctl -n kern.bootsessionuuid)"
          while IFS="$(printf '\\t')" read -r session token tunnel; do
            if test "$session" = "$boot" && test -n "$token"; then pfctl -X "$token" >/dev/null 2>&1 || true; fi
          done < "$block"
          rm -f "$block" "$block.pf"
        fi
        """
    }

    /// The host gets SIGTERM and restores the network before it exits.
    private static var stopService: String {
        let target = "system/" + BrokerIdentity.serviceName
        return """
        if launchctl print \(target) >/dev/null 2>&1; then
          launchctl bootout \(target) || true
          attempts=0
          while launchctl print \(target) >/dev/null 2>&1; do
            attempts=$((attempts + 1))
            test "$attempts" -lt 100
            sleep 0.1
          done
        fi
        """
    }

    static func quoted(_ value: String) -> String {
        "'" + value.replacingOccurrences(of: "'", with: "'\\''") + "'"
    }

    package static func appleScriptLiteral(_ value: String) -> String {
        "\"" + value.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    }

    private static func runAsAdministrator(_ script: String) async throws {
        let source = "do shell script \(appleScriptLiteral(script)) with administrator privileges"
        // Waits on the person typing the password, so there is no timeout.
        let result: (status: Int32, errors: String) = try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                let task = Process()
                let pipe = Pipe()
                task.executableURL = URL(fileURLWithPath: "/usr/bin/osascript")
                task.arguments = ["-e", source]
                task.standardOutput = FileHandle.nullDevice
                task.standardError = pipe
                do {
                    try task.run()
                    let data = pipe.fileHandleForReading.readDataToEndOfFile()
                    task.waitUntilExit()
                    continuation.resume(returning: (task.terminationStatus, String(decoding: data.suffix(400), as: UTF8.self)))
                } catch { continuation.resume(throwing: error) }
            }
        }
        guard result.status == 0 else {
            if result.errors.contains("(-128)") { throw Failure.cancelled }
            throw Failure.failed(result.errors.trimmingCharacters(in: .whitespacesAndNewlines))
        }
    }

    private static func uniqueIdentifier(_ bundle: URL) -> Data? {
        var code: SecStaticCode?
        var info: CFDictionary?
        guard SecStaticCodeCreateWithPath(bundle as CFURL, [], &code) == errSecSuccess, let code,
              SecCodeCopySigningInformation(code, [], &info) == errSecSuccess else { return nil }
        return (info as? [String: Any])?[kSecCodeInfoUnique as String] as? Data
    }
}
