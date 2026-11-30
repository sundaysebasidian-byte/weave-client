package io.weave.client.data

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JournalFileHasherTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun sharedWorkspaceStillChecksEveryFileIndependentlyOnPrepareAndRollback() {
        val check = JournalFileHasher()
        val files = (0 until 256).map { i ->
            val content = ByteArray(if (i % 7 == 0) 0 else 8192 + i) { (it + i).toByte() }
            val reference = MessageDigest.getInstance("SHA-256").digest(content).toHexString()
            folder.newFile("$i.bin").apply { writeBytes(content) } to reference
        }
        for ((file, expected) in files + files.reversed()) assertEquals(expected, check.hash(file))
        val original = files.last().first
        original.appendBytes(byteArrayOf(7))
        org.junit.Assert.assertNotEquals(files.last().second, check.hash(original))
    }
}
