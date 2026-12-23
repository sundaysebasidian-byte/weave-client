package io.weave.client.subscription

import io.weave.client.domain.SubscriptionQuota
import java.time.ZonedDateTime
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubscriptionDataContinuityTest {
    private val parser = SubscriptionPayloadParser()
    private val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = {
        error("Fixture must stay local")
    }), parser)

    @Test fun utf8SignatureDoesNotTurnSharedSubscriptionLinksIntoInlineNodes() {
        val url = "https://example.invalid/export?q=A+B%2BC"
        val text = " \uFEFF  $url#Desk"
        val expected = ExternalImport.Remote(url, "example.invalid", "Desk")
        assertEquals(expected, ExternalImportParser.fromLink(text))
        assertEquals(expected, ExternalImportParser.fromSharedText(text))
        assertEquals(expected, ExternalImportParser.fromSharedText("Share\n$text"))
        assertEquals(null, ExternalImportParser.fromSharedText("\uFEFF "))
    }

    @Test fun signedNodeSectionKeepsItsOwnDocumentInsteadOfAnIncidentalStatusUrl() {
        val raw = "\uFEFFproxies: [{name: Desk, type: http}]\nstatus: >-\n  https://example.invalid/status"
        val inline = ExternalImportParser.fromSharedText(raw)
        assertTrue(inline is ExternalImport.Inline)
        assertEquals("Desk", parser.parse((inline as ExternalImport.Inline).text).nodes.single().name)
    }

    @Test fun pastedAndScannedLinksAgreeOnTheSignatureAndPreserveTheSchemePolicy() {
        val qr = QrSubscriptionDecoder()
        val wrapped = "\uFEFFweave://import?url=https%3A%2F%2Fexample.invalid%2Fsub%3Fx%3DA%2BB"
        assertTrue(qr.isRemoteLink(wrapped))
        assertEquals(QrSubscriptionInput.RemoteUrl("https://example.invalid/sub?x=A+B"), qr.decode(wrapped))
        assertThrows(SubscriptionImportException::class.java) { qr.decode("\uFEFFhttp://example.invalid/sub") }
        assertThrows(IllegalArgumentException::class.java) { qr.decode("\uFEFF ") }
        assertEquals(QrSubscriptionInput.InlinePayload("inline\uFEFFtag"), qr.decode("inline\uFEFFtag"))
    }

    @Test fun qrDiagnosticsDoNotEchoScanText() {
        val qr = QrSubscriptionDecoder()
        for (input in listOf("https://example.invalid/private-fixture", "private-fixture")) {
            assertFalse(qr.decode(input).toString().contains("private-fixture"))
        }
    }

    @Test fun missingInlineProviderDoesNotLookLikeSuccessfulPartialRefresh() = runBlocking<Unit> {
        for (payload in listOf("", ", payload: null", ", payload: []")) {
            val product = "proxies: [{name: Desk, type: http}]\nproxy-providers:\n  extra: {type: inline" + payload + "}"
            assertThrowsSuspending(SubscriptionImportException::class.java) {
                pipeline.prepare(product, "local://fixture")
            }
        }
    }

    @Test fun malformedOverrideCannotSilentlyEraseUserLabels() = runBlocking<Unit> {
        val profile = "proxy-providers:\n  extra: {type: inline, payload: [{name: Desk, type: http}], override: 'West'}"
        assertThrowsSuspending(SubscriptionImportException::class.java) { pipeline.prepare(profile, "local://fixture") }
        val valid = profile.replace("'West'", "{additional-prefix: 'West '}")
        assertEquals("West Desk", pipeline.prepare(valid, "local://fixture").second.nodes.single().name)
    }

    @Test fun estimateCannotExtendPastTheComingMidnightReset() {
        val now = ZonedDateTime.parse("2026-12-31T23:30:00Z")
        assertNull(QuotaCycle.forecast(1, SubscriptionQuota(99, 100, null), now)!!.daysRemaining)
        assertEquals(0, QuotaCycle.forecast(1, SubscriptionQuota(9999, 10000, null), now)!!.daysRemaining)
    }

    @Test fun daysUntilResetUseActualElapsedTimeAcrossClockChanges() {
        val spring = ZonedDateTime.parse("2026-03-08T00:00:00-05:00[America/New_York]")
        val fall = ZonedDateTime.parse("2026-11-01T00:00:00-04:00[America/New_York]")
        // Time since prior reset is 27 and 30 full days respectively.
        assertNull(QuotaCycle.forecast(9, SubscriptionQuota(27, 28, null), spring)!!.daysRemaining)
        assertEquals(1, QuotaCycle.forecast(2, SubscriptionQuota(7200, 7445, null), fall)!!.daysRemaining)
    }

    @Test fun offlinePreparationRetainsUnicodeNamesTypesAndCountsThroughEnvelopes() = runBlocking<Unit> {
        val plain = listOf("http://example.invalid:80#Desk+One", "socks5://example.invalid:1080#A%20B").joinToString("\n")
        val json = """{"outbounds":[{"type":"http","tag":"Desk","server":"example.invalid","server_port":80}]}"""
        for (data in listOf(plain, json)) {
            val expected = pipeline.prepareOffline(data)
            val encoded = Base64.getEncoder().encodeToString(("\uFEFF  " + data).toByteArray())
            assertEquals(expected, pipeline.prepareOffline(encoded.chunked(12).joinToString("\r\n")))
            // Some panels encode twice. Anything deeper is not a subscription.
            fun again(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())
            assertEquals(expected, pipeline.prepareOffline(again(encoded)))
            assertThrowsSuspending(SubscriptionImportException::class.java) { pipeline.prepareOffline(again(again(encoded))) }
        }
    }
}
