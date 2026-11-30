package io.weave.client.ui

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogCollectionTest {
    @Test fun eofNotifiesOnceAfterTheLastRetainedRow() = runBlocking {
        val steps = mutableListOf<String>()
        watchCoreLogCollection(
            collect = { steps += "first"; steps += "last" },
            onStopped = { steps += "stopped" },
        )
        assertEquals(listOf("first", "last", "stopped"), steps)
    }

    @Test fun transportFailureAndNextCollectionStopIndependently() = runBlocking {
        val steps = mutableListOf<String>()
        watchCoreLogCollection(collect = { throw IOException("closed") }, onStopped = { steps += "old" })
        watchCoreLogCollection(collect = {}, onStopped = { steps += "new" })
        assertEquals(listOf("old", "new"), steps)
    }

    @Test fun intentionalCancellationDoesNotSignalASocketEnd() = runBlocking {
        var stopped = 0
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            watchCoreLogCollection(
                collect = { entered.complete(Unit); awaitCancellation() },
                onStopped = { stopped++ },
            )
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals(0, stopped)
    }

    @Test fun endingAnOldCollectionCannotStopANewerRequest() = runBlocking {
        var epoch = 10L
        var stopped = 0
        val startedEpoch = epoch
        watchCoreLogCollection(
            collect = { epoch++ },
            stillCurrent = { epoch == startedEpoch },
            onStopped = { stopped++ },
        )
        assertEquals(0, stopped)
        watchCoreLogCollection(collect = {}, onStopped = { stopped++ })
        assertEquals(1, stopped)
    }

    @Test fun intermittentRowsReachTheScreenImmediatelyAndKeepTheirOrder() = runBlocking {
        val consumed = Channel<Unit>()
        val batches = mutableListOf<List<String>>()
        flow {
            for (name in listOf("first", "second", "last")) {
                emit(name)
                consumed.receive()
            }
        }.collectCurrentLogBatches({ true }) { batch ->
            batches += batch
            assertTrue(consumed.trySend(Unit).isSuccess)
        }
        assertEquals(listOf(listOf("first"), listOf("second"), listOf("last")), batches)
    }

    @Test fun aBackloggedStreamYieldsToUserInputBeforePublishingItsNextBatch() = runBlocking {
        val parent = this
        val rows = mutableListOf<Int>()
        val work = (1..128).toList()
        var inputAfter = 0
        flow {
            for (row in work) emit(row)
        }.buffer(work.size).collectCurrentLogBatches({ true }) { batch ->
            if (rows.isEmpty()) {
                assertEquals(32, batch.size)
                parent.launch { inputAfter = rows.size }
            }
            rows.addAll(batch)
        }
        assertEquals(32, inputAfter)
        assertEquals(work, rows)
    }

    @Test fun bufferedOldRowsCannotAppendAfterLevelSwitchOrPause() = runBlocking {
        for (pause in listOf(false, true)) {
            var epoch = 10L
            var running = true
            val requestedEpoch = epoch
            val oldIsCurrent = { running && epoch == requestedEpoch }
            val rows = mutableListOf<String>()
            var stopped = 0
            watchCoreLogCollection(
                collect = {
                    channelFlow {
                        send("prior")
                        for (index in 1..64) send("old buffered $index")
                    }.buffer(64).collectCurrentLogBatches(oldIsCurrent) { batch ->
                        rows += batch
                        if ("prior" in batch) {
                            // The user changes level or pauses before the next buffered append.
                            epoch++
                            if (pause) running = false
                        }
                    }
                },
                stillCurrent = oldIsCurrent,
                onStopped = { stopped++ },
            )
            assertEquals("prior", rows.first())
            assertTrue(rows.size <= 32)
            val oldRows = rows.toList()
            assertEquals(0, stopped)

            if (pause) {
                epoch++
                running = true
            }
            val currentEpoch = epoch
            val newIsCurrent = { running && epoch == currentEpoch }
            watchCoreLogCollection(
                collect = { flowOf("new first", "new last").collectCurrentLogBatches(newIsCurrent) { rows += it } },
                stillCurrent = newIsCurrent,
                onStopped = { stopped++ },
            )
            assertEquals(oldRows + listOf("new first", "new last"), rows)
            assertEquals(1, stopped)
        }
    }
}
