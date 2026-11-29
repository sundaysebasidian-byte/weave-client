package io.weave.client.core.diagnostics

import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Assert.*
import org.junit.Test

class BoundedCoreResponseTest {
    @Test fun `local controller response is bounded`() {
        assertArrayEquals(byteArrayOf(1, 2), byteArrayOf(1, 2).inputStream().readBytesBounded(2))
        assertTrue(runCatching { ByteArray(1025).inputStream().readBytesBounded(1024) }.isFailure)
    }

    @Test fun zeroLengthReadMakesProgressAndStillEnforcesTheByteCeiling() {
        fun input() = object : java.io.ByteArrayInputStream(byteArrayOf(65, 66)) {
            private var needsSingleByte = false
            override fun read(): Int {
                needsSingleByte = false
                return super.read()
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                check(!needsSingleByte) { "Retrying the bulk read cannot make progress" }
                needsSingleByte = true
                return 0
            }
        }
        assertEquals("AB", BoundedCoreResponse.readUtf8(input(), 2))
        assertThrows(IllegalStateException::class.java) { BoundedCoreResponse.readUtf8(input(), 1) }
    }
}
