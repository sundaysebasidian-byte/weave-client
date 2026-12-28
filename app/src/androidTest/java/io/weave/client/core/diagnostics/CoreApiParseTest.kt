package io.weave.client.core.diagnostics

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoreApiParseTest {
    @Test fun leavesDestinationEmptyWhenOnlyThePortIsKnown() {
        val json = JSONObject("""{"connections":[{"id":"x","metadata":{"destinationPort":"443"}}]}""")
        assertEquals("", CoreApi.parseConnections(json).connections.single().destination)
    }

    @Test fun ignoresDuplicateIdsAndNullFieldsWithoutLosingValidNumericPort() {
        val json = JSONObject("""
            {"uploadTotal":-1,"connections":[
              {"id":null},
              {"id":"same","upload":-3,"chains":[null,42,"PROXY"],"metadata":{
                "host":null,"destinationIP":"192.0.2.1","destinationPort":443,"process":null}},
              {"id":"same","metadata":{"host":"duplicate.example"}}
            ]}
        """.trimIndent())
        val snapshot = CoreApi.parseConnections(json)
        assertEquals(0L, snapshot.uploadTotal)
        val row = snapshot.connections.single()
        assertEquals("192.0.2.1:443", row.destination)
        assertEquals(listOf("PROXY"), row.chain)
        assertEquals("", row.process)
        assertEquals(0L, row.uploadBytes)
    }

    @Test fun parsesTheControllerConnectionTable() {
        val json = JSONObject(
            """
            {"uploadTotal":10,"downloadTotal":20,"connections":[
              {"id":"4f1c-aa","upload":1,"download":2,"start":"2026-01-01T00:00:00Z","rule":"RULE-SET","rulePayload":"weave_rs_x",
               "chains":["weave:abc:Tokyo","DEFAULT"],"metadata":{"network":"tcp","host":"example.com","destinationPort":"443","uid":10123,"process":""}},
              {"id":"bad id with spaces","metadata":{}}
            ]}
            """.trimIndent(),
        )
        val snapshot = CoreApi.parseConnections(json)
        assertEquals(10L, snapshot.uploadTotal)
        val connection = snapshot.connections.single()
        assertEquals("example.com:443", connection.destination)
        assertEquals("RULE-SET · weave_rs_x", connection.rule)
        assertEquals(10123, connection.uid)
        assertEquals(listOf("weave:abc:Tokyo", "DEFAULT"), connection.chain)
    }

    @Test fun reportsTruncationWithoutParsingPastTheDisplayedLimit() {
        fun snapshot(n: Int): CoreConnectionsSnapshot {
            val items = org.json.JSONArray()
            repeat(n) { items.put(JSONObject().put("id", "row-$it")) }
            return CoreApi.parseConnections(JSONObject().put("connections", items))
        }
        assertEquals(0, snapshot(500).uninspected)
        val big = snapshot(620)
        assertEquals(500, big.connections.size)
        assertEquals("row-499", big.connections.last().id)
        assertEquals(120, big.uninspected)
    }


    @Test fun controllerInvalidCounterIsMissingNotANewBaseline() {
        val text = """{"apps":[{"uid":1,"counted":-1,"refused":0,"blocked":false},{"uid":2,"counted":100,"refused":0,"blocked":false},{"uid":3,"counted":"100","refused":0,"blocked":false}]}"""
        assertEquals(mapOf(2 to 100L), io.weave.client.core.control.CoreControlStatus.parse(text).counted)
    }

    @Test fun appCloseSnapshotRejectsConflictingDuplicateIdsButKeepsExactPositiveDuplicates() {
        val start = "2026-01-01T00:00:00Z"
        fun row(id: String, uid: Int, port: Int = 443) = JSONObject().put("id", id).put("start", start)
            .put("metadata", JSONObject().put("uid", uid).put("network", "tcp").put("destinationPort", port))
        val rows = org.json.JSONArray().put(row("bad", 10123)).put(row("bad", 10124))
            .put(row("same", 10123)).put(row("same", 10123))
            .put(row("changed", 10123)).put(row("changed", 10123, 80))
            .put(row("unknown", 10123)).put(row("unknown", -1))
        val json = JSONObject().put("connections", rows)
        assertEquals(listOf("bad", "same", "changed", "unknown"), CoreApi.parseConnections(json).connections.map { it.id })
        val owner = CoreApi.parseConnections(json, owner = 10123)
        assertEquals(listOf("same"), owner.connections.map { it.id })
        assertEquals(6, owner.uninspected)
    }

    @Test fun destructiveOwnerUidNeverCoercesTextFractionOrOutOfRangeNumber() {
        val start = "2026-01-01T00:00:00Z"
        fun row(id: String, uid: Any) = JSONObject().put("id", id).put("start", start)
            .put("metadata", JSONObject().put("uid", uid).put("network", "tcp").put("destinationPort", 443))
        val rows = org.json.JSONArray()
            .put(row("fraction", 10123)).put(row("fraction", 10123.5))
            .put(row("text", 10123)).put(row("text", "10123"))
            .put(row("large", 10123)).put(row("large", 4294977419L))
            .put(row("unique-text", "10123"))
            .put(row("valid-long", 10123L))
        val json = JSONObject().put("connections", rows)
        val owner = CoreApi.parseConnections(json, owner = 10123) { _, _, _, _ ->
            error("malformed UID cannot trigger fallback owner lookup")
        }
        assertEquals(listOf("valid-long"), owner.connections.map { it.id })
        assertEquals(7, owner.uninspected)
        assertEquals(listOf("fraction", "text", "large", "unique-text", "valid-long"),
            CoreApi.parseConnections(json).connections.map { it.id })
    }

    @Test fun fakeOwnerCacheCannotBypassCurrentFrameEligibility() = kotlinx.coroutines.runBlocking {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        val cache = ConnectionOwnerCache()
        val start = "2026-01-01T00:00:00Z"
        val time = java.time.Instant.parse(start).toEpochMilli()
        val answer = RecordedQuery(1, time - 1, 0, "example.com", "A", RecordedQuery.Source.FAKE_IP,
            "", "", listOf("198.18.0.10"), RecordedQuery.Outcome.ANSWERED, null)
        cache.requestAnswers()
        cache.loadAnswers { NetworkRecord(true, queries = listOf(answer)) }
        var vpn = true
        var lookups = 0
        fun data(mode: String = "fake-ip", sourcePort: Int = 41000) = JSONObject().put("type", "Tun")
            .put("network", "tcp").put("dnsMode", mode).put("sourceIP", "192.0.2.1")
            .put("sourcePort", sourcePort).put("host", "example.com").put("destinationIP", "192.0.2.2")
            .put("destinationPort", 443)
        fun rows(vararg objects: JSONObject) = org.json.JSONArray().apply {
            objects.forEach { put(JSONObject().put("metadata", it)) }
        }
        val initial = data()
        val context = coroutineContext
        fun reader() = cache.reader(context, all = true, currentVpn = { vpn }, budget = FakeOwnerBudget { 0L }) { _, source, _ ->
            lookups++
            if (source.port == 41001) 10124 else 10123
        }
        assertEquals(10123, reader()("a", start, initial, rows(initial)))
        assertEquals(1, lookups)
        val ambiguous = reader()
        assertEquals(0, ambiguous("a", start, initial, rows(initial, data())))
        assertEquals(0, ambiguous("b", start, data(), rows(initial, data())))
        assertEquals(0, reader()("a", start, data("normal"), rows(data("normal"))))
        assertEquals(0, reader()("a", start, data("future-mode"), rows(data("future-mode"))))
        val persistentReader = reader()
        assertEquals(10123, persistentReader("a", start, initial, rows(initial)))
        vpn = false
        assertEquals(0, persistentReader("a", start, initial, rows(initial)))
        assertEquals(0, reader()("a", start, initial, rows(initial)))
        assertEquals(1, lookups)
        vpn = true
        val moved = data(sourcePort = 41001)
        assertEquals(10124, reader()("a", start, moved, rows(moved)))
        assertEquals(2, lookups)
    }

}
