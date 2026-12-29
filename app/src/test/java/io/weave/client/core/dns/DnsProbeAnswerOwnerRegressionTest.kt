package io.weave.client.core.dns

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsProbeAnswerOwnerRegressionTest {
    private fun name(vararg labels: String): ByteArray =
        labels.fold(byteArrayOf()) { out, label ->
            val bytes = label.map { it.code.toByte() }.toByteArray()
            out + byteArrayOf(bytes.size.toByte()) + bytes
        } + byteArrayOf(0)

    private fun pointer(offset: Int) =
        byteArrayOf((0xc0 or (offset ushr 8)).toByte(), offset.toByte())

    private fun rr(owner: ByteArray, type: Int, data: ByteArray, clazz: Int = 1): ByteArray =
        owner + byteArrayOf((type ushr 8).toByte(), type.toByte(), (clazz ushr 8).toByte(), clazz.toByte(),
            0, 0, 0, 60, (data.size ushr 8).toByte(), data.size.toByte()) + data

    private fun response(q: DnsProbeMessage, vararg rows: ByteArray): ByteArray =
        rows.fold(q.bytes.copyOf().also {
            it[2] = 0x81.toByte()
            it[3] = 0x80.toByte()
            it[6] = (rows.size ushr 8).toByte()
            it[7] = rows.size.toByte()
        }) { bytes, row -> bytes + row }

    private fun framed(reply: ByteArray) =
        byteArrayOf((reply.size ushr 8).toByte(), reply.size.toByte()) + reply

    private val address = byteArrayOf(1, 2, 3, 4)

    @Test fun unrelatedAddressCannotVerifyTheAskedName() {
        val q = DnsProbeMessage(false, 900)
        val reply = response(q, rr(name("unrelated", "test"), 1, address))
        assertFalse(q.provesResolution(reply))
        assertFalse(q.readHttp(reply.inputStream()))
        assertFalse(q.readTls(framed(reply).inputStream()))
        assertTrue(q.provesResolution(response(q, rr(name("unrelated", "test"), 1, address), rr(pointer(12), 1, address))))
    }

    @Test fun pointerIntoQuestionTypeOrLiteralLabelIsNotANameBoundary() {
        val q = DnsProbeMessage(false, 901)
        assertFalse(q.provesResolution(response(q, rr(pointer(q.bytes.size - 4), 1, address))))
        assertFalse(q.provesResolution(response(q, rr(pointer(13), 1, address))))
    }

    @Test fun validCompressedChainAndOutOfOrderCanonicalAddressAreAccepted() {
        val q = DnsProbeMessage(false, 902)
        val target = byteArrayOf(5) + "AlIaS".encodeToByteArray() + pointer(12)
        val aliasRecord = rr(pointer(12), 5, target)
        val rdataOffset = q.bytes.size + 2 + 10
        val addressRecord = rr(pointer(rdataOffset), 1, address)
        assertTrue(q.provesResolution(response(q, aliasRecord, addressRecord)))
        val aliasOwner = name("alias", "example", "com")
        val direct = rr(aliasOwner, 1, address)
        val reverse = rr(name("EXAMPLE", "COM"), 5, pointer(q.bytes.size))
        assertTrue(q.provesResolution(response(q, direct, reverse)))
        val first = rr(pointer(12), 5, pointer(q.bytes.size))
        assertTrue(q.provesResolution(response(q,
            rr(aliasOwner, 5, name("FINAL", "example", "com")),
            first, rr(name("final", "EXAMPLE", "com"), 1, address))))
        // The alias RDATA may itself be a pointer to the previous compressed owner.
        assertTrue(q.provesResolution(response(q, aliasRecord, addressRecord, rr(pointer(12), 5, pointer(rdataOffset)))))
    }

    @Test fun unrelatedAliasOrWrongClassDoesNotCreateProof() {
        val q = DnsProbeMessage(false, 903)
        val a = name("alias", "example", "com")
        assertFalse(q.provesResolution(response(q,
            rr(name("other", "example", "com"), 5, a), rr(a, 1, address))))
        assertFalse(q.provesResolution(response(q, rr(pointer(12), 5, a, clazz = 3), rr(a, 1, address))))
        // Wrong owner even when its dotted rendering would look like the question.
        assertFalse(q.provesResolution(response(q, rr(name("example.com"), 1, address))))
    }

    @Test fun malformedConflictingAndCircularAliasesCannotProveResolution() {
        val q = DnsProbeMessage(false, 904)
        val a = name("alias", "example", "com")
        val b = name("second", "example", "com")
        assertFalse(q.provesResolution(response(q,
            rr(pointer(12), 5, a), rr(a, 5, pointer(12)), rr(a, 1, address))))
        assertFalse(q.provesResolution(response(q,
            rr(pointer(12), 5, a), rr(pointer(12), 5, b), rr(a, 1, address))))
        assertFalse(q.provesResolution(response(q,
            rr(pointer(12), 5, a + byteArrayOf(0)), rr(a, 1, address))))
        assertFalse(q.provesResolution(response(q,
            rr(pointer(12), 5, byteArrayOf(1, 0)), rr(pointer(12), 1, address))))
    }

    @Test fun expandedLimitAndExactRequestedAddressFamilyRemainBounded() {
        val q = DnsProbeMessage(true, 905)
        val a = name("alias", "example", "com")
        val v6 = ByteArray(16).also { it[0] = 1 }
        assertTrue(q.provesResolution(response(q, rr(pointer(12), 5, a), rr(a, 28, v6))))
        assertFalse(q.provesResolution(response(q, rr(pointer(12), 5, a), rr(a, 1, address))))
        assertFalse(q.provesResolution(response(q, rr(pointer(12), 5, a), rr(a, 28, ByteArray(16)))))
        val long = name("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(61))
        assertTrue(q.provesResolution(response(q, rr(pointer(12), 5, long), rr(long, 28, v6))))
        val tooLong = name("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(63))
        assertFalse(q.provesResolution(response(q, rr(pointer(12), 5, tooLong), rr(tooLong, 28, v6))))
        assertFalse(q.provesResolution(response(q, rr(name("unrelated", "test"), 28, v6))))
    }
}
