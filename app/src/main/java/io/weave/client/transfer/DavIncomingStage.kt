package io.weave.client.transfer

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** Incoming ciphertext is immutable for each remote version. The caller holds the schedule lock. */
internal class DavIncomingStage(
    private val directory: File,
    private val blob: (File) -> Blob,
) {
    interface Blob {
        /** Null only when the owned storage is missing, not for other read failures. */
        fun openRead(): InputStream?
        fun write(data: ByteArray)
        fun delete()
    }

    fun open(version: String, versioned: Boolean): InputStream =
        blob(file(version, versioned)).openRead() ?: throw FileNotFoundException("Incoming backup unavailable")

    // Publish only a verified object with the matching immutable version. A failed preference
    // commit may leave either old or new metadata visible (in memory or after restart), so leave
    // both objects intact until a later confirmed commit makes retirement safe.
    fun publish(version: String, data: ByteArray, commit: () -> Unit) {
        require(data.size in 1..BackupCodec.MAX_BACKUP_BYTES)
        val destination = blob(file(version, true))
        when (destination.openRead()?.use { matches(it, data) }) {
            true -> Unit // A previous interrupted commit already staged these exact bytes.
            false -> throw IOException("Incoming backup version changed")
            null -> {
                destination.write(data)
                if (destination.openRead()?.use { matches(it, data) } != true) {
                    throw IOException("Incoming backup write not confirmed")
                }
            }
        }
        commit()
        prune(version, true)
    }

    // Call only after a confirmed preference commit. Legacy users may still refer to v1.
    fun prune(version: String?, versioned: Boolean) {
        val retained = version?.let { file(it, versioned).name }
        val names = directory.list() ?: throw IOException("Incoming backup directory unavailable")
        val owned = names.mapNotNull(::ownedBase).toSet()
        for (name in owned) {
            if (name == retained) continue
            blob(File(directory, name)).delete()
        }
        val remaining = directory.list() ?: throw IOException("Incoming backup directory unavailable")
        if (remaining.any { name -> ownedBase(name)?.let { it in owned && it != retained } == true }) {
            throw IOException("Obsolete incoming backup could not be retired")
        }
    }

    fun clear() = prune(null, false)

    private fun ownedBase(name: String): String? {
        val base = when {
            name.endsWith(".new") -> name.removeSuffix(".new")
            name.endsWith(".bak") -> name.removeSuffix(".bak")
            else -> name
        }
        return base.takeIf { it == LEGACY || it.startsWith(PREFIX) && VERSION.matches(it.removePrefix(PREFIX)) }
    }

    private fun file(version: String, versioned: Boolean): File {
        require(VERSION.matches(version))
        return File(directory, if (versioned) PREFIX + version else LEGACY)
    }

    private fun matches(input: InputStream, expected: ByteArray): Boolean {
        val buffer = ByteArray(8192)
        var offset = 0
        while (offset < expected.size) {
            val count = input.read(buffer, 0, minOf(buffer.size, expected.size - offset))
            if (count < 0) return false
            if (count == 0) {
                if (input.read() != (expected[offset].toInt() and 255)) return false
                offset++
            } else {
                for (i in 0 until count) if (buffer[i] != expected[offset + i]) return false
                offset += count
            }
        }
        return input.read() < 0
    }

    private companion object {
        private const val LEGACY = "dav-incoming-v1"
        private const val PREFIX = "dav-incoming-v2-"
        private val VERSION = Regex("weave-[0-9]{13}-[0-9a-f]{12}[.]weavebackup")
    }
}
