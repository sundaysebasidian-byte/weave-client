package io.weave.client.transfer

import java.util.Base64

/**
 * Selected subscriptions, not a profile backup. Each authenticated sub-<UUID>.json entry
 * is a JSON string containing one base64 WVLAN001 packet. No profile controls are accepted.
 */
internal object SubscriptionFileCodec {
    const val MAX_FILE_BYTES = 32 * 1024 * 1024
    private const val MAX_TOTAL = 20 * 1024 * 1024
    private val entryName = Regex("sub-([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})\\.json")

    fun encrypt(items: List<TransferSubscription>, password: CharArray): ByteArray {
        require(items.size in 1..64)
        val entries = linkedMapOf<String, String>()
        val identities = hashSetOf<Pair<String, String>>()
        var total = 0
        for (item in items) {
            validateItem(item, identities)
            val name = "sub-${item.id}.json"
            require(entryName.matches(name) && name !in entries)
            val packet = LanTransferCodec.encode(listOf(item))
            try {
                total += packet.size
                require(total <= MAX_TOTAL)
                entries[name] = "\"" + Base64.getEncoder().encodeToString(packet) + "\""
            } finally { packet.fill(0) }
        }
        return BackupCodec.encrypt(entries, password)
    }

    fun decrypt(bytes: ByteArray, password: CharArray): List<TransferSubscription> {
        require(bytes.size <= MAX_FILE_BYTES)
        var total = 0
        val identities = hashSetOf<Pair<String, String>>()
        // Keep only decoded subscriptions alive while moving to the next entry. A full
        // profile mistakenly selected in this dialog is rejected before expanding it.
        return BackupCodec.decryptEntries(bytes, password, 7_100_000, entryName::matches) { name, text ->
            val id = name.substring(4, name.length - 5)
            require(text.length in 3..7_100_000 && text.first() == '"' && text.last() == '"')
            val data = decodeQuotedPacket(text, MAX_TOTAL - total)
            try {
                total += data.size
                LanTransferCodec.decode(data).single().copy(id = id).also {
                    validateItem(it, identities)
                }
            } finally { data.fill(0) }
        }.values.toList()
    }

    /** The archive already owns the JSON string. Avoid a second full string and encoded byte array. */
    private fun decodeQuotedPacket(text: String, remaining: Int): ByteArray {
        val end = text.lastIndex
        val count = end - 1
        var unpadded = count
        if (text[end - 1] == '=') {
            unpadded--
            if (count > 1 && text[end - 2] == '=') unpadded--
        }
        val size = unpadded * 3 / 4
        require(size <= remaining)
        val decoder = Base64.getDecoder()
        val block = 16 * 1024 // A multiple of four; no split Base64 quantum.
        if (count <= block) return decoder.decode(text.substring(1, end))
        val result = ByteArray(size)
        val encoded = ByteArray(block)
        val decoded = ByteArray(block / 4 * 3)
        var pos = 1
        var written = 0
        try {
            while (pos < end) {
                val n = minOf(block, end - pos)
                for (i in 0 until n) {
                    val c = text[pos + i]
                    require(c.code < 128 && (c != '=' || pos + i >= 1 + unpadded))
                    encoded[i] = c.code.toByte()
                }
                val bytes = decoder.decode(if (n == block) encoded else encoded.copyOf(n), decoded)
                require(bytes <= size - written)
                decoded.copyInto(result, written, 0, bytes)
                written += bytes
                pos += n
            }
            require(written == size)
            return result
        } finally {
            decoded.fill(0)
            encoded.fill(0)
        }
    }

    private fun validateItem(item: TransferSubscription, identities: MutableSet<Pair<String, String>>) {
        // Legacy stores could clip the last character to whitespace. Keep an actual saved
        // name portable; the receiving store normalizes its trailing space on write.
        require(item.name.isNotBlank() && item.name.length <= 80)
        require(item.payload.isNotBlank())
        if (item.source.startsWith("https://", ignoreCase = true)) {
            require(identities.add(item.name.trim() to item.source))
        }
        // WVLAN001 validates UTF-8 at the codec boundary for both encoding and decoding.
    }
}
