package io.weave.client.ui
import io.weave.client.apps.InstalledApp
import org.junit.Test
import org.junit.Assert.*
import java.util.concurrent.CancellationException
class EmptyInstalledCatalogTest {
 @Test fun detachedCopyAndCancellationAtExactReadBoundary() {
  val apps=MutableList(512){InstalledApp("p.$it","Name $it","A",0)}
  var reads=0
  val counted=object:AbstractList<InstalledApp>() {
   override val size get()=apps.size
   override fun get(index:Int)=apps[index].also{reads++}
  }
  var checks=0
  assertThrows(CancellationException::class.java){
   matchingInstalledApps(counted,""){if(++checks==2)throw CancellationException()}
  }
  assertEquals(129,reads)
  val got=matchingInstalledApps(apps,""){}
  assertEquals(apps,got)
  assertNotSame(apps,got)
  val before=got[0]
  apps[0]=apps[1]
  assertSame(before,got[0])
 }
}
