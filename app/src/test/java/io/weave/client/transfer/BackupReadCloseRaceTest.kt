package io.weave.client.transfer

import java.io.ByteArrayInputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class BackupReadCloseRaceTest {
    @Test fun cancellationDuringTheExactLimitProbeWinsEvenWithOneFullChunk() {
        for (size in listOf(4096, 4097)) {
            var cancelled = false
            val input = object : ByteArrayInputStream(ByteArray(size)) {
                override fun read(): Int = super.read().also { cancelled = true }
            }
            val marker = CancellationException("fixture")
            val stopped = assertThrows(CancellationException::class.java) {
                BackupFileReader.read(input, 4096) { if (cancelled) throw marker }
            }
            assertSame(marker, stopped)
        }
    }
}
