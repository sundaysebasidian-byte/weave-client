package io.weave.client.transfer

import java.io.ByteArrayInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupException(message: String) : IllegalArgumentException(message)

/**
 * Passphrase-encrypted Weave backup (`.weavebackup`).
 *
 * Layout: `WVBK` · version(1 byte) · PBKDF2 iterations(4) · salt(16) · IV(12) · AES-256-GCM(ZIP).
 * The header is authenticated as GCM associated data, so a tampered iteration count or salt
 * fails decryption instead of silently weakening the key.
 */
object BackupCodec {
    const val FILE_EXTENSION = "weavebackup"
    const val MIN_PASSPHRASE_LENGTH = 8
    private val MAGIC = byteArrayOf('W'.code.toByte(), 'V'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private const val DEFAULT_ITERATIONS = 310_000
    private const val MIN_ITERATIONS = 100_000
    private const val MAX_ITERATIONS = 5_000_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val HEADER_BYTES = 4 + 1 + 4 + SALT_BYTES + IV_BYTES
    const val MAX_BACKUP_BYTES = 64 * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 32 * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 64 * 1024 * 1024
    private const val MAX_ENTRIES = 64
    private val ENTRY_NAME = Regex("[a-z0-9-]{1,40}\\.json")

    fun encrypt(
        entries: Map<String, String>,
        passphrase: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
        formatVersion: Int = 1,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        encryptTo(output, entries, passphrase, iterations, random, formatVersion)
        return output.toByteArray()
    }

    internal fun encryptTo(
        destination: OutputStream,
        entries: Map<String, String>,
        passphrase: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
        formatVersion: Int = 1,
    ) {
        requirePassphrase(passphrase)
        if (formatVersion !in 1..2 || iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw BackupException("不支持的备份参数")
        if (entries.isEmpty() || entries.size > MAX_ENTRIES || !entries.keys.all(ENTRY_NAME::matches)) throw BackupException("备份内容格式无效")
        var total = 0
        entries.values.forEach { value ->
            val size = utf8Size(value)
            if (size > MAX_EXPANDED_BYTES - total) throw BackupException("备份内容过大")
            total += size
        }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .put(MAGIC).put(formatVersion.toByte()).putInt(iterations).put(salt).put(iv)
            .array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt, iterations), GCMParameterSpec(128, iv))
        cipher.updateAAD(header)
        // The ZIP directory and payload stream through AES-GCM into the caller's bounded sink.
        val output = BoundedOutput(destination, MAX_BACKUP_BYTES)
        output.write(header)
        // Coalesce the small ZIP header/directory writes before invoking the cipher provider.
        ZipOutputStream(BufferedOutputStream(CipherOutputStream(output, cipher))).use { stream ->
            val writer = OutputStreamWriter(stream, Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))
            // Writer.write(String) may materialize an array the size of a whole archive entry.
            val chars = CharArray(8192)
            entries.toSortedMap().forEach { (name, value) ->
                stream.putNextEntry(ZipEntry(name).apply { time = 0L })
                var start = 0
                while (start < value.length) {
                    val end = start + minOf(chars.size, value.length - start)
                    value.toCharArray(chars, 0, start, end)
                    writer.write(chars, 0, end - start)
                    start = end
                }
                writer.flush()
                stream.closeEntry()
            }
        }
    }

    fun decrypt(data: ByteArray, passphrase: CharArray): Map<String, String> =
        decryptEntries(data, passphrase, MAX_ENTRY_BYTES, { true }) { _, text -> text }

    /** Authentication finishes first. Convert one entry at a time into a private result;
     * never publish or mutate a store in [convert] before the entire archive returns. */
    internal fun <T> decryptEntries(
        data: ByteArray, passphrase: CharArray, entryByteLimit: Int,
        accepts: (String) -> Boolean, convert: (String, String) -> T,
    ): Map<String, T> {
        require(entryByteLimit in 1..MAX_ENTRY_BYTES)
        if (data.size > MAX_BACKUP_BYTES) throw BackupException("备份文件过大")
        if (data.size <= HEADER_BYTES + 16) throw BackupException("这不是有效的 Weave 备份")
        val buffer = ByteBuffer.wrap(data)
        val magic = ByteArray(4).also(buffer::get)
        if (!magic.contentEquals(MAGIC)) throw BackupException("这不是有效的 Weave 备份")
        if (buffer.get().toInt() !in 1..2) throw BackupException("不支持的备份版本")
        val iterations = buffer.int
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw BackupException("这不是有效的 Weave 备份")
        val salt = ByteArray(SALT_BYTES).also(buffer::get)
        val iv = ByteArray(IV_BYTES).also(buffer::get)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt, iterations), GCMParameterSpec(128, iv))
        cipher.updateAAD(data, 0, HEADER_BYTES)
        val zip = try {
            cipher.doFinal(data, HEADER_BYTES, data.size - HEADER_BYTES)
        } catch (_: AEADBadTagException) {
            throw BackupException("密码错误或备份已损坏")
        }
        return try {
            decodeArchive(zip, entryByteLimit, accepts, convert)
        } finally {
            zip.fill(0)
        }
    }

    private fun <T> decodeArchive(zip: ByteArray, entryByteLimit: Int,
        accepts: (String) -> Boolean, convert: (String, String) -> T): Map<String, T> = try {
        val entries = linkedMapOf<String, T>()
        var total = 0
        ZipInputStream(ByteArrayInputStream(zip)).use { stream ->
            val chunk = ByteArray(8192)
            while (true) {
                val entry = stream.nextEntry ?: break
                if (entry.isDirectory || !ENTRY_NAME.matches(entry.name) || !accepts(entry.name) || entry.name in entries || entries.size >= MAX_ENTRIES) {
                    throw BackupException("备份内容格式无效")
                }
                if (entry.size > minOf(entryByteLimit, MAX_EXPANDED_BYTES - total)) throw BackupException("备份内容过大")
                val output = ArchiveTextOutput()
                while (true) {
                    val read = stream.read(chunk)
                    if (read < 0) break
                    if (read > entryByteLimit - output.size() || read > MAX_EXPANDED_BYTES - total) throw BackupException("备份内容过大")
                    output.write(chunk, 0, read)
                    total += read
                }
                entries[entry.name] = convert(entry.name, output.decodeUtf8())
            }
        }
        if (entries.isEmpty()) throw BackupException("备份内容格式无效")
        entries
    } catch (error: BackupException) {
        throw error
    } catch (_: IOException) {
        throw BackupException("备份内容格式无效")
    } catch (_: IllegalArgumentException) {
        throw BackupException("备份内容格式无效")
    }

    /** Count before allocating or compressing; UTF-16 surrogate replacement would change data. */
    private fun utf8Size(value: String): Int {
        var bytes = 0
        var i = 0
        while (i < value.length) {
            val char = value[i++]
            bytes += when {
                char.code < 0x80 -> 1
                char.code < 0x800 -> 2
                char.isHighSurrogate() -> {
                    if (i >= value.length || !value[i++].isLowSurrogate()) throw BackupException("备份内容格式无效")
                    4
                }
                char.isLowSurrogate() -> throw BackupException("备份内容格式无效")
                else -> 3
            }
            if (bytes > MAX_ENTRY_BYTES) throw BackupException("备份内容过大")
        }
        return bytes
    }

    /** Decode only the written prefix without making a second full copy of the entry bytes. */
    private class ArchiveTextOutput : ByteArrayOutputStream() {
        fun decodeUtf8(): String {
            // Machine-generated JSON is often entirely ASCII. Check both ends first so
            // a Unicode label late in an otherwise ASCII entry takes the normal path.
            var left = 0
            var right = count - 1
            while (left <= right) {
                if (buf[left++] < 0 || buf[right--] < 0) {
                    return Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(buf, 0, count))
                        .toString()
                }
            }
            return String(buf, 0, count, Charsets.US_ASCII)
        }
    }

    private class BoundedOutput(private val sink: OutputStream, private val limit: Int) : OutputStream() {
        private var written = 0

        override fun write(value: Int) {
            if (written == limit) throw BackupException("备份文件过大")
            sink.write(value)
            written++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (length > limit - written) throw BackupException("备份文件过大")
            sink.write(bytes, offset, length)
            written += length
        }

        override fun flush() = sink.flush()

        // The ZIP/cipher chain closes here. The destination belongs to the caller.
        override fun close() = sink.flush()
    }

    fun requirePassphrase(passphrase: CharArray) {
        if (passphrase.size < MIN_PASSPHRASE_LENGTH) throw BackupException("备份密码至少 8 个字符")
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(key, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
