package io.weave.client.core.engine

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeProfileFileTest {
    private val cache = Files.createTempDirectory("weave-native-profile").toFile()
    private val profiles = NativeProfileFile(cache)

    @After fun cleanUp() { cache.deleteRecursively() }

    @Test fun `candidate and previous profiles have exact contents on separate paths`() = runBlocking {
        val previous = profiles.withProfile("old profile") { directory ->
            assertEquals("old profile", File(directory, "config.yaml").readText())
            directory
        }
        val candidate = profiles.withProfile("new profile") { directory ->
            assertEquals("new profile", File(directory, "config.yaml").readText())
            assertFalse(File(previous).exists())
            directory
        }
        assertNotEquals(previous, candidate)
        assertFalse(File(candidate).exists())
    }

    @Test fun `failed candidate leaves no plaintext and previous can be restaged`() = runBlocking {
        var failedPath = ""
        assertTrue(runCatching {
            profiles.withProfile("candidate") { directory ->
                failedPath = directory
                error("Native validation failed")
            }
        }.isFailure)
        assertFalse(File(failedPath).exists())
        profiles.withProfile("previous") { directory ->
            assertEquals("previous", File(directory, "config.yaml").readText())
        }
    }

    @Test fun `cancelled native request removes only the temporary profile`() = runBlocking {
        val sibling = File(cache, "diagnosis").apply { writeText("keep") }
        assertTrue(runCatching {
            profiles.withProfile("private") { throw CancellationException("timeout") }
        }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(sibling), cache.listFiles().orEmpty().toList())
    }

    @Test fun `local native timeout is a failure and the active worker can retry`() = runBlocking {
        var attempts = 0
        val result = runCatching {
            profiles.withTimedProfile("private", 40) {
                attempts++
                awaitCancellation()
            }
        }
        assertTrue(result.exceptionOrNull() is TimeoutException)
        assertTrue(isActive)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        profiles.withTimedProfile("retry", 5_000) { attempts++ }
        assertEquals(2, attempts)
    }

    @Test fun `outer deadline and service stop still cancel timed profile operations`() = runBlocking {
        val result = withTimeoutOrNull(40) {
            profiles.withTimedProfile("deadline", 5_000) { awaitCancellation() }
            true
        }
        assertEquals(null, result)
        var cancelled = false
        val worker = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                profiles.withTimedProfile("service", 5_000) { awaitCancellation() }
            } catch (stop: CancellationException) {
                cancelled = true
                throw stop
            }
        }
        worker.cancelAndJoin()
        assertTrue(cancelled)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test fun `startup cleanup removes old active and rollback files`() {
        for (folder in listOf("mihomo-runtime", "mihomo-transaction/rollback")) {
            File(cache, folder).apply { mkdirs() }
                .resolve("config.yaml").writeText("old private profile")
        }
        profiles.cleanStale()
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }
}
