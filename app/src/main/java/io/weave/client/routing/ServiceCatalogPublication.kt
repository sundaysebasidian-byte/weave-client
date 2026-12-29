package io.weave.client.routing

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/** Keep the downloaded catalog readable to the runtime while its new version is promoted. */
internal class ServiceCatalogPublication(
    directory: File,
    private val replace: (Path, Path) -> Unit = { source, destination ->
        Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
) {
    private val dir = directory.toPath()
    private val current = dir.resolve("current.txt")
    private val previous = dir.resolve("previous.txt")

    fun publish(encoded: String) = synchronized(writerLock) {
        Files.createDirectories(dir)
        check(Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) { "Invalid catalog directory" }
        val hadCurrent = regular(current)
        val hadPrevious = regular(previous)
        val stages = ArrayList<Path>(3)
        var primary: Throwable? = null
        fun stage(write: (FileOutputStream) -> Unit): Path {
            val path = Files.createTempFile(dir, "catalog-", ".stage")
            stages.add(path)
            FileOutputStream(path.toFile()).use { out -> write(out); out.fd.sync() }
            return path
        }
        fun copy(path: Path) = stage { out -> FileInputStream(path.toFile()).use { input -> input.copyTo(out) } }
        try {
            val draft = stage { it.write(encoded.toByteArray(Charsets.UTF_8)) }
            val priorPrevious = if (hadPrevious) copy(previous) else null
            val priorCurrent = if (hadCurrent) copy(current) else null
            var changedPrevious = false
            try {
                if (priorCurrent != null) {
                    // Copy, never rename the active file away. Readers always see the old or new catalog.
                    replace(priorCurrent, previous)
                    changedPrevious = true
                } else if (hadPrevious) {
                    Files.delete(previous)
                    changedPrevious = true
                }
                replace(draft, current)
            } catch (error: Throwable) {
                if (changedPrevious) try {
                    if (priorPrevious != null) replace(priorPrevious, previous)
                    else Files.deleteIfExists(previous)
                } catch (rollback: Throwable) {
                    // The earlier catalog's only surviving bytes may be this exact undo stage.
                    // Keep it for recovery if restoring previous also fails.
                    priorPrevious?.let(stages::remove)
                    if (rollback !== error) error.addSuppressed(rollback)
                }
                throw error
            }
        } catch (error: Throwable) {
            primary = error
            throw error
        } finally {
            // Only the exact stages owned by this invocation, never unrelated files or old drafts.
            var cleanup: Throwable? = null
            for (path in stages) try {
                Files.deleteIfExists(path)
            } catch (error: Throwable) {
                val pending = primary ?: cleanup
                if (pending != null) { if (pending !== error) pending.addSuppressed(error) } else cleanup = error
            }
            if (primary == null) cleanup?.let { throw it }
        }
    }

    fun rollBack() = synchronized(writerLock) {
        if (regular(previous)) {
            regular(current)
            replace(previous, current)
        } else if (regular(current)) Files.delete(current)
    }

    private fun regular(path: Path): Boolean = try {
        check(Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isRegularFile) {
            "Invalid catalog file"
        }
        true
    } catch (_: NoSuchFileException) { false }

    private companion object {
        // UI writers can use distinct ServiceCatalogStore instances. Runtime readers do not take this lock.
        val writerLock = Any()
    }
}
