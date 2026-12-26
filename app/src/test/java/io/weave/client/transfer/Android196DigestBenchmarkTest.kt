package io.weave.client.transfer

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class Android196DigestBenchmarkTest {
    @Test fun canonicalBackupDigest() {
        val entries = (0 until 2048).associate { "key-$it" to "内容-${it * 13}" }
        fun prior(): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun add(value: String) {
                val bytes = value.toByteArray()
                digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
                digest.update(bytes)
            }
            entries.toSortedMap().forEach { (name, value) ->
                add(name)
                add(value)
            }
            return Base64.getEncoder().encodeToString(digest.digest())
        }
        val expected = prior()
        val elapsed = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        repeat(60) { pass ->
            for (version in if (pass % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                var actual = ""
                val duration = measureNanoTime { actual = if (version == 0) prior() else contentDigest(entries) }
                assertEquals(expected, actual)
                if (pass >= 20) elapsed[version].add(duration)
            }
        }
        println("BUILD196 2048 entry digest prior/current median ns = ${elapsed.map { it.sorted()[20] }}")
    }
}
