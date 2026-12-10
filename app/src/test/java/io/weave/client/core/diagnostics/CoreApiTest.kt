package io.weave.client.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import java.io.IOException
import org.junit.Assert.assertTrue
import org.junit.Test

/** Connection parsing uses org.json, which is only a stub in local unit tests; see androidTest. */
class CoreApiTest {
    @Test fun `log redaction masks addresses and credentials`() {
        val redacted = LogRedactor.redact("dial 203.0.113.9:443 via https://sub.example/api?token=abc password=hunter2 2001:db8::1")
        assertTrue(redacted, "203.0.x.x" in redacted)
        assertTrue(redacted, "token=abc" !in redacted)
        assertTrue(redacted, "hunter2" !in redacted)
        assertTrue(redacted, "2001:db8" !in redacted)
    }

    @Test fun `log redaction removes URL user info and authorization values`() {
        val redacted = LogRedactor.redact("HTTPS://name:fixture@example.test/path?q=x Authorization: Bearer token-test")
        assertEquals("HTTPS://example.test/path?… Authorization: Bearer [redacted]", redacted)
        val ordinary = "listener started"
        assertSame(ordinary, LogRedactor.redact(ordinary))
    }

    @Test fun `single markers do not disable other applicable log redactions`() {
        assertEquals("password=[redacted]", LogRedactor.redact("password=fixture"))
        assertEquals("192.0.x.x", LogRedactor.redact("192.0.2.1"))
        assertEquals("upstream [ipv6]", LogRedactor.redact("upstream 2001:db8::1"))
        assertEquals("authorization: bearer [redacted]", LogRedactor.redact("authorization: bearer dummy"))
        assertEquals("https://hostname/path?…", LogRedactor.redact("https://hostname/path#fixture"))
        assertEquals("https://hostname/path", LogRedactor.redact("https://dummy@hostname/path"))
    }

    @Test fun `common controller reader validates exact status and accepts an empty delete reply`() {
        fun read(response: String, allowed: IntRange = 200..299) =
            readControllerResponse(response.byteInputStream(), 1024, allowed)
        assertEquals("", read("HTTP/1.1 204 No Content\r\n\r\n"))
        assertEquals("{}", read("HTTP/1.0 200 OK\r\n\r\n{}", 200..200))
        for (response in listOf("HTTP/1.1 2000 bad\r\n\r\n", "HTTP/1.0 200 OK", "HTTP/1.0 206 Partial\r\n\r\n{}")) {
            assertThrows(IOException::class.java) { read(response, 200..200) }
        }
    }

    @Test fun `timestamps are not mistaken for IPv6 addresses`() {
        val line = "2026-01-01T00:00:00Z connected"
        assertTrue(LogRedactor.redact(line) == line)
    }

    @Test fun `log redaction prechecks never skip a pattern that can match`() {
        assertEquals("[TCP] 198.18.x.x:43210 --> www.example.com:443 match DomainSuffix(example.com)",
            LogRedactor.redact("[TCP] 198.18.0.1:43210 --> www.example.com:443 match DomainSuffix(example.com)"))
        assertEquals("[TCP] [[ipv6]]:55222 --> [[ipv6]]:443", LogRedactor.redact("[TCP] [fd00::1]:55222 --> [2001:db8::1]:443"))
        assertEquals("AUTHORIZATION : basic [redacted] end", LogRedactor.redact("AUTHORIZATION : basic dXNlcg== end"))
        assertEquals("TOKEN=[redacted] Passwd=[redacted]", LogRedactor.redact("TOKEN=abc Passwd=def"))
        assertEquals("[ipv6] [ipv6]", LogRedactor.redact("ab:cd:ef dead:beef::1"))
        val hostOnly = "match DomainSuffix(service.example.org) using Proxy"
        assertSame(hostOnly, LogRedactor.redact(hostOnly))
    }

    @Test fun `connection ids accept exactly what the id pattern accepts`() {
        val samples = listOf("", "a", "A-z-0-9", "x".repeat(64), "x".repeat(65), "a b", "a_b", "é", "abc\n", "-", "0123-abcd-EF")
        for (id in samples) assertEquals(id, CoreApi.ID.matches(id), CoreApi.isConnectionId(id))
        val alphabet = "aZ09-_ .é"
        val random = java.util.Random(5)
        repeat(20_000) {
            val id = String(CharArray(random.nextInt(70)) { alphabet[random.nextInt(alphabet.length)] })
            assertEquals(id, CoreApi.ID.matches(id), CoreApi.isConnectionId(id))
        }
    }
}
