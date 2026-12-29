package io.weave.client.subscription
import org.junit.Assert.*
import org.junit.Test
class SubscriptionWhitespaceCompactionTest {
 @Test fun preservesEveryCodeUnitAndCompactIdentity() {
   val compact="YWJj".repeat(16384)
   assertSame(compact, compact.withoutSubscriptionWhitespace())
   assertSame("", "".withoutSubscriptionWhitespace())
   val chars=CharArray(65536){it.toChar()}.concatToString()
   for (s in listOf(chars,chars.reversed()," ".repeat(65536),compact.take(4095)+" ",compact.take(4096)+" ",compact.chunked(76).joinToString("\r\n"),"\uD800"+compact+"\uFEFF\u2003\uFFFF")) {
     assertEquals(s.filterNot(Char::isWhitespace),s.withoutSubscriptionWhitespace())
   }
 }
 @Test fun exactFoldedEnvelopeDecodingAndInvalidBoundary() {
   val text="ss://aes-128-gcm:secret@example.test:443#测试"
   val encoded=java.util.Base64.getEncoder().encodeToString(text.repeat(500).toByteArray())
   val folded=encoded.chunked(76).joinToString("\u2007\r\n")
   val restored=folded.withoutSubscriptionWhitespace()
   assertEquals(encoded,restored)
   assertEquals(text.repeat(500),String(java.util.Base64.getDecoder().decode(restored),Charsets.UTF_8))
   val bad=folded+"!"
   assertEquals(encoded+"!",bad.withoutSubscriptionWhitespace())
   assertThrows(IllegalArgumentException::class.java) { java.util.Base64.getDecoder().decode(bad.withoutSubscriptionWhitespace()) }
 }
}
