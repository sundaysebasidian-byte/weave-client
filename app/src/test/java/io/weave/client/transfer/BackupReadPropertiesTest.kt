package io.weave.client.transfer

import java.io.ByteArrayInputStream
import java.util.concurrent.CancellationException
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class BackupReadPropertiesTest {
    @Test fun anyCancellationCheckpointStopsTheReadIncludingFinalAssembly() {
        val random = Random(230)
        for (size in listOf(0,1,4095,4096,4097,8193,65000,65536,65537,196613)) {
            val input = random.nextBytes(size)
            var checks = 0
            assertArrayEquals(input, BackupFileReader.read(ByteArrayInputStream(input), size + 1) { checks++ })
            assertTrue(checks > 0)
            for (cut in 1..checks) {
                val marker = CancellationException("size=$size checkpoint=$cut")
                var calls = 0
                val thrown = assertThrows(CancellationException::class.java) {
                    BackupFileReader.read(ByteArrayInputStream(input), size + 1) {
                        if (++calls == cut) throw marker
                    }
                }
                assertSame(marker, thrown)
                assertEquals(cut, calls)
            }
        }
    }

    @Test fun callerStreamFragmentationCannotDropRepeatOrReorderBytes() {
        val r = Random(30634)
        repeat(180) {
            val bytes = r.nextBytes(r.nextInt(90000))
            val block = r.nextInt(1,4097)
            val input = object : ByteArrayInputStream(bytes) {
                override fun read(dst: ByteArray, off: Int, len: Int) = super.read(dst, off, minOf(block, len))
            }
            assertArrayEquals(bytes, BackupFileReader.read(input, bytes.size))
        }
    }

    @Test fun oversizedBackupNeverReadsPastTheFirstOverflowByte() {
        val random = Random(754)
        for (limit in listOf(0, 1, 4095, 4096, 4097, 65535, 65536, 65537)) {
            for (delta in listOf(-1, 0, 1, 37, 509)) for (block in listOf(1, 127, 4096)) {
                val bytes = random.nextBytes((limit + delta).coerceAtLeast(0))
                var consumed = 0
                var calls = 0
                val input = object : ByteArrayInputStream(bytes) {
                    override fun read(dst: ByteArray, off: Int, len: Int): Int {
                        if (++calls % 9 == 0) return 0 // The platform can return a temporarily empty read.
                        return super.read(dst, off, minOf(block, len)).also { if (it > 0) consumed += it }
                    }
                    override fun read(): Int = super.read().also { if (it >= 0) consumed++ }
                }
                if (bytes.size <= limit) assertArrayEquals(bytes, BackupFileReader.read(input, limit))
                else {
                    val rejected = assertThrows(IllegalStateException::class.java) { BackupFileReader.read(input, limit) }
                    assertEquals("备份文件过大", rejected.message)
                }
                assertEquals("limit=$limit block=$block size=${bytes.size}", minOf(bytes.size, limit + 1), consumed)
            }
        }
    }
}
