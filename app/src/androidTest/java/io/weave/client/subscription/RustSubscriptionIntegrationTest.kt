package io.weave.client.subscription

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class RustSubscriptionIntegrationTest {
    @Test fun foldedWholeDocumentUsesNativeWhenRequiredAndPreservesUtf8() {
        val decoded = "vmess://synthetic-线路-🙂\n".repeat(8_192)
        val folded = Base64.getEncoder().encodeToString(decoded.encodeToByteArray())
            .chunked(76).joinToString("\r\n")
        assertEquals(decoded, decodeWholeSubscriptionEnvelope(folded))
        if (InstrumentationRegistry.getArguments().getString("requireRustSubscription") == "true") {
            assertEquals(decoded, NativeSubscriptionEnvelope.tryDecode(folded.encodeToByteArray()))
            assertNull(NativeSubscriptionEnvelope.tryDecode("////".encodeToByteArray()))
            assertNull(NativeSubscriptionEnvelope.tryDecode("a!Invalid".encodeToByteArray()))
        }
    }
}
