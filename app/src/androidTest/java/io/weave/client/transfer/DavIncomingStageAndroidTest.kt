package io.weave.client.transfer

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import android.content.Context

@RunWith(AndroidJUnit4::class)
class DavIncomingStageAndroidTest {
    @Test fun realAtomicFilesKeepOldAndNewVersionsAcrossFailedAndConfirmedPublication() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val root=kotlin.io.path.createTempDirectory(context.cacheDir.toPath(),"dav-stage-test-").toFile()
        try {
            val old="weave-1000000000001-000000000001.weavebackup"
            val next="weave-1000000000002-000000000002.weavebackup"
            val data=ByteArray(16387){(it*13).toByte()}
            val legacy=File(root,"dav-incoming-v1")
            val oldData=byteArrayOf(1,2,3)
            AtomicDavIncomingBlob(legacy).write(oldData)
            val stage=DavIncomingStage(root,::AtomicDavIncomingBlob)
            assertThrows(IOException::class.java){stage.publish(next,data){throw IOException("test commit failure")}}
            assertArrayEquals(oldData,stage.open(old,false).use{it.readBytes()})
            assertArrayEquals(data,stage.open(next,true).use{it.readBytes()})
            stage.publish(next,data){}
            assertFalse(legacy.exists())
            assertArrayEquals(data,stage.open(next,true).use{it.readBytes()})
            stage.clear()
            assertEquals(0,root.listFiles()?.size)
        } finally { root.deleteRecursively() }
    }
}
