package io.weave.client.core.dns

import java.io.DataInputStream
import java.io.InputStream
import kotlin.random.Random

/** One conventional recursive query for the reserved test name. */
internal class DnsProbeMessage(ipv6: Boolean, transaction: Int = Random.nextInt(65536)) {
    private val type = if (ipv6) 28 else 1
    val bytes = ByteArray(HEADER_BYTES + QUESTION_NAME.size + 4).apply {
        this[0] = (transaction ushr 8).toByte()
        this[1] = transaction.toByte()
        this[2] = 1 // Recursion desired.
        this[5] = 1 // One question.
        QUESTION_NAME.copyInto(this, HEADER_BYTES)
        this[size - 3] = type.toByte()
        this[lastIndex] = 1 // Internet class.
    }

    fun readHttp(input: InputStream): Boolean {
        var buffer = ByteArray(512)
        var size = 0
        while (true) {
            if (size == buffer.size) {
                val next = input.read()
                if (next < 0) break
                if (size == MAX_REPLY_BYTES) return false
                buffer = buffer.copyOf(minOf(MAX_REPLY_BYTES, buffer.size * 2))
                buffer[size++] = next.toByte()
                continue
            }
            val count = input.read(buffer, size, buffer.size - size)
            if (count < 0) break
            if (count > 0) {
                size += count
            } else {
                val value = input.read()
                if (value < 0) break
                buffer[size++] = value.toByte()
            }
        }
        return provesResolution(buffer, size)
    }

    fun readTls(input: InputStream): Boolean {
        val stream = DataInputStream(input)
        val length = stream.readUnsignedShort()
        if (length !in bytes.size..MAX_REPLY_BYTES) return false
        return provesResolution(ByteArray(length).also(stream::readFully))
    }

    fun provesResolution(reply: ByteArray): Boolean = provesResolution(reply, reply.size)

    private fun provesResolution(reply: ByteArray, size: Int): Boolean {
        if (size !in bytes.size..MAX_REPLY_BYTES ||
            reply[0] != bytes[0] || reply[1] != bytes[1] ||
            reply.u8(2) and 0xfa != 0x80 || reply.u8(3) and 0x0f != 0 ||
            reply.u16(4) != 1 || reply.u16(6) == 0
        ) return false

        for (index in HEADER_BYTES until bytes.size) {
            val value = reply.u8(index)
            val normalized = if (value in 65..90) value + 32 else value
            if (normalized != bytes.u8(index)) return false
        }

        // Only an address for the question or its CNAME chain proves resolution.
        // A syntactically valid but unrelated answer is not evidence for this query.
        val names = AnswerNames(reply)
        val question = names.read(HEADER_BYTES, bytes.size - 4) ?: return false
        if (question.next != bytes.size - 4) return false
        val aliases = HashMap<String, String>()
        val addresses = HashSet<String>()
        val addressOwners = HashSet<String>()
        var offset = bytes.size
        val addressSize = if (type == 28) 16 else 4
        repeat(reply.u16(6)) {
            val owner = names.read(offset, size) ?: return false
            offset = owner.next
            if (offset + RECORD_HEADER_BYTES > size) return false
            val answerType = reply.u16(offset)
            val recordClass = reply.u16(offset + 2)
            val length = reply.u16(offset + 8)
            offset += RECORD_HEADER_BYTES
            if (offset + length > size) return false
            if (answerType == CNAME) {
                val target = names.read(offset, offset + length) ?: return false
                if (target.next != offset + length) return false
                if (recordClass == 1) {
                    val prior = aliases.put(owner.value, target.value)
                    if (prior != null && prior != target.value) return false
                }
            } else if (recordClass == 1) {
                if ((answerType == 1 && length == 4) || (answerType == 28 && length == 16)) {
                    addressOwners.add(owner.value)
                }
                if (answerType == type && length == addressSize &&
                    (offset until offset + length).any { reply[it] != 0.toByte() }
                ) addresses.add(owner.value)
            }
            offset += length
        }
        // A positive answer does not make a truncated authority/additional section
        // a complete DNS reply. These unrelated RDATA fields are opaque, but their
        // wire owner, fixed header and declared length must all fit this one message.
        val remainingRecords = reply.u16(8) + reply.u16(10)
        repeat(remainingRecords) {
            offset = reply.skipUnrelatedOwner(offset, size) ?: return false
            if (offset + RECORD_HEADER_BYTES > size) return false
            val length = reply.u16(offset + 8)
            offset += RECORD_HEADER_BYTES
            if (offset + length > size) return false
            offset += length
        }
        if (offset != size) return false

        var name = question.value
        val seen = HashSet<String>()
        while (seen.add(name)) {
            val alias = aliases[name] ?: return name in addresses
            if (name in addressOwners) return false // an alias cannot also supply its own address
            name = alias
        }
        return false
    }

    /**
     * Length-prefixed canonical labels, not dotted text: embedded dots and arbitrary label
     * octets stay distinct. A pointer may reuse only a previously parsed label boundary.
     * Unrecognized RDATA cannot establish a name; ambiguous packets do not prove resolution.
     */
    private class AnswerNames(private val reply: ByteArray) {
        data class Name(val value: String, val next: Int)
        private val suffixes = HashMap<Int, String>()

        fun read(start: Int, limit: Int): Name? {
            var offset = start
            val canonical = StringBuilder()
            val boundaries = ArrayList<Pair<Int, Int>>()
            var terminated = false
            while (offset < limit) {
                val boundary = offset
                val label = reply.u8(offset++)
                boundaries.add(boundary to canonical.length)
                when {
                    label == 0 -> {
                        canonical.append(0.toChar())
                        terminated = true
                        break
                    }
                    label >= 0xc0 -> {
                        if (offset >= limit) return null
                        val target = ((label and 0x3f) shl 8) or reply.u8(offset++)
                        if (target >= boundary) return null
                        canonical.append(suffixes[target] ?: return null)
                        terminated = true
                        break
                    }
                    label > 63 || offset + label > limit -> return null
                    else -> {
                        canonical.append(label.toChar())
                        repeat(label) {
                            val value = reply.u8(offset++)
                            canonical.append((if (value in 65..90) value + 32 else value).toChar())
                        }
                        // Include at least the final root octet in the expanded name limit.
                        if (canonical.length >= 255) return null
                        continue
                    }
                }
            }
            if (!terminated || canonical.length > 255
            ) return null
            // Commit only the validated label positions, including compressed suffix starts.
            val value = canonical.toString()
            for ((wire, position) in boundaries) suffixes[wire] = value.substring(position)
            return Name(value, offset)
        }

        private fun ByteArray.u8(offset: Int) = this[offset].toInt() and 0xff
    }

    // Only frame the owner of an unrelated record. A legal pointer can refer to
    // preceding NS/MX/SOA RDATA that we deliberately do not interpret as answer evidence.
    // The wire pointer must still be complete and backward into the DNS payload.
    private fun ByteArray.skipUnrelatedOwner(start: Int, size: Int): Int? {
        var offset = start
        while (offset < size && offset - start < 255) {
            val boundary = offset
            val label = u8(offset++)
            when {
                label == 0 -> return offset
                label >= 0xc0 -> {
                    if (offset >= size || offset - start >= 255) return null
                    val target = ((label and 0x3f) shl 8) or u8(offset++)
                    return offset.takeIf { target in HEADER_BYTES until boundary }
                }
                label > 63 || offset + label > size || offset + label - start >= 255 -> return null
                else -> offset += label
            }
        }
        return null
    }

    private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xff
    private fun ByteArray.u16(offset: Int): Int = (u8(offset) shl 8) or u8(offset + 1)

    private companion object {
        const val HEADER_BYTES = 12
        const val RECORD_HEADER_BYTES = 10
        const val CNAME = 5
        const val MAX_REPLY_BYTES = 4096
        val QUESTION_NAME = byteArrayOf(7) + "example".encodeToByteArray() +
            byteArrayOf(3) + "com".encodeToByteArray() + byteArrayOf(0)
    }
}
