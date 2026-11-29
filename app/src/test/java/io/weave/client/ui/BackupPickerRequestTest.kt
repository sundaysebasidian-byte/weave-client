package io.weave.client.ui

import io.weave.client.transfer.BackupCodec
import io.weave.client.transfer.BackupException
import io.weave.client.ui.BackupPickerRequest.Kind.EXPORT
import io.weave.client.ui.BackupPickerRequest.Kind.IMPORT
import org.junit.Assert.*
import org.junit.Test

class BackupPickerRequestTest {
    @Test fun onceOnlyOwnershipIgnoresOtherPickerAndRedeliveredResults() {
        val picker = BackupPickerRequest()
        var launched = 0
        picker.start(EXPORT, "Original fixture") { launched++ }
        picker.start(IMPORT, "Not the original") { launched++ }
        assertEquals(1, launched)
        assertNull(picker.consume(IMPORT, true))
        assertTrue(picker.active)
        val key = picker.consume(EXPORT, true)
        assertArrayEquals("Original fixture".toCharArray(), key)
        key!!.fill('\u0000')
        assertNull(picker.consume(EXPORT, true))
    }

    @Test fun onlyExplicitLegacyImportsUseTheOldUtf16Prefix() {
        val full = "a".repeat(127) + "🌙tail"
        val picker = BackupPickerRequest()
        fun supplied(kind: BackupPickerRequest.Kind, legacy: Boolean): CharArray {
            picker.start(kind, full, legacyImport = legacy) {}
            return picker.consume(kind, true)!!
        }
        assertArrayEquals(full.toCharArray(), supplied(IMPORT, false))
        assertArrayEquals(full.toCharArray(), supplied(EXPORT, false))
        assertArrayEquals(full.toCharArray(), supplied(EXPORT, true))
        val legacy = supplied(IMPORT, true)
        assertArrayEquals(full.take(128).toCharArray(), legacy)
        assertTrue(Character.isHighSurrogate(legacy.last()))

        val entries = mapOf("routes.json" to "[]")
        val olderFile = BackupCodec.encrypt(entries, full.take(128).toCharArray(), iterations = 100_000)
        assertThrows(BackupException::class.java) { BackupCodec.decrypt(olderFile, supplied(IMPORT, false)) }
        assertEquals(entries, BackupCodec.decrypt(olderFile, legacy))
    }

    @Test fun noDocumentOrDisposalDoesNotHandOffAnEmptyPassword() {
        val picker = BackupPickerRequest()
        picker.start(EXPORT, "Fixture password") {}
        assertNull(picker.consume(EXPORT, false))
        assertFalse(picker.active)
        picker.start(IMPORT, "Do not persist") {}
        picker.close()
        assertNull(picker.consume(IMPORT, true))
        assertFalse(picker.active)
    }

    @Test fun launchFailureReleasesOwnerSoRetryWorks() {
        val picker = BackupPickerRequest()
        assertThrows(IllegalStateException::class.java) {
            picker.start(EXPORT, "Fixture original") { error("picker not provided") }
        }
        assertFalse(picker.active)
        picker.start(IMPORT, "Fresh fixture") {}
        val key = picker.consume(IMPORT, true)
        assertArrayEquals("Fresh fixture".toCharArray(), key)
        key!!.fill('\u0000')
    }
}
