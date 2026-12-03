package io.weave.client.core.diagnostics

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated real AtomicFile and production consent queue; never observe the device network. */
@RunWith(AndroidJUnit4::class)
class LinkHistoryStorageTest {
    @Test fun corruptHistoryIsNotConsentAndCanBeErasedBeforeRestart() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(target.cacheDir, "link-journal-test-${UUID.randomUUID()}").apply { mkdirs() }
        val ctx = object : ContextWrapper(target) {
            override fun getNoBackupFilesDir() = dir
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
        }
        val owner = object : LifecycleOwner { override val lifecycle: Lifecycle get() = error("Unused") }
        val file = File(dir, "local-link-timeline.v1")
        val journal = ForegroundLinkHistory(ctx)
        suspend fun waitFor(predicate: (LinkHistoryView) -> Boolean) = withTimeout(10000) { journal.view.first(predicate) }
        try {
            // This fixture explicitly opted in. The archive alone must never enable recording.
            File(dir, "local-link-consent.v1").writeText("enabled-v1\n")
            file.writeText("invalid\n")
            journal.onStart(owner)
            assertFalse(waitFor { it.loadError }.enabled)
            journal.setEnabled(false)
            waitFor { it.loaded && !it.loadError && !it.enabled }
            assertFalse(file.exists())
            journal.setEnabled(true)
            waitFor { it.enabled && it.unavailable }
            assertEquals("WEAVE_LINK_TIMELINE_1\n", file.readText())
            journal.setEnabled(false)
            waitFor { !it.enabled && !it.loadError }
            assertFalse(file.exists())
            // Simulate an old archive surviving the wipe; a new process must ignore and erase it.
            file.writeText("WEAVE_LINK_TIMELINE_1\n1,WIFI,YES\n")
            val reopened = ForegroundLinkHistory(ctx)
            reopened.onStart(owner)
            val off = withTimeout(10000) { reopened.view.first { it.loaded } }
            assertFalse(off.enabled)
            assertTrue(off.entries.isEmpty())
            assertFalse(file.exists())
            reopened.onStop(owner)
        } finally {
            journal.onStop(owner)
            dir.deleteRecursively()
        }
    }
}
