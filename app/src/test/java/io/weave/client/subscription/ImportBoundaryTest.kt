package io.weave.client.subscription

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ImportBoundaryTest {
    @Test fun oversizedProviderIsReadOnlyOneBytePastTheLimit() {
        for (cap in listOf(0, 1, 8191, 8192, 8200)) {
            val bytes = ByteArray(cap + 20_000)
            val input = ByteArrayInputStream(bytes)
            assertThrows(SubscriptionImportException::class.java) { LocalSubscriptionReader(cap).read(input) }
            assertEquals(cap + 1, bytes.size - input.available())
        }
        assertEquals("abc", LocalSubscriptionReader(Int.MAX_VALUE).read("abc".byteInputStream()))
    }

    @Test fun integersAndExponentsHaveTheSameFiniteRange() {
        fun read(number: String) = BoundedJsonReader.parseObject("{\"value\":$number}")["value"]
        for (sign in listOf("", "-")) {
            val outside = sign + "9".repeat(310)
            assertThrows(SubscriptionImportException::class.java) { read(outside) }
            assertThrows(SubscriptionImportException::class.java) { read(outside + ".0") }
            assertThrows(SubscriptionImportException::class.java) { read(sign + "1e310") }
            assertEquals((sign + "9".repeat(30)).toDouble(), read(sign + "9".repeat(30)))
        }
        assertEquals(Long.MAX_VALUE, read(Long.MAX_VALUE.toString()))
        assertEquals(Long.MIN_VALUE, read(Long.MIN_VALUE.toString()))
    }
}
