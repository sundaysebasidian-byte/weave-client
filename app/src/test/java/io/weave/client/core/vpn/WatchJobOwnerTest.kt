package io.weave.client.core.vpn
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
class WatchJobOwnerTest {
 @Test fun stoppedWorkIsCancelledAndNeverSignalsFinished()=runBlocking {
   val scope=CoroutineScope(coroutineContext+SupervisorJob())
   val started=CompletableDeferred<Unit>();val retired=CompletableDeferred<Unit>();val finish=AtomicInteger();val owner=WatchJobOwner(scope)
   owner.start(41,{started.complete(Unit);try{awaitCancellation()}finally{retired.complete(Unit)}}){finish.incrementAndGet()}
   withTimeout(1000){started.await()};owner.stop(41);withTimeout(1000){retired.await()};yield()
   assertEquals(0,finish.get());scope.cancel()
 }
 @Test fun staleNoncancellableCleanupCannotFinishReplacement()=runBlocking {
   val scope=CoroutineScope(coroutineContext+SupervisorJob());val started=CompletableDeferred<Unit>();val oldRelease=CompletableDeferred<Unit>();val oldRetired=CompletableDeferred<Unit>();val newRelease=CompletableDeferred<Unit>();val newFinish=CompletableDeferred<Unit>();val oldFinish=AtomicInteger();val owner=WatchJobOwner(scope)
   owner.start(41,{started.complete(Unit);try{awaitCancellation()}finally{withContext(NonCancellable){oldRelease.await();oldRetired.complete(Unit)}}}){oldFinish.incrementAndGet()}
   started.await();owner.stop(41);owner.start(41,{newRelease.await()}){newFinish.complete(Unit)}
   oldRelease.complete(Unit);withTimeout(1000){oldRetired.await()};yield();assertEquals(0,oldFinish.get())
   owner.stop(99);newRelease.complete(Unit);withTimeout(1000){newFinish.await()}
   assertEquals(0,oldFinish.get());owner.stopAll();scope.cancel()
 }
 @Test fun normalFinishOnceAndDestroyRetiresWork()=runBlocking {
   val scope=CoroutineScope(coroutineContext+SupervisorJob());val finish=AtomicInteger();val normal=CompletableDeferred<Unit>();val owner=WatchJobOwner(scope)
   owner.start(1,{}){finish.incrementAndGet();normal.complete(Unit)};normal.await();owner.stop(1);assertEquals(1,finish.get())
   val started=CompletableDeferred<Unit>();val retired=CompletableDeferred<Unit>()
   owner.start(2,{started.complete(Unit);try{awaitCancellation()}finally{retired.complete(Unit)}}){finish.incrementAndGet()};started.await();owner.stopAll();retired.await();yield();assertEquals(1,finish.get());scope.cancel()
 }
}
