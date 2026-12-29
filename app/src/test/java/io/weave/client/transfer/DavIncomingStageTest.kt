package io.weave.client.transfer

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

class DavIncomingStageTest {
    @get:Rule val directory = TemporaryFolder()
    private val old = "weave-1000000000001-000000000001.weavebackup"
    private val next = "weave-1000000000002-000000000002.weavebackup"
    private val newer = "weave-1000000000003-000000000003.weavebackup"
    private val oldData = byteArrayOf(1,2,3)
    private val newData = ByteArray(16387) { (it * 17).toByte() }
    private fun fixture():Pair<DavIncomingStage,Adapter> {
        val a=Adapter(directory.root)
        a.legacy.writeBytes(oldData)
        return DavIncomingStage(directory.root,a::blob) to a
    }
    private class Adapter(val root:File) {
        val legacy=File(root,"dav-incoming-v1")
        var silentFailure=false
        var wrongBytes=false
        var zeroRead=false
        var writes=0
        var retired=0
        fun file(id:String)=File(root,"dav-incoming-v2-$id")
        fun blob(file:File)=object:DavIncomingStage.Blob {
            override fun openRead():InputStream? {
                if(!file.exists())return null
                if(!zeroRead)return file.inputStream()
                val input=ByteArrayInputStream(file.readBytes())
                var bulkZero=true
                return object:InputStream() {
                    override fun read()=input.read()
                    override fun read(b:ByteArray,off:Int,len:Int):Int {
                        if(bulkZero){bulkZero=false;return 0}
                        return input.read(b,off,len)
                    }
                }
            }
            override fun write(data:ByteArray) {
                writes++
                if(!silentFailure)file.writeBytes(if(wrongBytes)byteArrayOf(9) else data)
            }
            override fun delete() {
                retired++
                file.delete()
                File(root,file.name+".new").delete()
                File(root,file.name+".bak").delete()
            }
        }
    }
    private fun DavIncomingStage.bytes(id:String, versioned:Boolean)=open(id,versioned).use{it.readBytes()}

    @Test fun silentFailedWriteDoesNotPublishOrDestroyLegacySnapshot() {
        val (stage,adapter)=fixture()
        adapter.silentFailure=true
        var published=old
        assertThrows(IOException::class.java){stage.publish(next,newData){published=next}}
        assertEquals(old,published)
        assertArrayEquals(oldData,stage.bytes(old,false))
        assertEquals(next,DavSyncPolicy.nextIncoming(listOf(next,old),emptySet(),published,null))
        adapter.silentFailure=false
        stage.publish(next,newData){published=next}
        assertEquals(next,published)
        assertArrayEquals(newData,stage.bytes(next,true))
        assertFalse(adapter.legacy.exists())
    }
    @Test fun failingCommitPreservesBothPossiblePreferenceViewsUntilConfirmed() {
        val (stage,adapter)=fixture()
        var memory=old
        assertThrows(IOException::class.java){
            stage.publish(next,newData){memory=next;throw IOException("disk commit failed")}
        }
        assertEquals(next,memory)
        // Android may update preferences in memory even when commit reports failure.
        assertArrayEquals(oldData,stage.bytes(old,false))
        assertArrayEquals(newData,stage.bytes(memory,true))
        assertEquals(1,adapter.writes)
        stage.publish(next,newData){} // Interrupted exact stage is reusable, not overwritten.
        assertEquals(1,adapter.writes)
        assertFalse(adapter.legacy.exists())
        assertArrayEquals(newData,stage.bytes(next,true))
    }
    @Test fun mismatchingVersionCannotOverwriteAndCannotPublish() {
        val (stage,adapter)=fixture()
        adapter.file(next).writeBytes(byteArrayOf(7,8))
        var called=false
        assertThrows(IOException::class.java){stage.publish(next,newData){called=true}}
        assertFalse(called)
        assertEquals(0,adapter.writes)
        assertArrayEquals(byteArrayOf(7,8),stage.bytes(next,true))
        assertArrayEquals(oldData,stage.bytes(old,false))
    }
    @Test fun wrongReadbackAndExtraByteFailClosed() {
        val (stage,adapter)=fixture()
        adapter.wrongBytes=true
        assertThrows(IOException::class.java){stage.publish(next,newData){fail("wrong bytes published")}}
        assertArrayEquals(oldData,stage.bytes(old,false))
        adapter.file(newer).writeBytes(newData+byteArrayOf(0))
        assertThrows(IOException::class.java){stage.publish(newer,newData){fail("extra bytes published")}}
    }
    @Test fun exactCommitRetiresOnlyOwnedNamesPreservingCurrentAndUnrelatedFiles() {
        val (stage,adapter)=fixture()
        val unrelated=File(directory.root,"user-file").apply{writeText("keep")}
        val unknown=File(directory.root,adapter.file(newer).name+".bak.new").apply{writeText("keep")}
        File(directory.root,adapter.file(newer).name+".new").writeBytes(oldData)
        adapter.zeroRead=true
        stage.publish(next,newData){}
        assertArrayEquals(newData,stage.bytes(next,true))
        assertFalse(adapter.legacy.exists())
        assertFalse(File(directory.root,adapter.file(newer).name+".new").exists())
        assertTrue(unrelated.exists());assertTrue(unknown.exists())
        stage.clear()
        assertFalse(adapter.file(next).exists())
        assertTrue(unrelated.exists());assertTrue(unknown.exists())
    }
    @Test fun invalidVersionCannotEscapeTheOwnedDirectory() {
        val (stage,adapter)=fixture()
        assertThrows(IllegalArgumentException::class.java){stage.publish("../other",newData){}}
        assertEquals(0,adapter.writes)
        assertArrayEquals(oldData,stage.bytes(old,false))
    }
}
