package io.weave.client.subscription

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class QrImageEnvelopeTest {
    @Test fun capturesExactlyOneOwnedStreamWithAllFragmentedBytes(){
        val expected=ByteArray(100_013){(it*17).toByte()};var opened=0;var closed=0;var reads=0
        val result=readQrImageEnvelope({
            opened++
            object:ByteArrayInputStream(expected){
                override fun read(b:ByteArray,off:Int,len:Int):Int=if(++reads%11==0)0 else super.read(b,off,minOf(len,97))
                override fun close(){closed++;super.close()}
            }
        }){}
        assertArrayEquals(expected,result);assertEquals(1,opened);assertEquals(1,closed)
    }
    @Test fun exactLimitSucceedsAndOverLimitStopsAtFirstExtraByte(){
        for(delta in listOf(0,1,100)) {
            val limit=MAX_QR_IMAGE_BYTES;val total=limit+delta
            var emitted=0;var closed=0
            val source=object:InputStream(){
                override fun read():Int=if(emitted==total)-1 else {emitted++;0x7f}
                override fun read(b:ByteArray,off:Int,len:Int):Int{
                    if(emitted==total)return -1
                    val n=minOf(len,total-emitted);b.fill(0x7f,off,off+n);emitted+=n;return n
                }
                override fun close(){closed++}
            }
            if(delta==0){
                val bytes=readQrImageEnvelope({source}){}
                assertEquals(limit,bytes.size);assertTrue(bytes.all{it==0x7f.toByte()})
            }else{
                val e=assertThrows(QrImageTooLarge::class.java){readQrImageEnvelope({source}){}}
                assertEquals("二维码图片不能超过 20 MiB",e.message)
            }
            assertEquals(limit+minOf(1,delta),emitted);assertEquals(1,closed)
        }
    }
    @Test fun cancelledAcquireReadCloseAndActiveIoFailureNeverPublish(){
        for(phase in listOf("before","acquire","read","close")){
            var cancelled=phase=="before";var opened=0;var closed=0
            val marker=CancellationException("fixture $phase")
            val stopped=assertThrows(CancellationException::class.java){
                readQrImageEnvelope({
                    opened++;if(phase=="acquire")cancelled=true
                    object:ByteArrayInputStream(byteArrayOf(1)){
                        override fun read(b:ByteArray,off:Int,len:Int)=super.read(b,off,len).also{if(phase=="read")cancelled=true}
                        override fun close(){closed++;if(phase=="close")cancelled=true;super.close()}
                    }
                }){if(cancelled)throw marker}
            }
            assertSame(marker,stopped);assertEquals(if(phase=="before")0 else 1,opened);assertEquals(opened,closed)
        }
        val failure=IOException("fixture");var closed=0
        val e=assertThrows(IOException::class.java){readQrImageEnvelope({object:InputStream(){
            override fun read():Int=throw failure
            override fun close(){closed++}
        }}){}}
        assertSame(failure,e);assertEquals(1,closed)
        assertEquals("无法读取所选二维码图片",assertThrows(SubscriptionImportException::class.java){readQrImageEnvelope({null}){}}.message)
    }
}
