package io.weave.client.core.diagnostics

import org.json.JSONObject
import org.json.JSONArray
import io.weave.client.ui.timedMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** On a device because the JVM test classpath has no org.json. */
class NetworkRecordsParsingTest {
    private val sample = """{"enabled":true,"started":1,"requests":[
        {"seq":3,"at":1000,"durationMs":900,"dialMs":80,"network":"tcp","host":"secret-site.example","port":443,"uid":10123,
         "process":"com.secret.app","rule":"DomainSuffix","payload":"secret-rule.example","chains":["secret-node","Auto"],"upload":517,"download":0,"outcome":"closed"},
        {"seq":2,"at":900,"durationMs":5000,"dialMs":5000,"network":"tcp","host":"2001:db8::1","port":443,"uid":0,
         "rule":"Match","chains":["DIRECT"],"upload":0,"download":0,"outcome":"failed","reason":"timeout"},
        {"seq":2,"outcome":"failed"},{"seq":1,"network":"udp","host":"a.example","port":53,"upload":9,"outcome":"closed"}],
        "queries":[
        {"seq":5,"at":1,"elapsedMs":30,"name":"Secret-Site.example","type":"A","source":"upstream","server":"https://secret-dns.example/dns-query",
         "transport":"DoH","answers":["192.0.2.7"],"outcome":"answered"},
        {"seq":4,"name":"gone.example","type":"A","source":"upstream","transport":"secret-transport","outcome":"empty","reason":"nxdomain"},
        {"seq":6,"name":"new.example","source":"cache","outcome":"failed","reason":"a new code"}]}"""

    private val record = NetworkRecord.parse(JSONObject(sample))

    @Test fun parsesRowsAndKeepsUnknownReasonsVisible() {
        assertTrue(record.enabled)
        assertEquals(listOf(3L, 2L, 1L), record.requests.map { it.seq })
        assertEquals("[2001:db8::1]:443", record.requests[1].destination)
        assertEquals(FailureReason.TIMEOUT, record.requests[1].reason)
        assertEquals(FailureReason.NXDOMAIN, record.queries[1].reason)
        assertEquals(FailureReason.OTHER, record.queries[2].reason)
    }

    @Test fun ruleUsageParses() {
        val usage = RuleUsage.parse(JSONObject("""{"total":3,"usedTotal":1,
            "used":[{"index":0,"type":"UID","payload":"10123","proxy":"P","hits":4,"hitAt":9,"checked":true}],
            "unused":[{"index":1,"type":"Match","payload":"","proxy":"DIRECT","hits":0,"checked":false}]}"""))
        assertEquals("UID · 10123", usage.used.single().label)
        assertFalse(usage.unused.single().checked)
    }

    @Test fun diagnosisParses() {
        val result = ConnectionDiagnosis.parse(JSONObject("""{"exit":"proxy","dns":{"state":"skipped"},"node":{"state":"ok","elapsedMs":7},
            "target":{"state":"failed","elapsedMs":6000,"reason":"timeout"},"verified":false,"rule":"Match","payload":"","chains":["n","g"]}"""), true)
        assertEquals(ConnectionDiagnosis.Verdict.TARGET, result.verdict)
        assertEquals(DiagnosisStep(DiagnosisStep.State.FAILED, 6000, FailureReason.TIMEOUT), result.target)
        assertEquals(listOf("n", "g"), result.chain)
        assertTrue(runCatching { ConnectionDiagnosis.parse(JSONObject("{}"), true) }.isFailure)
    }
    @Test fun unknownDnsSourceNeverInventsUpstreamTimingOrTransportEvidence() {
        val json = JSONObject("""{"enabled":true,"queries":[
          {"seq":1,"source":"upstream","transport":"DoH","elapsedMs":25,"outcome":"answered"},
          {"seq":2,"source":"cache","transport":"DoH","elapsedMs":91,"outcome":"answered"},
          {"seq":3,"source":"fakeip","transport":"DoH","elapsedMs":92,"outcome":"answered"},
          {"seq":4,"source":"hosts","transport":"DoH","elapsedMs":93,"outcome":"answered"},
          {"seq":5,"source":"future-local","transport":"DoH","elapsedMs":94,"outcome":"answered"},
          {"seq":6,"transport":"DoH","elapsedMs":95,"outcome":"answered"},
          {"seq":7,"source":null,"transport":"DoH","elapsedMs":96,"outcome":"answered"},
          {"seq":8,"source":4,"transport":"DoH","elapsedMs":97,"outcome":"answered"},
          {"seq":9,"source":false,"transport":"DoH","elapsedMs":98,"outcome":"answered"},
          {"seq":10,"source":"UPSTREAM","transport":"DoH","elapsedMs":99,"outcome":"answered"}]}""")
        val parsed = NetworkRecord.parse(json)
        assertEquals(listOf("UPSTREAM", "CACHE", "FAKE_IP", "HOSTS") + List(6) { "UNKNOWN" },
            parsed.queries.map { it.source.name })
        assertEquals(listOf<Long?>(25L) + List<Long?>(9) { null }, parsed.queries.map { it.timedMs })
        val report = NetworkReport.build("0.8.39", "abcdef", 36, true, parsed, null, null)
        assertTrue(report, "unknown=6; upstream=1" in report)
        assertTrue(report, "dns_doh count=1 p50=25 p95=25" in report)
        assertFalse(report, "future-local" in report)
    }
    @Test fun malformedMatchingFlowCannotProveProxy() {
        fun row(ip: String) = JSONObject().put("metadata", JSONObject().put("type", "Tun")
            .put("network", "tcp").put("sourcePort", 1234).put("destinationPort", 443)
            .put("destinationIP", ip)).put("chains", JSONArray().put("weave:example"))
        val destination = requireNotNull(numericControllerAddress("::1"))
        assertTrue(PrivateCoreConnections.proxyFlow(JSONArray().put(row("0:0:0:0:0:0:0:1")), 1234, destination, 443))
        assertFalse(PrivateCoreConnections.proxyFlow(JSONArray().put(row("2001:::1")).put(row("::1")), 1234, destination, 443))
        assertFalse(PrivateCoreConnections.proxyFlow(JSONArray().put(row("::1")).put(row("::1")), 1234, destination, 443))
    }
}
