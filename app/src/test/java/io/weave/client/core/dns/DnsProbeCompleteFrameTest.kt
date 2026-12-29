package io.weave.client.core.dns
import org.junit.Assert.*
import org.junit.Test

class DnsProbeCompleteFrameTest {
    private val q=DnsProbeMessage(false,1234)
    private fun answer():ByteArray=q.bytes.copyOf().apply{this[2]=0x81.toByte();this[3]=0x80.toByte();this[7]=1}+
        rr(byteArrayOf(0xc0.toByte(),12),1,byteArrayOf(192.toByte(),0,2,1))
    private fun rr(owner:ByteArray,type:Int,data:ByteArray):ByteArray = owner+byteArrayOf(0,type.toByte(),0,1,0,0,0,60,(data.size ushr 8).toByte(),data.size.toByte())+data
    private fun counted(ns:Int,ar:Int)=answer().apply{this[8]=(ns ushr 8).toByte();this[9]=ns.toByte();this[10]=(ar ushr 8).toByte();this[11]=ar.toByte()}
    @Test fun positiveAddressCannotHideMissingAuthorityOrAdditionalRecords() {
        assertFalse(q.provesResolution(counted(1,0)))
        assertFalse(q.provesResolution(counted(0,1)))
        assertFalse(q.readHttp(counted(65535,65535).inputStream()))
    }
    @Test fun truncatedOwnerHeaderOrDeclaredBodyCannotBePositive() {
        val header=counted(0,1);val full=rr(byteArrayOf(0),41,byteArrayOf(0,0,0,0))
        for(n in 0 until full.size) assertFalse("prefix $n",q.provesResolution(header+full.copyOf(n)))
        assertFalse(q.provesResolution(header+rr(byteArrayOf(0xc0.toByte(),1),1,byteArrayOf(1,2,3,4))))
        assertFalse(q.provesResolution(header+rr(byteArrayOf(0x40),1,byteArrayOf(1,2,3,4))))
    }
    @Test fun undeclaredTrailingBytesDoNotBelongToTheDnsMessage() {
        assertFalse(q.provesResolution(answer()+byteArrayOf(0)))
        val valid=counted(0,1)+rr(byteArrayOf(0),41,byteArrayOf(0,0,0,0))
        assertTrue(q.provesResolution(valid))
        assertFalse(q.readHttp((valid+byteArrayOf(1,2)).inputStream()))
    }
    @Test fun completeCompressedAuthorityAndAdditionalRecordsRemainUsable() {
        val base=counted(1,1)
        val nsName=byteArrayOf(2,'n'.code.toByte(),'s'.code.toByte(),0xc0.toByte(),12)
        val ns=rr(byteArrayOf(0xc0.toByte(),12),2,nsName)
        // Additional owner is a valid pointer to the preceding NS RDATA, not a
        // prior proof-name boundary. It must not change answer resolution.
        val pointer=base.size+2+10
        val add=rr(byteArrayOf((0xc0 or (pointer ushr 8)).toByte(),pointer.toByte()),1,byteArrayOf(192.toByte(),0,2,53))
        val packet=base+ns+add
        assertTrue(q.provesResolution(packet))
        assertTrue(q.readTls((byteArrayOf((packet.size ushr 8).toByte(),packet.size.toByte())+packet).inputStream()))
        assertTrue(q.provesResolution(answer()))
    }
}
