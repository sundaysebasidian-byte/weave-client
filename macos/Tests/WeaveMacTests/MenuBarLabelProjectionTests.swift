import Foundation
import Testing
@testable import WeaveMac

struct MenuBarLabelProjectionTests {
    @Test func renderedNativeLabelMatchesTheFullPolicyAcrossAllInputs() {
        let states: [MacConnectionState] = [.stopped, .starting, .stopping, .tun, .localProxy, .failed]
        let latencies: [ExitLatency] = [.unknown, .measuring, .failed, .milliseconds(0), .milliseconds(180)]
        for state in states {
            for latency in latencies {
                for preparing in [false, true] {
                    for locked in [false, true] {
                        for language in [WeaveLanguage.en, .ar] {
                            let projected = MenuBarLabelPresentation(state: state, latency: latency,
                                preparing: preparing, locked: locked, language: language)
                            for policyBusy in [false, true] {
                                for selectionMissing in [false, true] {
                                    let original = ConnectionPresentation(state: state, latency: latency,
                                        preparing: preparing, ownsSession: state.isConnected,
                                        managerBusy: policyBusy, locked: locked,
                                        vaultLoaded: !policyBusy, coreAvailable: !policyBusy,
                                        nodeCacheLoading: policyBusy, hasSubscription: !selectionMissing,
                                        selectionIssue: selectionMissing ? "fixture unavailable" : nil)
                                    let symbol = locked ? "lock.fill" : original.state.isConnected
                                      ? "point.3.filled.connected.trianglepath.dotted" : "point.3.connected.trianglepath.dotted"
                                    #expect(projected.headline == (locked ? nil : original.headline))
                                    #expect(projected.language == (locked ? nil : language))
                                    #expect(projected.systemImage == symbol)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    @Test func samePixelsAndAccessibilityHeadlineDoNotRepublishIrrelevantDifferences() {
        let left = MenuBarLabelPresentation(state: .tun, latency: .milliseconds(20), preparing: false,
                                             locked: false, language: .en)
        let right = MenuBarLabelPresentation(state: .localProxy, latency: .milliseconds(180), preparing: false,
                                              locked: false, language: .en)
        #expect(left == right)
        #expect(left != MenuBarLabelPresentation(state: .tun, latency: .failed, preparing: false,
                                                  locked: false, language: .en))
        #expect(left != MenuBarLabelPresentation(state: .tun, latency: .milliseconds(20), preparing: false,
                                                  locked: false, language: .ar))
        #expect(MenuBarLabelPresentation(state: .stopped, latency: .unknown, preparing: false,
                                           locked: true, language: .en) ==
                MenuBarLabelPresentation(state: .tun, latency: .failed, preparing: true,
                                           locked: true, language: .ar))
    }
}
