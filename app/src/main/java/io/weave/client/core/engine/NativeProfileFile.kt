package io.weave.client.core.engine

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** CMFA takes a directory path. Credentials only need to be on disk during that native call. */
internal class NativeProfileFile(private val cacheDirectory: File) {
    private val directory = File(cacheDirectory, "mihomo-runtime")

    // Only expiry of this native call is retryable. A cancelled service (including a
    // parent's deadline) must still unwind immediately, not start a new VPN.
    suspend fun withTimedProfile(config: String, timeoutMs: Long, operation: suspend (String) -> Unit) =
        withProfile(config) { path ->
            withTimeoutOrNull(timeoutMs) { operation(path) } ?: run {
                currentCoroutineContext().ensureActive()
                throw TimeoutException("Native profile operation timed out")
            }
        }

    suspend fun <T> withProfile(config: String, operation: suspend (String) -> T): T {
        check(directory.isDirectory || directory.mkdirs()) { "无法创建运行配置目录" }
        // The native operation may finish after a coroutine timeout. Never reuse its path.
        val working = Files.createTempDirectory(directory.toPath(), "profile-").toFile()
        try {
            File(working, "config.yaml").writeText(config, Charsets.UTF_8)
            return operation(working.absolutePath)
        } finally {
            check(working.deleteRecursively()) { "无法清理临时运行配置" }
            directory.delete()
        }
    }

    fun cleanStale() {
        check(directory.deleteRecursively() &&
            File(cacheDirectory, "mihomo-transaction").deleteRecursively()
        ) { "无法清理旧运行配置" }
    }
}
