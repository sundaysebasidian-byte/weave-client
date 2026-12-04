package io.weave.client.transfer

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCodecTest {
    @Test fun unicodeCrossesWriterWindowsWithoutLeakingToNextEntry() {
        val entries = linkedMapOf("a.json" to ("a".repeat(8191) + "🧶").repeat(8), "b.json" to "", "c.json" to "終")
        val pass = "roundtrip fixture".toCharArray()
        assertEquals(entries, BackupCodec.decrypt(BackupCodec.encrypt(entries, pass, iterations = 100000), pass))
    }

    private val entries = mapOf("manifest.json" to "{\"format\":\"weave-backup\"}", "routes.json" to "[]")
    private val passphrase = "correct horse".toCharArray()

    @Test fun `round trips`() {
        val encrypted = BackupCodec.encrypt(entries, passphrase.copyOf(), iterations = 100_000)
        assertEquals(entries, BackupCodec.decrypt(encrypted, passphrase.copyOf()))
    }

    @Test fun `version two round trips and its version cannot be downgraded`() {
        val encrypted = BackupCodec.encrypt(entries, passphrase.copyOf(), iterations = 100_000, formatVersion = 2)
        assertEquals(2, encrypted[4].toInt())
        assertEquals(entries, BackupCodec.decrypt(encrypted, passphrase.copyOf()))
        assertFails("密码错误或备份已损坏") {
            BackupCodec.decrypt(encrypted.copyOf().also { it[4] = 1 }, passphrase.copyOf())
        }
        assertFails("不支持的备份版本") {
            BackupCodec.decrypt(encrypted.copyOf().also { it[4] = 3 }, passphrase.copyOf())
        }
    }

    @Test fun `wrong password and tampering are rejected`() {
        val encrypted = BackupCodec.encrypt(entries, passphrase.copyOf(), iterations = 100_000)
        assertFails("密码错误或备份已损坏") { BackupCodec.decrypt(encrypted, "wrong password".toCharArray()) }
        val tampered = encrypted.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertFails("密码错误或备份已损坏") { BackupCodec.decrypt(tampered, passphrase.copyOf()) }
        // Lowering the iteration count in the authenticated header must not decrypt.
        val weakened = encrypted.copyOf().also { it[8] = (it[8].toInt() xor 1).toByte() }
        assertTrue(runCatching { BackupCodec.decrypt(weakened, passphrase.copyOf()) }.isFailure)
    }

    @Test fun `rejects short passphrases and foreign files`() {
        assertFails("备份密码至少 8 个字符") { BackupCodec.encrypt(entries, "short".toCharArray()) }
        assertFails("这不是有效的 Weave 备份") { BackupCodec.decrypt(ByteArray(64), passphrase.copyOf()) }
    }

    @Test fun `multi-entry archive keeps unicode and entry boundaries`() {
        // The first byte of a non-BMP character lands at the old chunk boundary.
        val contents = linkedMapOf(
            "a-long.json" to ("x".repeat(8191) + "🚇" + "汉字".repeat(4097)),
            "b-short.json" to "短",
            "c-long.json" to ("z".repeat(16387) + "👋"),
        )
        val encrypted = BackupCodec.encrypt(contents, passphrase.copyOf(), iterations = 100_000)
        assertEquals(contents, BackupCodec.decrypt(encrypted, passphrase.copyOf()))
    }

    @Test fun `empty and short entries decode only their written prefix`() {
        val contents = linkedMapOf("a-empty.json" to "", "b-small.json" to "x", "c-empty.json" to "")
        val encrypted = BackupCodec.encrypt(contents, passphrase.copyOf(), iterations = 100_000)
        assertEquals(contents, BackupCodec.decrypt(encrypted, passphrase.copyOf()))
    }

    @Test fun allAsciiBytesIncludingControlsRoundTripExactly() {
        val value = (0..127).joinToString("") { it.toChar().toString() }.repeat(128)
        val entries = mapOf("fixture.json" to value, "literal.json" to ("\uFFFD" + "xy🚇".repeat(4097) + "\uFFFD"))
        assertEquals(entries, BackupCodec.decrypt(BackupCodec.encrypt(entries, passphrase, 100_000), passphrase))
    }

    @Test fun streamingExportLeavesTheCallerStreamOpenAndProducesACompleteArchive() {
        val dest = object : ByteArrayOutputStream() {
            override fun close() = error("caller owns the destination")
        }
        BackupCodec.encryptTo(dest, entries, passphrase, 100_000)
        assertEquals(entries, BackupCodec.decrypt(dest.toByteArray(), passphrase))
    }

    @Test fun storageFullAtTheFinalByteDoesNotReportSuccessfulExport() {
        val limit = BackupCodec.encrypt(entries, passphrase, 100_000).size - 1
        val dest = object : OutputStream() {
            var count = 0
            override fun write(value: Int) {
                if (++count > limit) throw IOException("synthetic full destination")
            }
        }
        assertThrows(IOException::class.java) { BackupCodec.encryptTo(dest, entries, passphrase, 100_000) }
    }

    private fun assertFails(message: String, block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("expected BackupException, got $error", error is BackupException)
        assertEquals(message, error!!.message)
    }

    @Test fun noTruncatedCopyOfAnExportCanYieldPartiallyRestoredEntries() {
        // Valid synthetic local exports only, with no real configuration or keystore.
        val original = entries + ("notes.json" to "{\"label\":\"档案 🐈\"}")
        for (format in 1..2) {
            val complete = BackupCodec.encrypt(original, passphrase.copyOf(), iterations = 100_000, formatVersion = format)
            assertEquals(original, BackupCodec.decrypt(complete, passphrase.copyOf()))
            val cuts = listOf(0, 1, 4, 5, 9, 36, 37, 52, 53, complete.size / 2,
                complete.size - 33, complete.size - 17, complete.size - 16,
                complete.size - 15, complete.size - 2, complete.size - 1).distinct()
            for (cut in cuts) {
                check(cut in 0 until complete.size)
                assertThrows("format=$format bytes=$cut", BackupException::class.java) {
                    BackupCodec.decrypt(complete.copyOf(cut), passphrase.copyOf())
                }
            }
        }
    }
}
