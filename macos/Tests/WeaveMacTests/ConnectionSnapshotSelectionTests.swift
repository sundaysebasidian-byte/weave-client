import Foundation
import Testing
import WeaveCoreBroker
import WeaveCoreRuntime

struct ConnectionSnapshotSelectionTests {
    private struct Row {
        let id: String
        let up: UInt64
        let down: UInt64
        var total: UInt64 {
            let sum = up.addingReportingOverflow(down)
            return sum.overflow ? UInt64.max : sum.partialValue
        }
        var json: String {
            """
            {"id":"\(id)","metadata":{"network":"tcp","destinationIP":"192.0.2.1","destinationPort":"443","host":"fixture.invalid","processPath":"/fixture/app"},"upload":\(up),"download":\(down),"start":"2026-01-01T00:00:00.123456Z","chains":["Test exit"],"rule":"DOMAIN","rulePayload":"fixture.invalid"}
            """
        }
    }

    private func input(_ rows: [String]) -> Data {
        Data(("{\"uploadTotal\":42000,\"downloadTotal\":51000,\"connections\":[" + rows.joined(separator: ",") + "]}").utf8)
    }

    @Test func boundedSelectionMatchesStableOriginalIncludingSaturatedTies() throws {
        let counts = [0, 1, 199, 200, 201, 3200]
        for count in counts {
            let rows = (0..<count).map { index in
                let a: UInt64 = index % 127 == 0 ? .max : UInt64((index * 89) % 41) * 1024
                let b = UInt64(index % 7) * 4096
                return Row(id: "fixture-\(index)", up: a, down: b)
            }
            for ordered in [rows, Array(rows.reversed())] {
                let expected = ordered.sorted { $0.total > $1.total }.prefix(CoreConnection.maxCount)
                let result = try CoreTelemetry.parseSnapshot(input(ordered.map(\.json)))
                #expect(result.upload == 42000 && result.download == 51000)
                #expect(result.connections.map(\.id) == expected.map(\.id))
                #expect(result.connections.map(\.upload) == expected.map(\.up))
                #expect(result.connections.map(\.download) == expected.map(\.down))
                #expect(result.connections.allSatisfy {
                    $0.host == "fixture.invalid" && $0.port == 443 && $0.network == "tcp" &&
                    $0.process == "/fixture/app" && $0.exit == "Test exit" &&
                    $0.rule == "DOMAIN fixture.invalid" && $0.started == 1767225600
                })
            }
        }
    }

    @Test func malformedLowRankConnectionIsNotSilentlyDropped() {
        let valid = (0..<240).map { Row(id: "fixture-\($0)", up: 100, down: 100).json }
        let malformed = #"{"id":"malformed","upload":0,"download":0}"#
        #expect(throws: (any Error).self) { try CoreTelemetry.parseSnapshot(input(valid + [malformed])) }
    }

    @Test func absentNullAndEmptyConnectionsKeepCumulativeTotals() throws {
        for json in [#"{"uploadTotal":7,"downloadTotal":9}"#,
                     #"{"uploadTotal":7,"downloadTotal":9,"connections":null}"#,
                     #"{"uploadTotal":7,"downloadTotal":9,"connections":[]}"#] {
            let result = try CoreTelemetry.parseSnapshot(Data(json.utf8))
            #expect(result.connections.isEmpty && result.upload == 7 && result.download == 9)
        }
        let unknown = try CoreTelemetry.parseSnapshot(Data(#"{"connections":[{"id":"zero","metadata":{}}]}"#.utf8))
        #expect(unknown.upload == nil && unknown.download == nil)
        #expect(unknown.connections.first?.upload == 0 && unknown.connections.first?.download == 0)
    }
}
