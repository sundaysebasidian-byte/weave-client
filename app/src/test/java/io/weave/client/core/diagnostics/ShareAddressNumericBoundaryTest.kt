package io.weave.client.core.diagnostics
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
class ShareAddressNumericBoundaryTest {
 @Test fun onlyCanonicalPrivateLiteralsAreDisplayable(){
  assertEquals("192.168.1.2",sharedPrivateControllerLiteral("192.168.1.2"))
  assertEquals("169.254.2.3",sharedPrivateControllerLiteral("169.254.2.3"))
  val addr=InetAddress.getByAddress(byteArrayOf(0xfd.toByte(),0x12,0,0,0,0,0,0,0,0,0,0,0,0,0,3))
  assertEquals(addr.hostAddress,sharedPrivateControllerLiteral("fd12::3"))
  for(bad in listOf("a.b.c.d","de.ad.be.ef","192.168.001.2","fd12:::3","8.8.8.8","::1","fe80::1%2","127.0.0.1","host.invalid","192.168.1.2:80")){
   assertNull(bad,sharedPrivateControllerLiteral(bad))
  }
 }
}
