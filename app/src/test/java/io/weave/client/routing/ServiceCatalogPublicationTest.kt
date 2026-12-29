package io.weave.client.routing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ServiceCatalogPublicationTest {
    @get:Rule val folder = TemporaryFolder()
    private fun dir() = folder.newFolder()
    private fun File.current() = resolve("current.txt")
    private fun File.previous() = resolve("previous.txt")
    private fun File.seed() { current().writeText("catalog A");previous().writeText("catalog older") }
    private fun move(from:Path,to:Path) { Files.move(from,to,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING) }
    private fun noStage(dir:File) = assertTrue(dir.listFiles()!!.none { it.name.startsWith("catalog-") })
    @Test fun activeReaderCanAlwaysSeePriorCatalogImmediatelyBeforeNewPublication() {
        val dir=dir().apply {seed()}
        var observed=false
        ServiceCatalogPublication(dir) { from,to ->
            if(to==dir.current().toPath()) {
                assertTrue("active catalog must still exist at publication boundary",dir.current().isFile)
                assertEquals("catalog A",dir.current().readText())
                assertEquals("catalog A",dir.previous().readText())
                observed=true
            }
            move(from,to)
        }.publish("catalog B")
        assertTrue(observed);assertEquals("catalog B",dir.current().readText());assertEquals("catalog A",dir.previous().readText());noStage(dir)
    }
    @Test fun failedFinalReplacementKeepsBothOriginalVersionsAndUnrelatedFiles() {
        val dir=dir().apply{seed()}
        val unrelated=dir.resolve("unrelated").apply{writeText("keep")}
        val publication=ServiceCatalogPublication(dir){from,to->
            if(to==dir.current().toPath())throw IOException("fixture replacement failure")
            move(from,to)
        }
        assertThrows(Exception::class.java){publication.publish("catalog B")}
        assertTrue("prior downloaded catalog must remain live",dir.current().isFile)
        assertEquals("catalog A",dir.current().readText());assertEquals("catalog older",dir.previous().readText())
        assertEquals("keep",unrelated.readText());noStage(dir)
    }
    @Test fun doubleReplacementFailureRetainsOnlyOwnedUndoCopyAndLiveCatalog() {
        val dir=dir().apply{seed()}
        var previousMoves=0
        val publication=ServiceCatalogPublication(dir){from,to->
            if(to==dir.previous().toPath() && ++previousMoves==2) throw IOException("fixture restore failure")
            if(to==dir.current().toPath()) throw IOException("fixture publication failure")
            move(from,to)
        }
        val error=assertThrows(Exception::class.java){publication.publish("catalog B")}
        assertTrue("live catalog remains available even when restoring previous fails",dir.current().isFile)
        assertEquals("catalog A",dir.current().readText())
        assertEquals("catalog A",dir.previous().readText())
        assertEquals(1,error.suppressed.size)
        val undo=dir.listFiles()!!.filter { it.name.startsWith("catalog-") }
        assertEquals(1,undo.size)
        assertEquals("catalog older",undo.single().readText())
    }
    @Test fun firstPublicationFailureKeepsAnyExistingRollback() {
        val dir=dir(); dir.previous().writeText("recoverable")
        val publication=ServiceCatalogPublication(dir){from,to->
            if(to==dir.current().toPath())throw IOException("fixture initial failure")
            move(from,to)
        }
        assertThrows(Exception::class.java){publication.publish("catalog B")}
        assertFalse(dir.current().exists())
        assertTrue("original rollback must remain available",dir.previous().isFile)
        assertEquals("recoverable",dir.previous().readText());noStage(dir)
    }
    @Test fun failurePreparingPreviousDoesNotAffectEitherVersion() {
        val dir=dir().apply{seed()}
        val publication=ServiceCatalogPublication(dir){from,to->
            if(to==dir.previous().toPath())throw IOException("fixture previous failure")
            move(from,to)
        }
        assertThrows(Exception::class.java){publication.publish("catalog B")}
        assertEquals("catalog A",dir.current().readText());assertEquals("catalog older",dir.previous().readText())
        assertFalse("old fixed draft must not be left by failed publication",dir.resolve("draft.txt").exists())
        noStage(dir)
    }
    @Test fun successfulPublicationAndRollbackKeepOriginalVersionOrder() {
        val dir=dir();val publication=ServiceCatalogPublication(dir)
        publication.publish("catalog A")
        assertEquals("catalog A",dir.current().readText());assertFalse(dir.previous().exists())
        publication.publish("catalog B")
        assertEquals("catalog B",dir.current().readText());assertEquals("catalog A",dir.previous().readText())
        publication.rollBack()
        assertEquals("catalog A",dir.current().readText());assertFalse(dir.previous().exists())
        publication.rollBack()
        assertFalse(dir.current().exists());noStage(dir)
    }
    @Test fun rollbackReplacementFailureKeepsCurrentAndPrevious() {
        val dir=dir().apply{seed()}
        val publication=ServiceCatalogPublication(dir){_,_->throw IOException("fixture rollback failure")}
        assertThrows(Exception::class.java){publication.rollBack()}
        assertEquals("catalog A",dir.current().readText());assertEquals("catalog older",dir.previous().readText())
        noStage(dir)
    }
    @Test fun twoWriterInstancesCannotInterleavePromotionOfSameCatalog() {
        val dir=dir().apply{seed()}
        val firstReady=CountDownLatch(1);val release=CountDownLatch(1)
        val secondStarted=CountDownLatch(1);val secondMove=CountDownLatch(1)
        val firstError=AtomicReference<Throwable?>();val secondError=AtomicReference<Throwable?>()
        val first=ServiceCatalogPublication(dir){from,to->
            if(to==dir.current().toPath()) { firstReady.countDown();check(release.await(5,TimeUnit.SECONDS)) }
            move(from,to)
        }
        val second=ServiceCatalogPublication(dir){from,to->secondMove.countDown();move(from,to)}
        val t1=Thread{try{first.publish("catalog B")}catch(t:Throwable){firstError.set(t)}}
        val t2=Thread{secondStarted.countDown();try{second.publish("catalog C")}catch(t:Throwable){secondError.set(t)}}
        t1.start()
        try {
            assertTrue(firstReady.await(5,TimeUnit.SECONDS))
            t2.start();assertTrue(secondStarted.await(5,TimeUnit.SECONDS))
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
            while(t2.state!=Thread.State.BLOCKED && secondMove.count!=0L && t2.isAlive && System.nanoTime()<deadline)Thread.yield()
            assertEquals("second writer must wait at the shared publication monitor",Thread.State.BLOCKED,t2.state)
            assertEquals(1L,secondMove.count)
        } finally {
            release.countDown();t1.join(5_000);t2.join(5_000)
        }
        assertFalse(t1.isAlive);assertFalse(t2.isAlive);assertNull(firstError.get());assertNull(secondError.get())
        assertEquals("catalog C",dir.current().readText());assertEquals("catalog B",dir.previous().readText());noStage(dir)
    }
}
