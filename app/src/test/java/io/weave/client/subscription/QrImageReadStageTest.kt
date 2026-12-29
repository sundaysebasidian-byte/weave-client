package io.weave.client.subscription

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers

class QrImageReadStageTest {
    @Test fun cancellationBeforeAndAfterSynchronousReadCannotPublishOrLeakOwnedResult() = runBlocking {
        val entered=CountDownLatch(1);val release=CountDownLatch(1);var disposed=0
        val task=async(Dispatchers.Default) {
            qrImageReadStage(disposeOnCancellation={ _:String -> disposed++ }) {
                entered.countDown();check(release.await(3,TimeUnit.SECONDS));"owned fixture"
            }
        }
        try {
            assertTrue(entered.await(3,TimeUnit.SECONDS));task.cancel();release.countDown();task.join()
            assertTrue(task.isCancelled);assertEquals(1,disposed)
        } finally {release.countDown();task.cancel()}
    }
    @Test fun providerCancellationPropagatesWhileOrdinaryIoFailureIsStillAResult() {
        val failure=IOException("fixture")
        val result=runBlocking {qrImageReadStage<String>{throw failure}}
        assertSame(failure,result.exceptionOrNull())
        try {runBlocking{qrImageReadStage<String>{throw CancellationException("provider")}};fail("Cancellation hidden")}
        catch(e:CancellationException){assertEquals("provider",e.message)}
    }
}
