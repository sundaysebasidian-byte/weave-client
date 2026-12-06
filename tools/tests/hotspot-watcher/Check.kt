package io.weave.client.core.vpn
import android.net.*
import android.content.Context
import java.net.InetAddress
import java.util.concurrent.ScheduledThreadPoolExecutor
fun main() {
 val ips = (1..10).map {InetAddress.getByAddress(byteArrayOf(10,0,0,it.toByte()))}
 val reference = hotspotBinding(setOf("fixture")) {ips}
 val changed = ips.indices.count { offset -> hotspotBinding(setOf("fixture")) {ips.drop(offset)+ips.take(offset)} != reference }
 println("false hotspot changes when only enumeration order changes: $changed")
 val m=TetheringManager()
 val watcher=HotspotShareWatcher(Context(m)) {}
 val sizes=mutableListOf<Int>()
 try {
  watcher.start();val pool=m.executor as ScheduledThreadPoolExecutor
  fun poll(vararg names:String){ m.listener.onTetheredInterfacesChanged(names.mapTo(mutableSetOf()){TetheringInterface(0,it)});sizes.add(pool.queue.size) }
  poll();poll("synthetic-no-such-iface");poll("synthetic-no-such-iface");poll("a","b");poll()
 } finally { watcher.close() }
 println("queued scheduled work for [off,single,single,ambiguous,off]: $sizes")
 check(changed==0 && sizes==listOf(0,1,1,0,0))
}
