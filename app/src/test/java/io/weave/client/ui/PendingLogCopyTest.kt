package io.weave.client.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingLogCopyTest {
    @Test fun anOldCopyCannotPublishAfterClearOrEndANewerCopy() = runBlocking {
        withTimeout(5_000) {
            val busy = mutableListOf<Boolean>()
            val published = mutableListOf<String>()
            val copy = PendingLogCopy(this, busy::add)
            val entered = CompletableDeferred<Unit>()
            val finishOld = CompletableDeferred<Unit>()
            val oldReturned = CompletableDeferred<Unit>()
            val finishNew = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()
            copy.start({
                // Model one long, non-interruptible redaction finishing after "clear".
                withContext(NonCancellable) {
                    entered.complete(Unit)
                    finishOld.await()
                    oldReturned.complete(Unit)
                }
                "retired"
            }, published::add)
            entered.await()
            copy.start({ "duplicate" }, published::add)
            copy.cancel()
            copy.start({ finishNew.await(); "current" }) { published.add(it); done.complete(Unit) }
            finishOld.complete(Unit)
            oldReturned.await()
            assertEquals(listOf(true, false, true), busy)
            finishNew.complete(Unit)
            done.await()
            assertEquals(listOf("current"), published)
            assertEquals(listOf(true, false, true, false), busy)
        }
    }

    @Test fun clearingAnIdleRequestDoesNotBlockTheNextCopy() = runBlocking {
        val published = CompletableDeferred<String>()
        val copy = PendingLogCopy(this) {}
        copy.cancel()
        copy.start({ "new" }) { published.complete(it) }
        assertEquals("new", withTimeout(5_000) { published.await() })
    }
}
