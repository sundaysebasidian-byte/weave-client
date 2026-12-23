package io.weave.client.core.diagnostics

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** On a device because the JVM test classpath has no org.json. */
class LineMeasurementParsingTest {
    @Test fun latencyAndSpeedParse() {
        val latency = LatencyReport.parse(JSONObject("""{"chains":["n"],"samples":[{"setupMs":90,"rttMs":40},{"reason":"timeout"},{"reason":"new"}]}"""))
        assertEquals(40L, latency.medianMs)
        assertEquals(listOf(null, FailureReason.TIMEOUT, FailureReason.OTHER), latency.samples.map { it.reason })
        assertEquals(12.5, SpeedReport.parse(JSONObject("""{"chains":[],"mbps":12.5,"bytes":9,"elapsedMs":8}""")).mbps, 0.0)
        assertTrue(runCatching { SpeedReport.parse(JSONObject("{}")) }.isFailure)
    }

    @Test fun udpParses() {
        val result = UdpReport.parse(JSONObject("""{"chains":["DIRECT"],"supported":true,"udp":{"state":"ok","elapsedMs":9},
            "quic":{"state":"failed","elapsedMs":5000,"reason":"timeout"},"address":"192.0.2.1:40000","mapping":"same"}"""))
        assertEquals(UdpReport.Nat.CONE, result.nat)
        assertEquals(DiagnosisStep.State.OK, result.udp.state)
        assertEquals(FailureReason.TIMEOUT, result.quic.reason)
    }

    @Test fun tlsParsesAndKeepsUnknownProblems() {
        val result = TlsReport.parse(JSONObject("""{"chains":[],"version":"TLS 1.3","cipher":"C","alpn":"h2","problems":["expired","future code"],
            "certificates":[{"subject":"site.example","issuer":"Fixture CA","notBefore":1,"notAfter":2,"names":["site.example"],"nameCount":7}]}"""))
        assertEquals(listOf(TlsReport.Problem.EXPIRED, TlsReport.Problem.OTHER), result.problems)
        assertEquals(7, result.certificates.single().nameCount)
    }

    @Test fun pathParses() {
        val trace = TraceReport.parse(JSONObject("""{"address":"192.0.2.9","reached":false,"hops":[
            {"ttl":1,"address":"192.0.2.1","times":[1.5,0.5],"sent":3},{"ttl":2,"sent":3}]}"""))
        assertFalse(trace.reached)
        assertEquals(0.5, trace.hops[0].bestMs!!, 0.0)
        assertEquals(1, trace.hops[0].lost)
        assertNull(trace.hops[1].bestMs)
        assertNull(MtuReport.parse(JSONObject("""{"address":"192.0.2.9","link":1500}""")).pathMtu)
        assertEquals(1400, MtuReport.parse(JSONObject("""{"address":"192.0.2.9","link":1500,"path":1400}""")).pathMtu)
    }
}
