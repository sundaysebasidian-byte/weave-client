package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

class TargetedProviderTest {
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> entries.forEach { (name, value) -> zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry() } }
    }.toByteArray()
    private fun group(id: String = "one", options: String = "") = """{"groupid":"$id","remark":"Synthetic","servers":[{"type":"socks","tag":"Fixture","server":"127.0.0.1","server_port":1080$options}]}"""
    private fun backup(items: String): ByteArray = zip("karing_subscribe.json" to "{\"items\":[$items]}".toByteArray())

    @Test fun zeroLengthProviderBulkReadDoesNotSpinInsideZipAndRespectsCancellation() {
        val bytes = backup(group())
        fun provider(onZero: () -> Unit) = object : java.io.ByteArrayInputStream(bytes) {
            var zeros = 0
            var singles = 0
            var closed = false
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (++zeros > bytes.size + 8) error("archive reader spun without progress")
                onZero()
                return 0
            }
            override fun read(): Int { singles++; return super.read() }
            override fun close() { closed = true; super.close() }
        }
        val recovering = provider {}
        assertTrue(KaringBackupSource().catalogue(recovering).single().entry.available)
        assertTrue(recovering.singles > 0)
        assertTrue(recovering.closed)

        var cancelled = false
        val cancelledStream = provider { cancelled = true }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            KaringBackupSource().catalogue(cancelledStream) {
                if (cancelled) throw java.util.concurrent.CancellationException()
            }
        }
        assertEquals(0, cancelledStream.singles)
        assertTrue(cancelledStream.closed)
    }

}
